//! The control loop: one thread that owns the control socket, the input devices, the
//! display pool and the lifetime of every stream worker.
use super::audio::audio_loop;
use super::cursor::cursor_loop;
use super::display::DisplayJob;
use super::messages::MessageHistory;
use super::pointer::InputDevices;
use super::resources::Sampler;
use super::shared::{Shared, MAX_MONITORS};
use super::streaming::{launch_streams, source_hellos, stop_streams};
use super::topology::{self, TopologyChange};
use super::transport::{send_beacon, send_hello, send_json, send_reload};
use super::{usb, window, ServeOpts, Source};
use crate::core::{monotonic_ns, MonitorRect};
use crate::error::Result;
use crate::platform::x11::{self, monitor_pool::MonitorPool, X11Pointer};
use floatdesk_protocol::{decode_packet, ControlPacket, MonitorHello};
use std::net::{SocketAddr, UdpSocket};
use std::sync::atomic::Ordering;
use std::sync::mpsc::Receiver;
use std::sync::Arc;
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

/// State of the control thread, which receives the packets of the client and answers them. Other
/// threads see only `shared`.
pub(super) struct Session<'a> {
    pub opts: &'a ServeOpts,
    /// Present with `--existing`, where the client may manage displays. A display job
    /// takes it and leaves an empty placeholder until the job finishes.
    pub pool: Option<&'a mut MonitorPool>,
    pub shared: Arc<Shared>,
    pub socket: UdpSocket,
    pub pointer: InputDevices,
    /// Active outputs by connector name. Empty without `--existing`.
    pub sources: Vec<Source>,
    /// Captured rectangles: the combined desktop, or each created monitor.
    pub monitors: Vec<MonitorRect>,
    pub hellos: Vec<MonitorHello>,
    pub stream_threads: Vec<JoinHandle<()>>,
    pub history: MessageHistory,
    pub display_job: Option<DisplayJob>,
    pub topology: Receiver<TopologyChange>,
    /// Topology observed before this instant predates our own last display change.
    pub topology_epoch: Instant,
    /// The workspace status outgrew a datagram. Kept so that it is reported once.
    pub status_oversized: bool,
    resources: Sampler,
    /// The shell's windows and the focused window, as the client was last told.
    window_state: (u64, Option<u32>),
    last_heartbeat: Instant,
    last_stats: Instant,
    /// Capture progress at the previous watchdog check.
    last_progress: [u64; MAX_MONITORS],
    audio_thread: JoinHandle<()>,
    cursor_thread: JoinHandle<()>,
    topology_thread: JoinHandle<()>,
}

/// What [`Session::publish_window_change`] compares.
fn observed_window_state() -> (u64, Option<u32>) {
    (
        x11::windows::system_revision(),
        x11::windows::observed_active_window(),
    )
}

impl<'a> Session<'a> {
    /// Open the devices and sockets, then start the workers. Nothing is encoded until a
    /// client hello arrives.
    pub fn start(
        monitors: Vec<MonitorRect>,
        opts: &'a ServeOpts,
        pool: Option<&'a mut MonitorPool>,
        sources: Vec<Source>,
    ) -> Result<Self> {
        if let Err(error) = x11::notify_layout_clients() {
            tracing::warn!(%error,"Could not synchronize desktop layout consumers")
        }
        let pointer = X11Pointer::open()?;
        let cursor_pointer = pointer.clone();
        let pointer = InputDevices::open(pointer);
        x11::typing::start();
        let socket = UdpSocket::bind(opts.listen)?;
        socket.set_nonblocking(true)?;
        let cursor_socket = socket.try_clone()?;
        let topology_socket = socket.try_clone()?;
        let hellos = source_hellos(&monitors, &sources);
        let screens = if sources.is_empty() {
            monitors.clone()
        } else {
            sources.iter().map(|(_, rect)| *rect).collect()
        };
        let shared = Arc::new(Shared::new(monotonic_ns(), screens, opts.bitrate_bps));
        if let Some(port) = opts.listen.port().checked_add(2) {
            window::start(
                Arc::clone(&shared),
                SocketAddr::new(opts.listen.ip(), port),
                opts.encoder.clone(),
                opts.fps,
            );
        }
        usb::start(&shared, opts.listen);
        let stop_flag = Arc::clone(&shared);
        if let Err(error) = ctrlc::set_handler(move || stop_flag.stop()) {
            tracing::warn!(%error,"Could not install the shutdown handler");
        }

        let stream_threads = launch_streams(&shared, &monitors, &hellos, opts);
        tracing::info!(listen = %opts.listen, "waiting for a client hello");
        let audio_shared = Arc::clone(&shared);
        let audio_thread = thread::spawn(move || audio_loop(&audio_shared));
        let cursor_shared = Arc::clone(&shared);
        let cursor_thread =
            thread::spawn(move || cursor_loop(cursor_shared, cursor_socket, cursor_pointer));
        let (topology_thread, topology) = topology::watch(
            Arc::clone(&shared),
            topology_socket,
            opts.existing.then(|| sources.clone()),
        );
        Ok(Self {
            opts,
            pool,
            shared,
            socket,
            pointer,
            sources,
            monitors,
            hellos,
            stream_threads,
            history: MessageHistory::default(),
            display_job: None,
            topology,
            topology_epoch: Instant::now(),
            status_oversized: false,
            resources: Sampler::new(),
            window_state: observed_window_state(),
            last_heartbeat: Instant::now() - Duration::from_secs(2),
            last_stats: Instant::now(),
            last_progress: [0; MAX_MONITORS],
            audio_thread,
            cursor_thread,
            topology_thread,
        })
    }

    /// Run until the process is asked to stop or `--duration` elapses.
    pub fn run(&mut self) -> Result<()> {
        let started = Instant::now();
        let mut datagram = vec![0u8; 65535];
        while !self.shared.stopping() {
            if self
                .opts
                .duration
                .is_some_and(|limit| started.elapsed() >= limit)
            {
                break;
            }
            self.receive_packets(&mut datagram)?;
            self.finish_display_job()?;
            self.apply_topology_change()?;
            self.pointer.expire();
            self.publish_window_change();
            self.send_heartbeat();
            self.check_streams();
            thread::sleep(Duration::from_millis(8));
        }
        Ok(())
    }

    /// Stop every worker and release held input. Call this after `run`, even if it failed.
    pub fn shutdown(mut self) {
        self.recover_display_pool();
        self.shared.stop();
        self.pointer.release();
        stop_streams(&self.shared, &mut self.stream_threads);
        for (name, thread) in [
            ("audio", self.audio_thread),
            ("cursor", self.cursor_thread),
            ("topology", self.topology_thread),
        ] {
            if thread.join().is_err() {
                tracing::error!("{name} worker panicked");
            }
        }
    }

    fn receive_packets(&mut self, datagram: &mut [u8]) -> Result<()> {
        loop {
            let (size, from) = match self.socket.recv_from(datagram) {
                Ok(received) => received,
                Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => return Ok(()),
                Err(error) => return Err(error.into()),
            };
            match decode_packet(&datagram[..size]) {
                Ok(packet) => self.handle_packet(packet, from)?,
                Err(error) => tracing::debug!(%from, "ignored control datagram: {error}"),
            }
        }
    }

    /// The shell's own windows or the focus changed, so do not wait for the next heartbeat.
    fn publish_window_change(&mut self) {
        let state = observed_window_state();
        if self.display_job.is_none() && state != self.window_state {
            if let Some(client) = self.shared.client_address() {
                self.publish_workspace(client, 0);
            }
            self.window_state = state;
        }
    }

    /// Once a second: announce the host, and send the client the streams, load and state of the
    /// workspace. During a display job the client only hears that it is still running.
    fn send_heartbeat(&mut self) {
        if self.last_heartbeat.elapsed() < Duration::from_secs(1) {
            return;
        }
        send_hello(&self.shared, &self.socket, &self.hellos);
        let stats = self.resources.sample(&self.shared);
        let client = self.shared.client_address();
        if let Some(client) = client {
            send_json(&self.socket, &stats, client);
        }
        if !self.opts.listen.ip().is_loopback() {
            send_beacon(self.opts.listen.port());
        }
        if self.display_job.is_some() {
            send_reload(&self.shared, &self.socket, true);
        } else if let Some(client) = client {
            self.publish_workspace(client, 0);
        }
        self.last_heartbeat = Instant::now();
    }

    /// Reset captures that made no progress since the last check, and log the totals.
    fn check_streams(&mut self) {
        if self.last_stats.elapsed() < Duration::from_secs(2) {
            return;
        }
        let client_waiting = self.shared.client_address().is_some();
        let streams = self.shared.streams();
        for (monitor, (stream, previous)) in streams.iter().zip(&mut self.last_progress).enumerate()
        {
            let progress = stream.progress.load(Ordering::Relaxed);
            if client_waiting
                && stream.active.load(Ordering::Relaxed)
                && progress == *previous
                && stream.capture_socket.shutdown()
            {
                tracing::error!(monitor, "capture made no progress, resetting connection");
            }
            *previous = progress;
        }
        let video = &self.shared.video;
        tracing::info!(
            frames = video.captured.load(Ordering::Relaxed),
            skipped = video.skipped.load(Ordering::Relaxed),
            bytes = video.bytes.load(Ordering::Relaxed),
            repairs = video.repaired.load(Ordering::Relaxed),
            monitor_capture = ?streams.iter().enumerate().map(|(index, stream)| {
                let at = stream.last_capture_ns.load(Ordering::Relaxed);
                let age_ms = (at != 0).then(|| monotonic_ns().saturating_sub(at) / 1_000_000);
                let generation = stream.last_capture_generation.load(Ordering::Relaxed);
                (index, age_ms, generation, stream.active.load(Ordering::Relaxed))
            }).collect::<Vec<_>>(),
            "session"
        );
        self.last_stats = Instant::now();
    }

    /// Handle one packet. Those that change displays or carry JSON have their own handlers.
    fn handle_packet(&mut self, packet: ControlPacket, from: SocketAddr) -> Result<()> {
        match packet {
            ControlPacket::Workspace { json } => self.handle_message(&json, from),
            ControlPacket::MonitorCommand {
                request_id,
                action,
                index,
                width,
                height,
            } => {
                let command = super::display::DisplayCommand {
                    request_id,
                    action,
                    index: usize::from(index),
                    width,
                    height,
                    positions: serde_json::Value::Null,
                };
                self.handle_display_command(command, from)
            }
            packet => {
                self.handle_datagram(packet, from);
                Ok(())
            }
        }
    }
}
