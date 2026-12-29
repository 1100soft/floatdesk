//! Where a window is on the screen, with and without the frame of the window manager.

use crate::error::Result;
use crate::platform::x11::X11Link;
use x11rb::protocol::xproto::{AtomEnum, ConnectionExt as _};

/// A rectangle in root pixels and the window whose pixels fill it.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct WindowCaptureBounds {
    pub capture_id: u32,
    pub x: i32,
    pub y: i32,
    pub width: u32,
    pub height: u32,
}

impl WindowCaptureBounds {
    fn rect(&self) -> (i32, i32, u32, u32) {
        (self.x, self.y, self.width, self.height)
    }
}

/// The rectangle of exactly this X window, without its frame.
pub(super) fn own_bounds(link: &X11Link, window: u32) -> Result<WindowCaptureBounds> {
    let geometry = link.conn.get_geometry(window)?.reply()?;
    let position = link
        .conn
        .translate_coordinates(window, link.root, 0, 0)?
        .reply()?;
    Ok(WindowCaptureBounds {
        capture_id: window,
        x: position.dst_x.into(),
        y: position.dst_y.into(),
        width: geometry.width.into(),
        height: geometry.height.into(),
    })
}

/// The rectangle of a window including its frame, whose size the window manager publishes.
/// `capture_id` stays the client window.
pub fn window_frame_bounds(link: &X11Link, window: u32) -> Result<WindowCaptureBounds> {
    let client = own_bounds(link, window)?;
    let property = link.atom(b"_NET_FRAME_EXTENTS")?;
    let extents = link.values(window, property, AtomEnum::CARDINAL)?;
    let Some(&[left, right, top, bottom]) = extents.first_chunk() else {
        return Ok(client);
    };
    let [left, right, top, bottom] = [left, right, top, bottom].map(i64::from);
    let x = i64::from(client.x) - left;
    let y = i64::from(client.y) - top;
    let width = i64::from(client.width) + left + right;
    let height = i64::from(client.height) + top + bottom;
    Ok(WindowCaptureBounds {
        capture_id: window,
        x: i32::try_from(x).unwrap_or(client.x),
        y: i32::try_from(y).unwrap_or(client.y),
        width: u32::try_from(width).unwrap_or(client.width),
        height: u32::try_from(height).unwrap_or(client.height),
    })
}

/// Convert a rectangle that includes the frame to the client rectangle that
/// `_NET_MOVERESIZE_WINDOW` expects with static gravity.
pub(super) fn client_geometry_from_presented(
    x: i32,
    y: i32,
    width: u32,
    height: u32,
    extents: &[u32],
) -> (i32, i32, u32, u32) {
    let Some(&[left, right, top, bottom]) = extents.first_chunk() else {
        return (x, y, width, height);
    };
    if [left, right, top, bottom] == [0; 4] {
        return (x, y, width, height);
    }
    // Any client can write these values, so they may be far outside the screen.
    let offset = |value: u32| i32::try_from(value).unwrap_or(i32::MAX);
    (
        x.saturating_add(offset(left)),
        y.saturating_add(offset(top)),
        width.saturating_sub(left.saturating_add(right)).max(1),
        height.saturating_sub(top.saturating_add(bottom)).max(1),
    )
}

/// The window to read pixels from: the ancestor that exactly covers the published frame, so that
/// decorations are included, or else the client itself.
pub fn window_capture_target(link: &X11Link, window: u32) -> Result<WindowCaptureBounds> {
    let frame = window_frame_bounds(link, window)?;
    let client = own_bounds(link, window)?;
    if frame.rect() == client.rect() {
        return Ok(client);
    }
    let mut current = window;
    loop {
        let parent = link.conn.query_tree(current)?.reply()?.parent;
        if parent == 0 || parent == link.root || parent == current {
            return Ok(client);
        }
        let candidate = own_bounds(link, parent)?;
        if candidate.rect() == frame.rect() {
            return Ok(candidate);
        }
        current = parent;
    }
}
