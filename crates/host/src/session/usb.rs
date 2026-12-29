//! Connects a headset on a USB cable, without anything else in the session knowing about it.
//!
//! The headset reaches the control port over TCP through adb. The relay here turns the frames of
//! that connection back into datagrams. To the session it is a client with an address of its own,
//! which sends control packets and has the video and audio ports of a headset. So replies, resends,
//! pacing and the change to or from Wi-Fi follow the same rules as in the local network, and a
//! stalled cable fills the relay's sockets instead of blocking a worker.
//!
//! The headset decides which way it uses. The relay only announces the host over the cable.
use super::shared::{Shared, MAX_MONITORS};
use super::transport::host_name;
use crate::platform::adb::{Mapping, PortPublisher};
use floatdesk_protocol::{
    push_frame, read_frame, ControlPacket, BEACON_PORT, CONTROL_FRAME, HEADSET_AUDIO_PORT,
    HEADSET_RELAY_PORT, HEADSET_VIDEO_PORT,
};
use std::io::{BufReader, ErrorKind, Write};
use std::net::{Ipv4Addr, Shutdown, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::os::fd::AsRawFd;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant};

const APP: &str = "dev.floatdesk.client";
const PUBLISH_INTERVAL: Duration = Duration::from_secs(3);
/// Also shows the headset that the connection is alive, see `SilenceMs` in `net/UsbRelay.kt`.
const BEACON_INTERVAL: Duration = Duration::from_secs(1);
/// A headset that takes nothing for this long is asleep or gone.
const WRITE_TIMEOUT: Duration = Duration::from_secs(1);
/// Datagrams are written together up to this size. Many small writes would each become a USB
/// transfer.
const BATCH_BYTES: usize = 64 * 1024;
/// Room for the packets of a keyframe while a write waits. The kernel may grant less.
const VIDEO_BUFFER_BYTES: libc::c_int = 4 * 1024 * 1024;

/// Wait for headsets on a cable until the session stops. Without the port, the network still works.
///
/// Only a host that listens on all addresses is published on attached headsets. One that listens on
/// loopback, like the hosts of the checks, must not take over the headset of the real one.
pub(super) fn start(shared: &Arc<Shared>, listen: SocketAddr) {
    let public = listen.ip().is_unspecified();
    if !listen.is_ipv4() || !(public || listen.ip().is_loopback()) {
        return;
    }
    let Some(windows) = listen.port().checked_add(2) else {
        return;
    };
    let bound = TcpListener::bind((Ipv4Addr::LOCALHOST, listen.port())).and_then(|listener| {
        listener.set_nonblocking(true)?;
        Ok(listener)
    });
    let listener = match bound {
        Ok(listener) => listener,
        Err(error) => {
            tracing::warn!(%error, "USB connections unavailable");
            return;
        }
    };
    let connected = Arc::new(AtomicBool::new(false));
    if public {
        let ports = [(0, listen.port()), (2, windows)];
        let mappings = ports.map(|(offset, host)| Mapping {
            device: HEADSET_RELAY_PORT + offset,
            host,
        });
        let (shared, connected) = (Arc::clone(shared), Arc::clone(&connected));
        thread::spawn(move || publish_loop(&shared, &connected, mappings.to_vec()));
    }
    let shared = Arc::clone(shared);
    thread::spawn(move || accept_loop(&listener, &shared, &connected));
}

/// Keep the ports published while no headset uses them.
fn publish_loop(shared: &Shared, connected: &AtomicBool, mappings: Vec<Mapping>) {
    let mut publisher = PortPublisher::new(APP, mappings);
    let mut last_error = None;
    while !shared.stopping() {
        if !connected.load(Ordering::Relaxed) {
            match publisher.publish() {
                Ok(devices) => {
                    for device in devices {
                        tracing::info!(%device, "headset can connect over USB");
                    }
                    last_error = None;
                }
                Err(error) => {
                    let error = error.to_string();
                    if last_error.as_ref() != Some(&error) {
                        tracing::info!(%error, "USB connections need a running adb server");
                        last_error = Some(error);
                    }
                }
            }
        }
        thread::sleep(PUBLISH_INTERVAL);
    }
}

/// Serve one headset after the other. The next one waits until the connection before it has ended,
/// which a write timeout guarantees.
fn accept_loop(listener: &TcpListener, shared: &Shared, connected: &AtomicBool) {
    let Ok(host) = listener.local_addr() else {
        return;
    };
    while !shared.stopping() {
        let stream = match listener.accept() {
            Ok((stream, _)) => stream,
            Err(error) => {
                if error.kind() != ErrorKind::WouldBlock {
                    tracing::debug!(%error, "USB connection failed");
                }
                thread::sleep(Duration::from_millis(50));
                continue;
            }
        };
        connected.store(true, Ordering::Relaxed);
        tracing::info!("headset connected over USB");
        match Relay::open(stream, host) {
            Ok(relay) => relay.run(&|| shared.stopping()),
            Err(error) => tracing::warn!(%error, "USB relay unavailable"),
        }
        tracing::info!("USB connection ended");
        connected.store(false, Ordering::Relaxed);
    }
}

/// The address at which the relay stands in for the headset. It depends on the port of the host, so
/// that two hosts on one computer do not share it. All of 127.0.0.0/8 is local.
fn relay_address(host_port: u16) -> Ipv4Addr {
    let [high, low] = host_port.to_be_bytes();
    Ipv4Addr::new(127, 47, high, low)
}

/// One connection of a headset, with the sockets that the session sees in its place.
struct Relay {
    stream: TcpStream,
    /// The host's control address on this computer.
    host: SocketAddr,
    /// Sends the headset's control packets and receives the answers.
    control: UdpSocket,
    /// All sockets with the port that their datagrams have on the headset, most urgent first.
    /// A long keyframe must not delay input feedback or sound.
    outgoing: Vec<(u16, UdpSocket)>,
}

impl Relay {
    fn open(stream: TcpStream, host: SocketAddr) -> std::io::Result<Self> {
        stream.set_nonblocking(false)?;
        stream.set_nodelay(true)?;
        stream.set_write_timeout(Some(WRITE_TIMEOUT))?;
        let address = relay_address(host.port());
        let control = UdpSocket::bind((address, 0))?;
        let mut outgoing = vec![(CONTROL_FRAME, control.try_clone()?)];
        let video = (0..MAX_MONITORS as u16).map(|index| HEADSET_VIDEO_PORT + index);
        for port in std::iter::once(HEADSET_AUDIO_PORT).chain(video) {
            outgoing.push((port, UdpSocket::bind((address, port))?));
        }
        for (_, socket) in &outgoing {
            socket.set_nonblocking(true)?;
        }
        for (_, socket) in &outgoing[2..] {
            grow_receive_buffer(socket);
        }
        Ok(Self {
            stream,
            host,
            control,
            outgoing,
        })
    }

    /// Relay in both directions until the connection ends or `stopping`.
    fn run(self, stopping: &dyn Fn() -> bool) {
        let ended = AtomicBool::new(false);
        thread::scope(|scope| {
            scope.spawn(|| {
                if let Err(error) = self.receive() {
                    tracing::debug!(%error, "USB receive ended");
                }
                ended.store(true, Ordering::Relaxed);
            });
            let sent = self.send(&|| stopping() || ended.load(Ordering::Relaxed));
            if let Err(error) = sent {
                tracing::debug!(%error, "USB send ended");
            }
            // Ends the read of the other thread.
            let _ = self.stream.shutdown(Shutdown::Both);
        });
        // The headset cannot say it any more. If it has moved to Wi-Fi, this has no effect.
        let _ = self
            .control
            .send_to(&ControlPacket::Goodbye.encode(), self.host);
    }

    /// Hand the headset's packets to the control loop, which checks them like any others.
    fn receive(&self) -> std::io::Result<()> {
        let mut input = BufReader::new(&self.stream);
        let mut datagram = Vec::new();
        loop {
            if read_frame(&mut input, &mut datagram)? == CONTROL_FRAME && !datagram.is_empty() {
                // A full socket buffer loses the packet, as it would without the relay.
                let _ = self.control.send_to(&datagram, self.host);
            }
        }
    }

    fn send(&self, ended: &dyn Fn() -> bool) -> std::io::Result<()> {
        let beacon = ControlPacket::Beacon {
            listen_port: HEADSET_RELAY_PORT,
            name: host_name(),
        }
        .encode();
        let mut last_beacon: Option<Instant> = None;
        let mut batch = Vec::with_capacity(BATCH_BYTES * 2);
        let mut datagram = vec![0u8; usize::from(u16::MAX)];
        while !ended() {
            batch.clear();
            if last_beacon.is_none_or(|at| at.elapsed() >= BEACON_INTERVAL) {
                push_frame(&mut batch, BEACON_PORT, &beacon);
                last_beacon = Some(Instant::now());
            } else {
                self.wait_for_datagram(Duration::from_millis(100))?;
            }
            for (port, socket) in &self.outgoing {
                while batch.len() < BATCH_BYTES {
                    // Besides an empty socket this can only be a refused earlier packet.
                    let Ok((size, _)) = socket.recv_from(&mut datagram) else {
                        break;
                    };
                    push_frame(&mut batch, *port, &datagram[..size]);
                }
            }
            (&self.stream).write_all(&batch)?;
        }
        Ok(())
    }

    fn wait_for_datagram(&self, limit: Duration) -> std::io::Result<()> {
        let mut waiting: Vec<_> = self
            .outgoing
            .iter()
            .map(|(_, socket)| libc::pollfd {
                fd: socket.as_raw_fd(),
                events: libc::POLLIN,
                revents: 0,
            })
            .collect();
        let count = waiting.len() as libc::nfds_t;
        let ready = unsafe {
            libc::poll(
                waiting.as_mut_ptr(),
                count,
                limit.as_millis() as libc::c_int,
            )
        };
        if ready < 0 {
            let error = std::io::Error::last_os_error();
            if error.kind() != ErrorKind::Interrupted {
                return Err(error);
            }
        }
        Ok(())
    }
}

fn grow_receive_buffer(socket: &UdpSocket) {
    unsafe {
        libc::setsockopt(
            socket.as_raw_fd(),
            libc::SOL_SOCKET,
            libc::SO_RCVBUF,
            std::ptr::from_ref(&VIDEO_BUFFER_BYTES).cast(),
            std::mem::size_of::<libc::c_int>() as libc::socklen_t,
        );
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use floatdesk_protocol::decode_packet;

    /// A headset on a cable and a host's control socket, with the relay running between them.
    fn relayed(test: impl FnOnce(TcpStream, UdpSocket, &AtomicBool)) {
        let host = UdpSocket::bind("127.0.0.1:0").unwrap();
        host.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let headset = TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        headset
            .set_read_timeout(Some(Duration::from_secs(5)))
            .unwrap();
        let relay = Relay::open(listener.accept().unwrap().0, host.local_addr().unwrap()).unwrap();
        let stop = AtomicBool::new(false);
        thread::scope(|scope| {
            scope.spawn(|| relay.run(&|| stop.load(Ordering::Relaxed)));
            test(headset, host, &stop);
        });
    }

    fn receive(host: &UdpSocket) -> (ControlPacket, SocketAddr) {
        let mut buffer = [0u8; 2048];
        let (size, from) = host.recv_from(&mut buffer).unwrap();
        (decode_packet(&buffer[..size]).unwrap(), from)
    }

    /// The next frame that is not a beacon.
    fn next_frame(headset: &mut TcpStream) -> (u16, Vec<u8>) {
        let mut datagram = Vec::new();
        loop {
            let port = read_frame(headset, &mut datagram).unwrap();
            if port != BEACON_PORT {
                return (port, datagram);
            }
        }
    }

    fn hello(headset: &mut TcpStream) {
        let mut frame = Vec::new();
        let hello = ControlPacket::KeyframeRequest { monitor_index: 0 };
        push_frame(&mut frame, CONTROL_FRAME, &hello.encode());
        headset.write_all(&frame).unwrap();
    }

    #[test]
    fn the_session_sees_an_ordinary_client_that_says_goodbye() {
        relayed(|mut headset, host, _| {
            let mut datagram = Vec::new();
            // The host is announced first, at the address that it has on the headset.
            assert_eq!(read_frame(&mut headset, &mut datagram).unwrap(), 47001);
            assert!(matches!(
                decode_packet(&datagram),
                Ok(ControlPacket::Beacon {
                    listen_port: 47000,
                    ..
                })
            ));
            hello(&mut headset);
            let (packet, client) = receive(&host);
            assert_eq!(packet, ControlPacket::KeyframeRequest { monitor_index: 0 });
            // The session sends replies to that address, and streams to its other ports.
            for (port, on_headset) in [(client.port(), 0), (48000, 48000), (48010, 48010)] {
                host.send_to(&[port as u8, 7], (client.ip(), port)).unwrap();
                assert_eq!(next_frame(&mut headset), (on_headset, vec![port as u8, 7]));
            }
            drop(headset);
            assert_eq!(receive(&host), (ControlPacket::Goodbye, client));
        });
    }

    #[test]
    fn a_headset_that_stops_reading_ends_the_connection_and_never_blocks_the_sender() {
        relayed(|mut headset, host, _| {
            hello(&mut headset);
            let client = receive(&host).1;
            host.set_read_timeout(Some(Duration::from_millis(1)))
                .unwrap();
            let started = Instant::now();
            let mut buffer = [0u8; 2048];
            let mut slowest = Duration::ZERO;
            loop {
                let sending = Instant::now();
                for _ in 0..64 {
                    let _ = host.send_to(&[0; 1200], (client.ip(), 48000));
                }
                slowest = slowest.max(sending.elapsed());
                if host.recv_from(&mut buffer).is_ok() {
                    break;
                }
                assert!(started.elapsed() < Duration::from_secs(20));
            }
            assert!(slowest < Duration::from_millis(500), "{slowest:?}");
        });
    }

    #[test]
    fn the_relay_ends_with_the_session() {
        relayed(|_headset, host, stop| {
            stop.store(true, Ordering::Relaxed);
            assert_eq!(receive(&host).0, ControlPacket::Goodbye);
        });
    }

    #[test]
    fn hosts_on_different_ports_have_different_relays() {
        assert_eq!(relay_address(47000), Ipv4Addr::new(127, 47, 183, 152));
        assert_ne!(relay_address(47000), relay_address(47010));
    }
}
