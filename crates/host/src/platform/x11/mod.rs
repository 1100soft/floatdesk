//! X11/XCB host path: RandR 1.5 logical monitors, MIT-SHM capture, XDamage,
//! and an XFixes cursor that is never burned into the video.

mod arrange;
mod capture;
mod cursor;
mod display;
mod doctor;
mod layout_notice;
mod link;
pub mod monitor_pool;
pub mod monitor_watch;
mod mouse;
pub mod typing;
pub mod windows;

#[cfg(test)]
mod notification_checks;
#[cfg(test)]
mod pointer_device_tests;

pub use capture::X11Capture;
pub use cursor::X11Cursor;
pub use display::X11Display;
pub use doctor::doctor_report;
pub use layout_notice::notify_layout_clients;
pub use link::{FrameBuffer, X11Link};
pub use mouse::X11Mouse;

/// Where the host keeps small state files between runs.
pub fn state_dir() -> std::path::PathBuf {
    if let Ok(dir) = std::env::var("XDG_STATE_HOME") {
        if !dir.is_empty() {
            return std::path::PathBuf::from(dir).join("floatdesk");
        }
    }
    let home = std::env::var("HOME").unwrap_or_else(|_| ".".into());
    std::path::PathBuf::from(home).join(".local/state/floatdesk")
}
