//! What covers a window on the screen.

use crate::error::Result;
use crate::platform::x11::X11Link;
use x11rb::connection::Connection as _;
use x11rb::protocol::xproto::{AtomEnum, ConnectionExt as _, MapState, WindowClass};

/// How many rectangles [`occluders`] returns at most.
const MAX_RECTANGLES: usize = 16;
/// How far above the client its top-level window is searched.
const MAX_FRAME_DEPTH: usize = 12;

/// Rectangles above the client's top-level frame, including unmanaged menus, as x, y, width and
/// height in root pixels. No names/content are read.
pub fn occluders(link: &X11Link, client: u32) -> Result<Vec<[i32; 4]>> {
    let mut frame = client;
    for _ in 0..MAX_FRAME_DEPTH {
        let parent = link.conn.query_tree(frame)?.reply()?.parent;
        if parent == link.root || parent == 0 {
            break;
        }
        frame = parent;
    }
    let stack = link.conn.query_tree(link.root)?.reply()?.children;
    let Some(index) = stack.iter().position(|window| *window == frame) else {
        return Ok(Vec::new());
    };
    Ok(stack[index + 1..]
        .iter()
        // A window that disappeared covers nothing.
        .filter_map(|window| covered_rectangle(link, *window).ok().flatten())
        .take(MAX_RECTANGLES)
        .collect())
}

/// The rectangle of a top-level window, or `None` if it does not cover anything.
fn covered_rectangle(link: &X11Link, id: u32) -> Result<Option<[i32; 4]>> {
    let attrs = link.conn.get_window_attributes(id)?.reply()?;
    if attrs.map_state != MapState::VIEWABLE || attrs.class != WindowClass::INPUT_OUTPUT {
        return Ok(None);
    }
    let geometry = link.conn.get_geometry(id)?.reply()?;
    let screen = &link.conn.setup().roots[link.screen];
    // Fullscreen redirect windows without a type are compositor overlays and transparent.
    if attrs.override_redirect
        && geometry.width >= screen.width_in_pixels
        && geometry.height >= screen.height_in_pixels
    {
        let kind = link.atom(b"_NET_WM_WINDOW_TYPE")?;
        if link.values(id, kind, AtomEnum::ATOM)?.is_empty() {
            return Ok(None);
        }
    }
    let position = link
        .conn
        .translate_coordinates(id, link.root, 0, 0)?
        .reply()?;
    Ok(Some([
        position.dst_x.into(),
        position.dst_y.into(),
        geometry.width.into(),
        geometry.height.into(),
    ]))
}
