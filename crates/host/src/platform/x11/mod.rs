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
mod pointer;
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
pub use pointer::X11Pointer;

use std::ffi::OsString;
use std::path::PathBuf;

/// Where the host keeps small state files between runs.
///
/// Follows the XDG rules: an unset or empty `XDG_STATE_HOME` means `~/.local/state`. Returns `None`
/// if there is no home directory either.
fn user_state_dir() -> Option<PathBuf> {
    state_dir_from(std::env::var_os("XDG_STATE_HOME"), std::env::var_os("HOME"))
}

fn state_dir_from(state: Option<OsString>, home: Option<OsString>) -> Option<PathBuf> {
    let directory = |value: Option<OsString>| value.filter(|v| !v.is_empty()).map(PathBuf::from);
    let state = directory(state).or_else(|| Some(directory(home)?.join(".local/state")))?;
    Some(state.join("floatdesk"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn state_directory_ignores_empty_variables() {
        let from = |state: Option<&str>, home: Option<&str>| {
            state_dir_from(state.map(Into::into), home.map(Into::into))
        };
        let default = Some(PathBuf::from("/home/me/.local/state/floatdesk"));
        assert_eq!(from(None, Some("/home/me")), default);
        assert_eq!(from(Some(""), Some("/home/me")), default);
        assert_eq!(
            from(Some("/state"), Some("/home/me")),
            Some("/state/floatdesk".into())
        );
        assert_eq!(from(None, None), None);
        assert_eq!(from(Some(""), Some("")), None);
    }
}
