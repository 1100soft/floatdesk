//! Per-monitor stream workers: capture, encode, RTP pacing and recovery.
use super::cursor::paint_cursor_scaled;
use super::shared::{lock, read, CachedRtp, ClientTarget, Shared};
use super::{ServeOpts, Source};
use crate::core::{epoch_ns, monotonic_ns, CaptureBackend, EncodeBackend, MonitorRect};
use crate::error::{Error, Result};
use crate::media::desktop_mask::DesktopMask;
use crate::media::{EncodedOutput, GstEncoder};
use crate::platform::x11::monitor_pool::stream_size;
use crate::platform::x11::X11Capture;
use floatdesk_protocol::{
    allocate_bitrate, rtp_timestamp, MonitorHello, MonitorLoad, RtpH264Packetizer,
};
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

const MIN_BITRATE: u32 = 400_000;
/// Packets kept for retransmission, across all monitors.
const REPAIR_CACHE: usize = 2048;

/// What one monitor's workers were started with.
struct StreamPlan {
    rect: MonitorRect,
    encoder: String,
    fps: u32,
    /// This monitor's part of `total_bitrate`. Live settings change the total, and the
    /// monitor keeps the same share of it.
    bitrate: u32,
    total_bitrate: u32,
}
impl StreamPlan {
    fn live_bitrate(&self, shared: &Shared) -> u32 {
        let total = u64::from(shared.encoder.bitrate.load(Ordering::Relaxed));
        let share = total * u64::from(self.bitrate) / u64::from(self.total_bitrate);
        u32::try_from(share).unwrap_or(u32::MAX)
    }
}

/// Describe the streams for a new client. Every call assigns new SSRCs.
pub(super) fn source_hellos(monitors: &[MonitorRect], sources: &[Source]) -> Vec<MonitorHello> {
    monitors
        .iter()
        .map(|r| {
            let (width, height) = stream_size(*r);
            MonitorHello {
                index: r.index,
                width,
                height,
                port: 0,
                ssrc: ssrc_for(r.index),
                name: if sources.is_empty() {
                    r.name()
                } else {
                    "existing-0".into()
                },
            }
        })
        .collect()
}

fn ssrc_for(index: u8) -> u32 {
    let mixed = monotonic_ns() ^ 0x9E37_79B9u64.wrapping_mul(u64::from(index) + 1);
    (mixed as u32).max(1)
}

/// Start one thread per captured rectangle and divide the bit rate among them.
pub(super) fn launch_streams(
    shared: &Arc<Shared>,
    monitors: &[MonitorRect],
    hellos: &[MonitorHello],
    opts: &ServeOpts,
) -> Vec<JoinHandle<()>> {
    let loads: Vec<_> = monitors
        .iter()
        .enumerate()
        .map(|(i, r)| MonitorLoad {
            index: r.index,
            focused: i == 0,
            damaged: false,
            visible: true,
        })
        .collect();
    let bitrates = allocate_bitrate(opts.bitrate_bps, &loads);
    monitors
        .iter()
        .zip(hellos)
        .zip(bitrates)
        .map(|((rect, hello), bitrate)| {
            let shared = Arc::clone(shared);
            let ssrc = hello.ssrc;
            shared
                .stream(rect.index)
                .ssrc
                .store(ssrc, Ordering::Relaxed);
            let plan = StreamPlan {
                rect: *rect,
                encoder: opts.encoder.clone(),
                fps: opts.fps.max(1),
                bitrate,
                total_bitrate: opts.bitrate_bps.max(1),
            };
            thread::spawn(move || stream_loop(&shared, &plan, ssrc))
        })
        .collect()
}

/// Reconnect capture and encoder until the stream is stopped.
fn stream_loop(shared: &Shared, plan: &StreamPlan, ssrc: u32) {
    let monitor = plan.rect.index;
    // Preserve RTP sequence numbers across capture/encoder reconnections.
    let mut packetizer = RtpH264Packetizer::new(ssrc);
    while shared.stream_running(monitor) {
        if let Err(err) = stream_monitor(shared, plan, &mut packetizer) {
            if shared.stream_running(monitor) {
                tracing::error!(monitor, "capture stopped, reconnecting: {err}");
            }
        }
        if shared.stopping() {
            break;
        }
        thread::sleep(Duration::from_millis(200));
    }
}

pub(super) fn stop_streams(shared: &Shared, threads: &mut Vec<JoinHandle<()>>) {
    for stream in shared.streams() {
        stream.active.store(false, Ordering::Relaxed);
    }
    for stream in shared.streams() {
        stream.capture_socket.shutdown();
    }
    for thread in threads.drain(..) {
        if thread.join().is_err() {
            tracing::error!("stream worker panicked");
        }
    }
}

/// Capture and encode one monitor until it stops, fails or its encoder settings change.
fn stream_monitor(
    shared: &Shared,
    plan: &StreamPlan,
    packetizer: &mut RtpH264Packetizer,
) -> Result<()> {
    let (width, height) = stream_size(plan.rect);
    let mut capture = X11Capture::open_scaled(plan.rect, width, height)?;
    // Declared after `capture`, so the socket is withdrawn before the connection closes.
    let _published = shared
        .stream(plan.rect.index)
        .capture_socket
        .publish(capture.connection_fd());
    let generation = shared.encoder.generation();
    let bitrate = plan.live_bitrate(shared);
    let mut encoder = GstEncoder::open_scaled_quality(
        &plan.encoder,
        crate::core::EncoderConfig {
            width: u32::from(width),
            height: u32::from(height),
            fps: plan.fps,
            bitrate_bps: bitrate.max(MIN_BITRATE),
        },
        capture.pixel_size(),
        shared.encoder.quality.load(Ordering::Relaxed),
    )?;
    let socket = UdpSocket::bind(SocketAddr::from((Ipv4Addr::UNSPECIFIED, 0)))?;
    encoder.set_bitrate(bitrate.max(MIN_BITRATE))?;
    let mut sender = VideoSender {
        shared,
        monitor: plan.rect.index,
        output: encoder.output(),
        packetizer,
        socket,
        pacer: VideoPacer::new(bitrate),
    };
    // Set by whichever side ends first, so that the other one follows.
    let done = AtomicBool::new(false);
    thread::scope(|scope| {
        let sending = scope.spawn(|| {
            let result = sender.run(&done);
            done.store(true, Ordering::Relaxed);
            result
        });
        let captured = capture_loop(shared, plan, generation, &mut capture, &mut encoder, &done);
        done.store(true, Ordering::Relaxed);
        let sent = sending
            .join()
            .map_err(|_| Error::Msg("Video sender panicked".into()))?;
        captured.and(sent)
    })
}

/// Capture, mask and hand frames to the encoder until the stream stops, the encoder settings change
/// or `done` is set. Another thread sends the result. After an error [`stream_loop`] starts again.
fn capture_loop(
    shared: &Shared,
    plan: &StreamPlan,
    encoder_generation: u64,
    capture: &mut X11Capture,
    encoder: &mut GstEncoder,
    done: &AtomicBool,
) -> Result<()> {
    let rect = plan.rect;
    let stream = shared.stream(rect.index);
    let mut seen_client = 0;
    let mut seen_cursor = 0;
    let mut last_capture: Option<Instant> = None;
    // The encoder can hold the last changed frame, so one more frame follows it.
    let mut pending_tail = false;
    let mut mask: Option<(Vec<MonitorRect>, DesktopMask)> = None;
    while !done.load(Ordering::Relaxed)
        && shared.stream_running(rect.index)
        && shared.encoder.generation() == encoder_generation
    {
        stream.progress.fetch_add(1, Ordering::Relaxed);
        let Some(target) = read(&shared.client).clone() else {
            thread::sleep(Duration::from_millis(20));
            continue;
        };
        let interval = {
            let rendering = lock(&shared.rendering);
            (!rendering.paused_for(target.control))
                .then(|| rendering.interval_for(target.control, plan.fps))
        };
        let Some(interval) = interval else {
            thread::sleep(Duration::from_millis(100));
            continue;
        };
        let screens = read(&shared.screens).clone();
        if mask
            .as_ref()
            .is_none_or(|(previous, _)| previous != &screens)
        {
            let (width, height) = capture.pixel_size();
            let updated = DesktopMask::new(rect, width, height, &screens);
            mask = Some((screens, updated));
            capture.note_cursor(); // Refresh the mask even on an otherwise static desktop.
        }
        let requested = stream.keyframe_requested.swap(false, Ordering::Relaxed);
        let force = target.generation != seen_client || requested;
        seen_client = target.generation;
        if force {
            encoder.request_keyframe();
        }
        let cursor_generation = shared.cursor_generation.load(Ordering::Relaxed);
        if cursor_generation != seen_cursor {
            seen_cursor = cursor_generation;
            capture.note_cursor();
        }
        let mut frame = capture.poll(interval, force)?;
        let tail = frame.is_none()
            && pending_tail
            && last_capture.is_some_and(|last| last.elapsed() >= interval);
        if tail {
            frame = capture.poll(interval, true)?;
        }
        let Some(mut frame) = frame else {
            shared.video.skipped.fetch_add(1, Ordering::Relaxed);
            thread::sleep(Duration::from_millis(2));
            continue;
        };
        stream
            .last_capture_ns
            .store(frame.monotonic_ns, Ordering::Relaxed);
        stream
            .last_capture_generation
            .store(frame.damage_generation, Ordering::Relaxed);
        last_capture = Some(Instant::now());
        pending_tail = !tail;
        paint_cursor_scaled(&mut frame, rect, &lock(&shared.cursor));
        tracing::trace!(
            generation = frame.damage_generation,
            capture_age_ns = monotonic_ns().saturating_sub(frame.monotonic_ns),
            "submitting capture"
        );
        if let Some((_, mask)) = &mask {
            mask.apply(&mut frame);
        }
        encoder.submit(&frame)?;
        shared.video.captured.fetch_add(1, Ordering::Relaxed);
    }
    Ok(())
}

/// Packetizes encoder output and sends it to the current client.
struct VideoSender<'a> {
    shared: &'a Shared,
    monitor: u8,
    output: EncodedOutput,
    packetizer: &'a mut RtpH264Packetizer,
    socket: UdpSocket,
    pacer: VideoPacer,
}
impl VideoSender<'_> {
    fn run(&mut self, done: &AtomicBool) -> Result<()> {
        while !done.load(Ordering::Relaxed) && self.shared.stream_running(self.monitor) {
            let target = read(&self.shared.client).clone();
            if let Some(target) = target {
                self.send_ready(&target)?;
            } else {
                thread::sleep(Duration::from_millis(10));
            }
        }
        Ok(())
    }

    /// Send the access units that are ready, waiting briefly for the first. The count is
    /// bounded so that a changed client is noticed.
    fn send_ready(&mut self, target: &ClientTarget) -> Result<()> {
        const MAX_UNITS: usize = 4;
        let dest = SocketAddr::new(target.control.ip(), target.monitor_port(self.monitor));
        let timestamp = rtp_timestamp(monotonic_ns(), epoch_ns());
        for sent in 0..MAX_UNITS {
            let wait_ns = if sent == 0 { 8_000_000 } else { 0 };
            let Some(unit) = self.output.pull_wait(wait_ns)? else {
                break;
            };
            self.shared.video.encoded.fetch_add(1, Ordering::Relaxed);
            for packet in self.packetizer.packetize(&unit.bytes, timestamp) {
                if !self.shared.stream_running(self.monitor) {
                    return Ok(());
                }
                self.pacer.wait(packet.len());
                match self.socket.send_to(&packet, dest) {
                    Ok(bytes) => {
                        let total = &self.shared.video.bytes;
                        total.fetch_add(bytes as u64, Ordering::Relaxed);
                        self.cache_for_repair(packet, target.control, dest);
                    }
                    Err(err) => tracing::debug!("video send: {err}"),
                }
            }
        }
        Ok(())
    }

    fn cache_for_repair(&self, packet: Vec<u8>, peer: SocketAddr, dest: SocketAddr) {
        let mut cache = lock(&self.shared.repairs);
        cache.push_back(CachedRtp {
            monitor: self.monitor,
            // Fixed RTP header fields, written by the packetizer.
            sequence: u16::from_be_bytes([packet[2], packet[3]]),
            ssrc: u32::from_be_bytes([packet[8], packet[9], packet[10], packet[11]]),
            peer,
            dest,
            bytes: packet,
        });
        if cache.len() > REPAIR_CACHE {
            cache.pop_front();
        }
    }
}

/// Bounds UDP bursts while allowing a short packet train. Control input is never delayed.
struct VideoPacer {
    next: Instant,
    bytes_per_second: f64,
}
impl VideoPacer {
    /// Bytes that may leave back to back.
    const TRAIN: f64 = 9600.0;

    fn new(bitrate: u32) -> Self {
        Self {
            next: Instant::now(),
            bytes_per_second: f64::from(bitrate.saturating_mul(4).clamp(8_000_000, 80_000_000))
                / 8.0,
        }
    }
    /// Account for `bytes` and return how long to wait before sending them.
    fn reserve(&mut self, now: Instant, bytes: usize) -> Duration {
        let burst = Duration::from_secs_f64(Self::TRAIN / self.bytes_per_second);
        let delay = self.next.saturating_duration_since(now + burst);
        self.next =
            self.next.max(now) + Duration::from_secs_f64(bytes as f64 / self.bytes_per_second);
        delay
    }
    fn wait(&mut self, bytes: usize) {
        let delay = self.reserve(Instant::now(), bytes);
        if !delay.is_zero() {
            thread::sleep(delay);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn packet_train_is_bounded_without_saving_idle_credit() {
        let mut pacer = VideoPacer::new(12_000_000);
        let now = Instant::now();
        pacer.next = now;
        assert_eq!(pacer.reserve(now, 9600), Duration::ZERO);
        assert_eq!(pacer.reserve(now, 1200), Duration::ZERO);
        assert!(pacer.reserve(now, 1200) >= Duration::from_micros(199));
        assert_eq!(
            pacer.reserve(now + Duration::from_secs(1), 1200),
            Duration::ZERO
        );
        assert!(pacer.next < now + Duration::from_millis(1001));
    }

    #[test]
    fn a_monitor_keeps_its_share_of_the_live_bitrate() {
        let shared = Shared::new(1, Vec::new(), 12_000_000);
        let plan = StreamPlan {
            rect: MonitorRect {
                index: 0,
                x: 0,
                y: 0,
                width: 800,
                height: 600,
            },
            encoder: "auto".into(),
            fps: 30,
            bitrate: 3_000_000,
            total_bitrate: 12_000_000,
        };
        assert_eq!(plan.live_bitrate(&shared), 3_000_000);
        shared.encoder.update(0, 200_000_000);
        assert_eq!(plan.live_bitrate(&shared), 50_000_000);
    }
}
