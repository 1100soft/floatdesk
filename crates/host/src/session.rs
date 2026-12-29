//! The streaming session. One control loop ([`control`]) owns the socket, input devices and
//! displays. Each monitor has its own capture thread, encoder and RTP stream. The cursor is
//! polled independently and composited into captured frames. Magnified windows stream over
//! their own TCP connections, and sound has its own thread and port. Nothing is encoded until a
//! client hello arrives. A headset on a USB cable looks like any other client ([`usb`]).

mod audio;
mod control;
mod cursor;
mod cursor_map;
mod datagrams;
mod display;
mod messages;
mod pointer;
mod receiver;
mod resources;
mod shared;
mod streaming;
mod topology;
mod transport;
mod usb;
mod window;
pub use receiver::receive;

use crate::core::{data_dir, epoch_ns, DisplayBackend, MonitorRect};
use crate::error::{Error, Result};
use crate::platform::x11::monitor_pool::{desktop_rect, MonitorPool};
use crate::platform::x11::X11Display;
use std::net::SocketAddr;
use std::time::Duration;

/// An active output: its connector name and desktop rectangle.
type Source = (String, MonitorRect);

/// Options of `floatdesk serve`.
pub struct ServeOpts {
    pub listen: SocketAddr,
    /// Displays to create, and their size in pixels. Not used with `existing`.
    pub monitors: u8,
    pub width: u16,
    pub height: u16,
    pub fps: u32,
    pub bitrate_bps: u32,
    /// Stream the desktop as it is instead of creating displays.
    pub existing: bool,
    /// Name of a GStreamer encoder, or `auto`.
    pub encoder: String,
    pub duration: Option<Duration>,
}

/// Stream until the process is asked to stop. Created displays are removed again at the end.
pub fn serve(opts: ServeOpts) -> Result<()> {
    epoch_ns(); // Start the RTP clock before any worker reads it.
    let mut display = X11Display::open()?;
    let mut pool = MonitorPool::new();
    if opts.existing {
        restore_virtual_displays();
        let sources = existing_sources(&pool, &display)?;
        let monitors = vec![desktop_rect(&sources)?];
        return stream(monitors, &opts, Some(&mut pool), sources);
    }
    let monitors = display.create_virtual(opts.monitors, opts.width, opts.height)?;
    if monitors.is_empty() {
        return Err(Error::Msg("no monitors to stream".into()));
    }
    let result = stream(monitors, &opts, None, Vec::new());
    display.restore()?;
    result
}

fn stream(
    monitors: Vec<MonitorRect>,
    opts: &ServeOpts,
    pool: Option<&mut MonitorPool>,
    sources: Vec<Source>,
) -> Result<()> {
    let session = control::Session::start(monitors, opts, pool, sources)?;
    run_to_shutdown(session, control::Session::run, control::Session::shutdown)
}

/// A session that failed still owns workers, held input and a display change in progress.
fn run_to_shutdown<S>(
    mut session: S,
    run: impl FnOnce(&mut S) -> Result<()>,
    shutdown: impl FnOnce(S),
) -> Result<()> {
    let result = run(&mut session);
    shutdown(session);
    result
}

fn restore_virtual_displays() {
    let script = data_dir().join("scripts/auto-virtual-displays.py");
    match std::process::Command::new("python3").arg(&script).status() {
        Ok(status) if status.success() => {}
        Ok(status) => tracing::warn!(%status, "Virtual display setup did not finish"),
        Err(error) => tracing::warn!(%error, "Could not run the virtual display setup"),
    }
}

fn existing_sources(pool: &MonitorPool, display: &X11Display) -> Result<Vec<Source>> {
    pool.sources().or_else(|error| {
        tracing::warn!(%error,"XRandR catalogue unavailable; streaming primary display only");
        Ok(vec![("existing-0".into(), display.primary()?)])
    })
}

/// Create one display, list the result and remove it again.
pub fn trial() -> Result<()> {
    let mut display = X11Display::open()?;
    let created = display.create_virtual(1, 1280, 720)?;
    println!("created {} logical monitor(s):", created.len());
    for (name, info) in display.list_monitors()? {
        println!(
            "  {name} {}x{}+{}+{} outputs {}",
            info.width,
            info.height,
            info.x,
            info.y,
            info.outputs.len()
        );
    }
    display.restore()?;
    let fb = display.link().geometry()?;
    println!("restored framebuffer {}x{}", fb.width, fb.height);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_failed_session_is_shut_down_and_reports_its_error() {
        let mut stopped = 0;
        let failed = run_to_shutdown((), |_| Err(Error::Msg("socket".into())), |_| stopped += 1);
        assert_eq!(failed.unwrap_err().to_string(), "socket");
        assert!(run_to_shutdown((), |_| Ok(()), |_| stopped += 1).is_ok());
        assert_eq!(stopped, 2);
    }
}
