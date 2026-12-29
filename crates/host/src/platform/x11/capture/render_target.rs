//! Scaling and composition on the X server through the Render extension.

use crate::core::MonitorRect;
use crate::error::{Error, Result};
use crate::platform::x11::X11Link;
use x11rb::connection::Connection;
use x11rb::protocol::render::{self, ConnectionExt as _};
use x11rb::protocol::xproto::{ConnectionExt as _, SubwindowMode};

/// A pixmap of the output size, and the picture that is drawn into it.
///
/// It holds only ids. Whoever owns the connection calls [`RenderTarget::free`].
pub(super) struct RenderTarget {
    pub pixmap: u32,
    /// What is captured: the root window with its children, or the backing pixmap of a window.
    pub source: u32,
    /// Draws into `pixmap`.
    pub destination: u32,
    pub width: u16,
    pub height: u16,
}

impl RenderTarget {
    /// Create a target of `width` by `height` whose source shows `rect` of the root window, scaled
    /// to fill it.
    pub fn create(link: &X11Link, rect: MonitorRect, width: u16, height: u16) -> Result<Self> {
        let visual = link.conn.setup().roots[link.screen].root_visual;
        let format = visual_format(link, visual)?
            .ok_or_else(|| Error::Msg("Root visual has no Render format".into()))?;
        let target = Self {
            pixmap: link.conn.generate_id()?,
            source: link.conn.generate_id()?,
            destination: link.conn.generate_id()?,
            width,
            height,
        };
        if let Err(error) = target.fill(link, rect, format) {
            target.free(link);
            return Err(error);
        }
        Ok(target)
    }

    /// Create the pixmap and both pictures under the ids of this value.
    fn fill(&self, link: &X11Link, rect: MonitorRect, format: u32) -> Result<()> {
        link.conn
            .create_pixmap(
                link.root_depth,
                self.pixmap,
                link.root,
                self.width,
                self.height,
            )?
            .check()?;
        let with_children =
            render::CreatePictureAux::new().subwindowmode(SubwindowMode::INCLUDE_INFERIORS);
        link.conn
            .render_create_picture(self.source, link.root, format, &with_children)?
            .check()?;
        link.conn
            .render_create_picture(
                self.destination,
                self.pixmap,
                format,
                &render::CreatePictureAux::new(),
            )?
            .check()?;
        link.conn
            .render_set_picture_transform(
                self.source,
                source_transform(rect, self.width, self.height, 0),
            )?
            .check()?;
        link.conn
            .render_set_picture_filter(self.source, b"bilinear", &[])?
            .check()?;
        Ok(())
    }

    pub fn free(&self, link: &X11Link) {
        let _ = link.conn.render_free_picture(self.source);
        let _ = link.conn.render_free_picture(self.destination);
        let _ = link.conn.free_pixmap(self.pixmap);
    }
}

/// The Render format of a visual on any screen, or `None` if it has none.
pub(super) fn visual_format(link: &X11Link, visual: u32) -> Result<Option<u32>> {
    let formats = link.conn.render_query_pict_formats()?.reply()?;
    Ok(formats
        .screens
        .iter()
        .flat_map(|screen| &screen.depths)
        .flat_map(|depth| &depth.visuals)
        .find(|candidate| candidate.visual == visual)
        .map(|found| found.format))
}

/// Maps output pixels to source pixels, so that `rect` fills `width` by `height` output pixels.
/// The output starts `gutter` pixels further left and above, and shows there what surrounds `rect`.
pub(super) fn source_transform(
    rect: MonitorRect,
    width: u16,
    height: u16,
    gutter: u16,
) -> render::Transform {
    // Render uses 16.16 fixed point numbers.
    let fixed = |v: f64| (v * 65536.0).round() as i32;
    let (width, height) = (f64::from(width), f64::from(height));
    let (source_width, source_height) = (f64::from(rect.width), f64::from(rect.height));
    let gutter = f64::from(gutter);
    render::Transform {
        matrix11: fixed(source_width / width),
        matrix12: 0,
        matrix13: fixed(f64::from(rect.x) - gutter * source_width / width),
        matrix21: 0,
        matrix22: fixed(source_height / height),
        matrix23: fixed(f64::from(rect.y) - gutter * source_height / height),
        matrix31: 0,
        matrix32: 0,
        matrix33: 65536,
    }
}
