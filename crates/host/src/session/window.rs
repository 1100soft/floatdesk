//! A bounded, authenticated focused-window stream. No window is raised or resized.
//!
//! Each magnifier opens a TCP connection on the control port + 2 and requests one frame at
//! a time. A request and a reply header are JSON with a big-endian `u32` length in front.
//! `bytes` in the header counts the H.264 bytes that follow it.
mod atlas;
mod room;
mod stream;

use super::shared::Shared;
use crate::error::{Error, Result};
use serde_json::{json, Value};
use std::io::{ErrorKind, Read, Write};
use std::net::{IpAddr, SocketAddr, TcpListener, TcpStream};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Arc;
use std::thread;
use std::time::Duration;
use stream::WindowStream;

/// Four magnifiers with a window each, two panels, a popup and the sharper window on the desktop are
/// eight. The rest is for dialogs, which have a stream of their own.
const MAX_CONNECTIONS: usize = 12;
const MAX_REQUEST: usize = 1024;
const IO_TIMEOUT: Duration = Duration::from_millis(700);

/// Answer to one request for a frame.
enum Reply {
    /// The client paused this stream. The next frame primes its decoder again.
    Paused,
    /// The last frame is still current.
    Unchanged,
    Frame {
        header: Value,
        h264: Vec<u8>,
    },
}

/// Accept window streams until the session stops. Without the port, the desktop still streams.
pub(super) fn start(shared: Arc<Shared>, address: SocketAddr, encoder: String, fps: u32) {
    let bound = TcpListener::bind(address).and_then(|listener| {
        listener.set_nonblocking(true)?;
        Ok(listener)
    });
    match bound {
        Ok(listener) => {
            thread::spawn(move || accept_loop(&listener, &shared, &encoder, fps));
        }
        Err(error) => tracing::warn!(%error,"Window magnifier unavailable"),
    }
}

/// Accept connections, but only from the address of the current client and only a limited number.
fn accept_loop(listener: &TcpListener, shared: &Arc<Shared>, encoder: &str, fps: u32) {
    let connections = Arc::new(AtomicUsize::new(0));
    let mut last_error = None;
    while !shared.stopping() {
        let (socket, peer) = match listener.accept() {
            Ok(accepted) => accepted,
            Err(error) => {
                let kind = error.kind();
                if kind != ErrorKind::WouldBlock && last_error != Some(kind) {
                    tracing::warn!(%error,"Window magnifier connection failed");
                    last_error = Some(kind);
                }
                thread::sleep(Duration::from_millis(20));
                continue;
            }
        };
        last_error = None;
        if !shared.is_client_ip(peer.ip()) {
            continue;
        }
        let Some(slot) = ConnectionSlot::take(&connections) else {
            continue;
        };
        let shared = Arc::clone(shared);
        let encoder = encoder.to_owned();
        thread::spawn(move || {
            let _slot = slot;
            if let Err(error) = serve_connection(&shared, socket, peer.ip(), &encoder, fps) {
                tracing::debug!(%error,"Window magnifier stream closed")
            }
        });
    }
}

/// One of the `MAX_CONNECTIONS` streams. Dropping it frees the slot, even after a panic.
struct ConnectionSlot(Arc<AtomicUsize>);
impl ConnectionSlot {
    fn take(connections: &Arc<AtomicUsize>) -> Option<Self> {
        let slot = Self(Arc::clone(connections));
        (connections.fetch_add(1, Ordering::Relaxed) < MAX_CONNECTIONS).then_some(slot)
    }
}
impl Drop for ConnectionSlot {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::Relaxed);
    }
}

/// Answer the requests of one connection until it fails, the host stops or the session has another
/// client. The client asks for each frame, so a slow one never builds up a queue.
fn serve_connection(
    shared: &Shared,
    mut socket: TcpStream,
    peer: IpAddr,
    encoder: &str,
    fps: u32,
) -> Result<()> {
    socket.set_read_timeout(Some(IO_TIMEOUT))?;
    socket.set_write_timeout(Some(IO_TIMEOUT))?;
    socket.set_nodelay(true)?;
    let mut stream = WindowStream::open(shared, encoder, fps)?;
    while !shared.stopping() {
        let request = read_request(&mut socket)?;
        if request["sessionId"].as_u64() != Some(shared.session_id) || !shared.is_client_ip(peer) {
            return Err(Error::Msg("Window stream session expired".into()));
        }
        let window = request["windowId"]
            .as_u64()
            .and_then(|v| u32::try_from(v).ok())
            .ok_or_else(|| Error::Msg("Missing window".into()))?;
        let reply = if request["paused"].as_bool() == Some(true) {
            stream.pause();
            Reply::Paused
        } else {
            stream.next_frame(window, &request)?
        };
        write_reply(&mut socket, window, reply)?;
    }
    Ok(())
}

fn read_request(socket: &mut impl Read) -> Result<Value> {
    let mut size = [0u8; 4];
    socket.read_exact(&mut size)?;
    let size = u32::from_be_bytes(size) as usize;
    if size > MAX_REQUEST {
        return Err(Error::Msg("Window request too large".into()));
    }
    let mut data = vec![0; size];
    socket.read_exact(&mut data)?;
    serde_json::from_slice(&data).map_err(|e| Error::Msg(e.to_string()))
}

fn write_reply(socket: &mut impl Write, window: u32, reply: Reply) -> Result<()> {
    let empty = |kind: &str| json!({"type": kind, "windowId": window, "bytes": 0});
    let (header, h264) = match reply {
        Reply::Paused => (empty("window-paused-v1"), Vec::new()),
        Reply::Unchanged => (empty("window-unchanged-v1"), Vec::new()),
        Reply::Frame { header, h264 } => (header, h264),
    };
    let header = header.to_string();
    socket.write_all(&(header.len() as u32).to_be_bytes())?;
    socket.write_all(header.as_bytes())?;
    socket.write_all(&h264)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn requests_are_length_prefixed_and_bounded() {
        let mut valid = 14u32.to_be_bytes().to_vec();
        valid.extend_from_slice(br#"{"windowId":7}"#);
        assert_eq!(read_request(&mut &valid[..]).unwrap()["windowId"], 7);
        let oversized = 1025u32.to_be_bytes();
        assert!(read_request(&mut &oversized[..]).is_err());
        assert!(read_request(&mut &valid[..10]).is_err());
    }

    #[test]
    fn replies_carry_a_header_then_their_video_bytes() {
        let mut out = Vec::new();
        let frame = Reply::Frame {
            header: json!({"bytes": 3}),
            h264: vec![1, 2, 3],
        };
        write_reply(&mut out, 7, frame).unwrap();
        assert_eq!(out, b"\x00\x00\x00\x0b{\"bytes\":3}\x01\x02\x03");
        out.clear();
        write_reply(&mut out, 7, Reply::Unchanged).unwrap();
        let header: Value = serde_json::from_slice(&out[4..]).unwrap();
        assert_eq!(
            header,
            json!({"type":"window-unchanged-v1","windowId":7,"bytes":0})
        );
    }

    #[test]
    fn connection_slots_are_bounded_and_freed_on_drop() {
        let connections = Arc::new(AtomicUsize::new(0));
        let mut slots: Vec<_> = (0..MAX_CONNECTIONS)
            .map(|_| ConnectionSlot::take(&connections).unwrap())
            .collect();
        assert!(ConnectionSlot::take(&connections).is_none());
        slots.pop();
        assert!(ConnectionSlot::take(&connections).is_some());
        drop(slots);
        assert_eq!(connections.load(Ordering::Relaxed), 0);
    }
}
