//! The windows of the desktop: which ones the headset can show, which belong together, and the
//! actions the wearer applies to them.
//!
//! Window titles are never sent to the headset. Windows can disappear between any two requests,
//! so a failed request about one window means that this window is left out.
//!
//! All rectangles are in root pixels and include the frame drawn by the window manager.

mod actions;
mod bounds;
mod catalogue;
mod companions;
mod grouping;
mod kwin;
mod occluders;
mod shell;
#[cfg(test)]
mod shell_menu_checks;
#[cfg(test)]
mod tests;

pub use actions::{activate, focus_without_raise, raise_owned_popup, window_action};
pub use bounds::{window_capture_target, window_frame_bounds, WindowCaptureBounds};
pub use catalogue::{catalogue, observed_active_window, observed_catalogue};
pub use companions::{capture_bounds, detach_far_popups, owned_popup, window_popups};
pub use occluders::occluders;
#[cfg(test)]
pub use shell::system_catalogue;
pub use shell::{observed_system_catalogue, system_revision};

use serde::Serialize;

/// One window as sent to the headset. The JSON field names, and which fields are left out, are
/// part of the protocol.
#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct FocusWindow {
    pub id: u32,
    pub x: i32,
    pub y: i32,
    pub width: u32,
    pub height: u32,
    /// A dock, such as a Plasma panel.
    pub panel: bool,
    /// The window this one belongs to, by WM_TRANSIENT_FOR or by a rule in `grouping`.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub transient_for: Option<u32>,
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    pub modal: bool,
    /// A far child streams from its own capture instead of its owner's atlas.
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    pub detached: bool,
}

impl FocusWindow {
    /// A plain window without an owner.
    fn new(id: u32, bounds: WindowCaptureBounds) -> Self {
        Self {
            id,
            x: bounds.x,
            y: bounds.y,
            width: bounds.width,
            height: bounds.height,
            panel: false,
            transient_for: None,
            modal: false,
            detached: false,
        }
    }
}
