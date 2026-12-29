//! Capture of a single window, also while other windows cover it.

use super::render_target::visual_format;
use super::X11Capture;
use crate::core::MonitorRect;
use crate::error::{Error, Result};
use crate::platform::x11::windows::window_capture_target;
use crate::platform::x11::X11Link;
use x11rb::connection::Connection;
use x11rb::protocol::composite::{ConnectionExt as _, Redirect};
use x11rb::protocol::render::{self, ConnectionExt as _};
use x11rb::protocol::xproto::ConnectionExt as _;

/// The backing pixmap of a captured window. It has the size the window had when it was named.
pub(super) struct WindowPixmap {
    window: u32,
    pixmap: u32,
    /// The window was not redirected before, so this capture has to undo it.
    redirected: bool,
}

impl WindowPixmap {
    /// Name the pixmap the X server draws the window into. There is one only while the window is
    /// redirected, which a compositor does for all windows.
    fn open(link: &X11Link, window: u32) -> Result<Self> {
        let pixmap = link.conn.generate_id()?;
        let name = || link.conn.composite_name_window_pixmap(window, pixmap);
        let redirected = name()?.check().is_err();
        if redirected {
            link.conn
                .composite_redirect_window(window, Redirect::AUTOMATIC)?
                .check()?;
            name()?.check()?;
        }
        Ok(Self {
            window,
            pixmap,
            redirected,
        })
    }

    pub fn free(&self, link: &X11Link) {
        let _ = link.conn.free_pixmap(self.pixmap);
        if self.redirected {
            let _ = link
                .conn
                .composite_unredirect_window(self.window, Redirect::AUTOMATIC);
        }
    }
}

impl X11Capture {
    /// Capture the client's unobscured Composite backing pixmap without raising it.
    /// When its WM publishes matching frame extents, capture the frame hierarchy so
    /// decorations and the client remain in their original screen coordinates.
    ///
    /// Read it with [`X11Capture::atlas_layers`]. Its source coordinates start at the corner of
    /// the captured window, not of the screen.
    pub fn window(window: u32, width: u16, height: u16) -> Result<Self> {
        let link = X11Link::open()?;
        let window = window_capture_target(&link, window)?.capture_id;
        let geometry = link.conn.get_geometry(window)?.reply()?;
        let attrs = link.conn.get_window_attributes(window)?.reply()?;
        let rect = MonitorRect {
            index: 0,
            x: 0,
            y: 0,
            width: geometry.width.into(),
            height: geometry.height.into(),
        };
        let mut capture = Self::workspace(rect, width, height)?;
        let backing = WindowPixmap::open(&capture.link, window)?;
        let pixmap = backing.pixmap;
        capture.window_pixmap = Some(backing);
        let link = &capture.link;
        let format = visual_format(link, attrs.visual)?
            .ok_or_else(|| Error::Msg("Window visual cannot be captured".into()))?;
        let source = link.conn.generate_id()?;
        link.conn
            .render_create_picture(source, pixmap, format, &render::CreatePictureAux::new())?
            .check()?;
        link.conn
            .render_set_picture_filter(source, b"bilinear", &[])?
            .check()?;
        // Replace the picture of the root window that `workspace` made.
        if let Some(target) = capture.render.as_mut() {
            let _ = link.conn.render_free_picture(target.source);
            target.source = source;
        }
        Ok(capture)
    }
}
