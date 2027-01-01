//! State shared by the control loop and the capture, cursor and window workers.
//!
//! The control loop is the only writer of `client`, `cursor_map`, `rendering` and
//! `screens`. The cursor worker holds `cursor_map` while it reads `client`, so never take
//! `cursor_map` while holding `client`.
use super::cursor_map;
use crate::core::MonitorRect;
use std::collections::VecDeque;
use std::net::{IpAddr, SocketAddr};
use std::os::fd::RawFd;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Mutex, MutexGuard, RwLock, RwLockReadGuard, RwLockWriteGuard};
use std::time::{Duration, Instant};

/// The control protocol addresses at most this many monitors.
pub(super) const MAX_MONITORS: usize = 6;

// A panicking worker must not take the other workers down with it. Every value behind
// these locks is replaced whole or stays usable after a partial update, so recover it.
pub(super) fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|error| error.into_inner())
}
pub(super) fn read<T>(lock: &RwLock<T>) -> RwLockReadGuard<'_, T> {
    lock.read().unwrap_or_else(|error| error.into_inner())
}
pub(super) fn write<T>(lock: &RwLock<T>) -> RwLockWriteGuard<'_, T> {
    lock.write().unwrap_or_else(|error| error.into_inner())
}

/// The one headset that currently receives video and may send input.
#[derive(Clone)]
pub(super) struct ClientTarget {
    pub control: SocketAddr,
    pub video_port: u16,
    /// Where it receives sound, while it wants any.
    pub audio_port: Option<u16>,
    /// Unique per accepted hello, including across a goodbye, so workers can tell clients apart.
    pub generation: u64,
    pub pointer_sequence: Option<u32>,
    pub click_sequence: Option<u32>,
    pub touchpad_sequence: Option<u32>,
}
impl ClientTarget {
    pub fn new(control: SocketAddr, video_port: u16, generation: u64) -> Self {
        Self {
            control,
            video_port,
            audio_port: None,
            generation,
            pointer_sequence: None,
            click_sequence: None,
            touchpad_sequence: None,
        }
    }
    /// Each monitor's stream has its own port, counted up from the client's base port.
    pub fn monitor_port(&self, index: u8) -> u16 {
        self.video_port.wrapping_add(u16::from(index))
    }
}

/// The pointer as the captures draw it. The position is that of the hotspot, in root pixels.
pub(super) struct CursorSprite {
    pub root_x: i32,
    pub root_y: i32,
    pub hotspot_x: i16,
    pub hotspot_y: i16,
    pub width: u16,
    pub height: u16,
    /// BGRA, length width * height * 4. Empty until the first shape arrives.
    pub pixels: Vec<u8>,
}

/// A sent RTP packet kept for retransmission to the same peer.
#[derive(Clone)]
pub(super) struct CachedRtp {
    pub monitor: u8,
    pub ssrc: u32,
    pub sequence: u16,
    /// Control address of the client the packet was sent for.
    pub peer: SocketAddr,
    /// Video address the packet was sent to.
    pub dest: SocketAddr,
    pub bytes: Vec<u8>,
}

/// Caps retransmissions so that a lossy link cannot amplify its own congestion.
pub(super) struct RepairBudget {
    window_started: Instant,
    used: u16,
}
impl RepairBudget {
    const WINDOW: Duration = Duration::from_millis(100);
    const PER_WINDOW: u16 = 64;

    fn new() -> Self {
        Self {
            window_started: Instant::now(),
            used: 0,
        }
    }
    /// Take one retransmission from the current window, if any remain.
    pub fn take(&mut self) -> bool {
        if self.window_started.elapsed() >= Self::WINDOW {
            *self = Self::new();
        }
        if self.used >= Self::PER_WINDOW {
            return false;
        }
        self.used += 1;
        true
    }
}

/// Whether the headset is presenting the desktop. A state from another peer does not apply.
pub(super) struct Rendering {
    pub peer: Option<SocketAddr>,
    pub active: bool,
    /// The most pictures per second the headset wants, for example while it is very warm.
    pub max_fps: Option<u32>,
}
impl Rendering {
    pub fn paused_for(&self, peer: SocketAddr) -> bool {
        self.peer == Some(peer) && !self.active
    }
    /// The time between two pictures for `peer`, for a stream that was started with `fps`.
    pub fn interval_for(&self, peer: SocketAddr, fps: u32) -> Duration {
        let limit = self.max_fps.filter(|_| self.peer == Some(peer));
        Duration::from_secs_f64(1.0 / f64::from(limit.map_or(fps, |limit| limit.min(fps)).max(1)))
    }
}

/// A request to place the cursor on a named surface, consumed by the cursor worker.
pub(super) struct CursorClaim {
    /// Surface key from the client's cursor map.
    pub key: String,
    /// Position in root pixels.
    pub root: [f64; 2],
}

/// The client's cursor topology. It is a lease that the client renews by resending it.
pub(super) struct CursorMap {
    pub surfaces: Vec<cursor_map::Surface>,
    /// Workspace units per pixel of raw mouse motion, per axis.
    pub scale: [f64; 2],
    pub received: Instant,
}
impl CursorMap {
    const LEASE: Duration = Duration::from_secs(2);

    pub fn available(&self) -> bool {
        self.received.elapsed() < Self::LEASE && !self.surfaces.is_empty()
    }
}

/// X11 socket of a capture connection. Shutting it down unblocks a grab that hangs.
///
/// The owner withdraws it before closing the connection. Holding the lock during `shutdown`
/// keeps the descriptor number from being reused by another connection in between.
#[derive(Default)]
pub(super) struct CaptureSocket(Mutex<Option<RawFd>>);
impl CaptureSocket {
    /// Publish a connected socket until the returned guard drops.
    pub fn publish(&self, fd: RawFd) -> PublishedSocket<'_> {
        *lock(&self.0) = Some(fd);
        PublishedSocket(self)
    }
    /// Returns whether a connection was open.
    pub fn shutdown(&self) -> bool {
        let fd = lock(&self.0);
        if let Some(fd) = *fd {
            unsafe { libc::shutdown(fd, libc::SHUT_RDWR) };
        }
        fd.is_some()
    }
}
/// Withdraws the socket when dropped, so that no one uses it after its stream has ended.
pub(super) struct PublishedSocket<'a>(&'a CaptureSocket);
impl Drop for PublishedSocket<'_> {
    fn drop(&mut self) {
        *lock(&self.0 .0) = None;
    }
}

/// Per-monitor stream state, indexed by `MonitorRect::index`.
#[derive(Default)]
pub(super) struct StreamState {
    /// Cleared to stop this monitor's workers.
    pub active: AtomicBool,
    pub ssrc: AtomicU32,
    pub keyframe_requested: AtomicBool,
    pub capture_socket: CaptureSocket,
    /// Incremented on every capture loop pass. The watchdog resets a capture that stops moving.
    pub progress: AtomicU64,
    /// Monotonic time of the last captured frame, or 0 before the first.
    pub last_capture_ns: AtomicU64,
    pub last_capture_generation: AtomicU64,
}

/// Live encoder settings. Workers rebuild their encoder when the generation changes.
pub(super) struct EncoderSettings {
    /// 0 is fastest; 1 and 2 trade speed for quality.
    pub quality: AtomicU32,
    /// Session bitrate in bits per second, shared across monitors.
    pub bitrate: AtomicU32,
    /// Stored after the two values above, so a worker that sees it also sees them.
    generation: AtomicU64,
}
impl EncoderSettings {
    pub fn generation(&self) -> u64 {
        self.generation.load(Ordering::Acquire)
    }
    /// Returns whether either value changed.
    pub fn update(&self, quality: u32, bitrate: u32) -> bool {
        let quality_changed = self.quality.swap(quality, Ordering::Relaxed) != quality;
        let bitrate_changed = self.bitrate.swap(bitrate, Ordering::Relaxed) != bitrate;
        let changed = quality_changed || bitrate_changed;
        if changed {
            self.generation.fetch_add(1, Ordering::Release);
        }
        changed
    }
}

/// Session totals since start, for the periodic log line and `resourceStats`.
#[derive(Default)]
pub(super) struct VideoCounters {
    /// Frames submitted to an encoder.
    pub captured: AtomicU64,
    /// Capture polls that had no new frame.
    pub skipped: AtomicU64,
    /// Access units the encoder produced.
    pub encoded: AtomicU64,
    /// RTP bytes sent.
    pub bytes: AtomicU64,
    /// RTP packets retransmitted on request.
    pub repaired: AtomicU64,
}

/// State shared by all threads of a session. Locks are held only for short copies.
pub(super) struct Shared {
    /// Set once to end every worker.
    stop: AtomicBool,
    pub session_id: u64,
    /// Written by [`Self::connect`] and [`Self::disconnect`].
    pub client: RwLock<Option<ClientTarget>>,
    /// Accepted hellos so far. It never restarts, unlike the client it numbers.
    client_generation: AtomicU64,
    /// Real output rectangles. The combined capture is masked to their union.
    pub screens: RwLock<Vec<MonitorRect>>,
    pub rendering: Mutex<Rendering>,
    streams: [StreamState; MAX_MONITORS],
    pub encoder: EncoderSettings,
    pub video: VideoCounters,
    /// Recently sent packets, oldest first.
    pub repairs: Mutex<VecDeque<CachedRtp>>,
    pub repair_budget: Mutex<RepairBudget>,
    pub cursor: Mutex<CursorSprite>,
    /// Incremented when `cursor` moves or changes shape.
    pub cursor_generation: AtomicU64,
    pub cursor_map: Mutex<CursorMap>,
    pub cursor_claim: Mutex<Option<CursorClaim>>,
    /// Last Hand Mouse input. Held while the pointer moves, so physical routing cannot interleave.
    pub cursor_hand_at: Mutex<Option<Instant>>,
}
impl Shared {
    pub fn new(session_id: u64, screens: Vec<MonitorRect>, bitrate_bps: u32) -> Self {
        Self {
            stop: AtomicBool::new(false),
            session_id,
            client: RwLock::new(None),
            client_generation: AtomicU64::new(0),
            screens: RwLock::new(screens),
            rendering: Mutex::new(Rendering {
                peer: None,
                active: true,
                max_fps: None,
            }),
            streams: std::array::from_fn(|_| StreamState {
                active: AtomicBool::new(true),
                ..StreamState::default()
            }),
            encoder: EncoderSettings {
                quality: AtomicU32::new(0),
                bitrate: AtomicU32::new(bitrate_bps),
                generation: AtomicU64::new(0),
            },
            video: VideoCounters::default(),
            repairs: Mutex::new(VecDeque::new()),
            repair_budget: Mutex::new(RepairBudget::new()),
            cursor: Mutex::new(CursorSprite {
                root_x: 0,
                root_y: 0,
                hotspot_x: 0,
                hotspot_y: 0,
                width: 0,
                height: 0,
                pixels: Vec::new(),
            }),
            cursor_generation: AtomicU64::new(0),
            cursor_map: Mutex::new(CursorMap {
                surfaces: Vec::new(),
                scale: [0.001, 0.001],
                received: Instant::now(),
            }),
            cursor_claim: Mutex::new(None),
            cursor_hand_at: Mutex::new(None),
        }
    }
    pub fn stop(&self) {
        self.stop.store(true, Ordering::Relaxed);
    }
    pub fn stopping(&self) -> bool {
        self.stop.load(Ordering::Relaxed)
    }
    /// Replace the client. The previous client's cursor state goes first, so that the cursor
    /// worker never routes the new client through the old topology.
    pub fn connect(&self, control: SocketAddr, video_port: u16) {
        lock(&self.cursor_map).surfaces.clear();
        lock(&self.cursor_claim).take();
        let generation = self.client_generation.fetch_add(1, Ordering::Relaxed) + 1;
        *write(&self.client) = Some(ClientTarget::new(control, video_port, generation));
    }
    /// Start, move or stop the sound for the connected client. Any hello can change this.
    pub fn set_audio_port(&self, from: SocketAddr, port: Option<u16>) {
        if let Some(client) = write(&self.client).as_mut() {
            if client.control == from {
                client.audio_port = port;
            }
        }
    }
    pub fn disconnect(&self) {
        *write(&self.client) = None;
    }
    /// The authorization test for control messages: `from` is the connected client.
    pub fn is_client(&self, from: SocketAddr) -> bool {
        self.client_address() == Some(from)
    }
    /// Window streams arrive on their own TCP ports, so they are matched by address only. Those of
    /// a headset on a USB cable come from adb, which has another loopback address than the relay.
    pub fn is_client_ip(&self, ip: IpAddr) -> bool {
        self.client_address()
            .is_some_and(|peer| peer.ip() == ip || (peer.ip().is_loopback() && ip.is_loopback()))
    }
    pub fn client_address(&self) -> Option<SocketAddr> {
        read(&self.client).as_ref().map(|client| client.control)
    }
    pub fn streams(&self) -> &[StreamState; MAX_MONITORS] {
        &self.streams
    }
    pub fn stream(&self, index: u8) -> &StreamState {
        &self.streams[usize::from(index)]
    }
    pub fn stream_running(&self, index: u8) -> bool {
        !self.stopping() && self.stream(index).active.load(Ordering::Relaxed)
    }
    pub fn request_all_keyframes(&self) {
        for stream in &self.streams {
            stream.keyframe_requested.store(true, Ordering::Relaxed);
        }
    }
    pub fn claim_cursor(&self, key: &str, root: [f64; 2]) {
        *lock(&self.cursor_claim) = Some(CursorClaim {
            key: key.to_owned(),
            root,
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_the_connected_peer_is_authorized() {
        let shared = Shared::new(1, Vec::new(), 1);
        let peer: SocketAddr = "127.0.0.1:4000".parse().unwrap();
        let other: SocketAddr = "127.0.0.1:4001".parse().unwrap();
        assert!(!shared.is_client(peer));
        *write(&shared.client) = Some(ClientTarget::new(peer, 48000, 1));
        assert!(shared.is_client(peer));
        assert!(!shared.is_client(other));
        assert!(shared.is_client_ip(other.ip()));
    }

    #[test]
    fn only_the_headset_that_asked_gets_fewer_pictures() {
        let peer: SocketAddr = "127.0.0.1:4000".parse().unwrap();
        let other: SocketAddr = "127.0.0.1:4001".parse().unwrap();
        let mut rendering = Rendering {
            peer: Some(peer),
            active: true,
            max_fps: None,
        };
        let interval = |fps: f64| Duration::from_secs_f64(1.0 / fps);
        assert_eq!(rendering.interval_for(peer, 30), interval(30.0));
        rendering.max_fps = Some(15);
        assert_eq!(rendering.interval_for(peer, 30), interval(15.0));
        assert_eq!(rendering.interval_for(other, 30), interval(30.0));
        // A limit never makes a stream faster than it was started.
        assert_eq!(rendering.interval_for(peer, 10), interval(10.0));
    }

    #[test]
    fn window_streams_over_usb_belong_to_the_relay_and_not_to_a_client_on_the_network() {
        let shared = Shared::new(1, Vec::new(), 1);
        let adb: IpAddr = "127.0.0.1".parse().unwrap();
        shared.connect("127.47.183.152:4000".parse().unwrap(), 48000);
        assert!(shared.is_client_ip(adb));
        assert!(!shared.is_client_ip("192.168.1.5".parse().unwrap()));
        shared.connect("192.168.1.5:4000".parse().unwrap(), 48000);
        assert!(!shared.is_client_ip(adb));
    }

    #[test]
    fn a_client_that_returns_after_a_goodbye_is_a_new_one() {
        let shared = Shared::new(1, Vec::new(), 1);
        let peer: SocketAddr = "127.0.0.1:4000".parse().unwrap();
        let generation = || {
            read(&shared.client)
                .as_ref()
                .map(|client| client.generation)
        };
        shared.connect(peer, 48000);
        assert_eq!(generation(), Some(1));
        shared.disconnect();
        assert_eq!(generation(), None);
        // Capture workers force a keyframe only for a generation they have not seen.
        shared.connect(peer, 48000);
        assert_eq!(generation(), Some(2));
    }

    #[test]
    fn the_old_cursor_topology_is_gone_before_the_new_client_is_visible() {
        let shared = Shared::new(1, Vec::new(), 1);
        let old: SocketAddr = "127.0.0.1:4000".parse().unwrap();
        let new: SocketAddr = "127.0.0.1:4001".parse().unwrap();
        shared.connect(old, 48000);
        shared.claim_cursor("pane", [1.0, 2.0]);
        let entered = std::sync::Barrier::new(2);
        std::thread::scope(|scope| {
            // While the cursor worker still uses the map, the old client must stay.
            let map = lock(&shared.cursor_map);
            scope.spawn(|| {
                entered.wait();
                shared.connect(new, 48000);
            });
            entered.wait();
            for _ in 0..50 {
                assert_eq!(shared.client_address(), Some(old));
                std::thread::sleep(Duration::from_millis(1));
            }
            drop(map);
        });
        assert_eq!(shared.client_address(), Some(new));
        assert!(lock(&shared.cursor_claim).is_none());
    }

    #[test]
    fn stream_ports_count_up_from_the_base_port_and_wrap() {
        let peer: SocketAddr = "127.0.0.1:4000".parse().unwrap();
        assert_eq!(ClientTarget::new(peer, 48000, 1).monitor_port(5), 48005);
        assert_eq!(ClientTarget::new(peer, u16::MAX, 1).monitor_port(1), 0);
    }

    #[test]
    fn repairs_are_capped_within_one_window() {
        let mut budget = RepairBudget::new();
        budget.window_started = Instant::now() + Duration::from_secs(60);
        assert_eq!((0..100).filter(|_| budget.take()).count(), 64);
        budget.window_started = Instant::now() - RepairBudget::WINDOW;
        assert!(budget.take());
    }

    #[test]
    fn encoder_generation_moves_only_when_a_setting_changes() {
        let shared = Shared::new(1, Vec::new(), 5);
        assert!(!shared.encoder.update(0, 5));
        assert_eq!(shared.encoder.generation(), 0);
        assert!(shared.encoder.update(1, 5));
        assert!(shared.encoder.update(1, 6));
        assert_eq!(shared.encoder.generation(), 2);
    }

    #[test]
    fn a_capture_socket_is_withdrawn_when_its_guard_drops() {
        let socket = CaptureSocket::default();
        assert!(!socket.shutdown());
        let published = socket.publish(-1);
        assert!(socket.shutdown());
        drop(published);
        assert!(!socket.shutdown());
    }
}
