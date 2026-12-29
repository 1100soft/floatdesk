//! Sends the desktop's sound to a client that asked for it.
//!
//! Sound has its own thread, capture and port. If the capture fails, video and input continue, and
//! it is tried again.
use super::shared::{read, Shared};
use crate::core::monotonic_ns;
use crate::media::DesktopAudio;
use floatdesk_protocol::AudioPacketizer;
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};
use std::thread;
use std::time::{Duration, Instant};

/// How long a client that has just asked for sound may wait for it.
const IDLE: Duration = Duration::from_millis(100);
const RETRY: Duration = Duration::from_secs(5);

/// One capture, whose packets are numbered from the start.
struct Stream {
    capture: DesktopAudio,
    packets: AudioPacketizer,
}

/// Capture only while a client wants sound, so that the audio device can sleep otherwise.
pub(super) fn audio_loop(shared: &Shared) {
    let socket = match UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0)) {
        Ok(socket) => socket,
        Err(error) => {
            tracing::warn!(%error, "desktop audio unavailable");
            return;
        }
    };
    let mut stream: Option<Stream> = None;
    let mut failed: Option<Instant> = None;
    while !shared.stopping() {
        let Some(client) = destination(shared) else {
            if stream.take().is_some() {
                tracing::info!("desktop audio stopped");
            }
            failed = None;
            thread::sleep(IDLE);
            continue;
        };
        if failed.is_some_and(|at| at.elapsed() < RETRY) {
            thread::sleep(IDLE);
            continue;
        }
        if let Err(error) = send_next(&mut stream, &socket, client) {
            // Once per outage: a computer without sound would fill the log.
            if failed.is_none() {
                tracing::warn!(%error, "desktop audio unavailable, retrying");
            }
            stream = None;
            failed = Some(Instant::now());
        } else if stream.is_some() {
            failed = None;
        }
    }
}

/// Where the current client receives sound, if it wants any.
fn destination(shared: &Shared) -> Option<SocketAddr> {
    let client = read(&shared.client);
    let client = client.as_ref()?;
    Some(SocketAddr::new(client.control.ip(), client.audio_port?))
}

/// Wait briefly for the next packet and send it. Opens the capture first if there is none.
fn send_next(
    stream: &mut Option<Stream>,
    socket: &UdpSocket,
    client: SocketAddr,
) -> crate::error::Result<()> {
    let stream = match stream {
        Some(stream) => stream,
        None => {
            let capture = DesktopAudio::open()?;
            tracing::info!(%client, "desktop audio started");
            stream.insert(Stream {
                capture,
                packets: AudioPacketizer::new(monotonic_ns() as u32),
            })
        }
    };
    if let Some(opus) = stream.capture.pull(100_000_000)? {
        if let Err(error) = socket.send_to(&stream.packets.packetize(&opus), client) {
            tracing::debug!(%client, "audio send: {error}");
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sound_goes_to_the_port_that_the_current_client_named() {
        let shared = Shared::new(1, Vec::new(), 1);
        let peer: SocketAddr = "192.168.1.5:4000".parse().unwrap();
        assert_eq!(destination(&shared), None);
        shared.connect(peer, 48000);
        assert_eq!(destination(&shared), None);
        shared.set_audio_port(peer, Some(48010));
        assert_eq!(destination(&shared), "192.168.1.5:48010".parse().ok());
        shared.set_audio_port("192.168.1.6:4000".parse().unwrap(), None);
        assert!(destination(&shared).is_some(), "another peer silenced it");
        shared.set_audio_port(peer, None);
        assert_eq!(destination(&shared), None);
        shared.set_audio_port(peer, Some(48010));
        shared.disconnect();
        assert_eq!(destination(&shared), None);
    }
}
