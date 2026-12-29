//! Several source rectangles drawn into one image, so that the server is read only once.

use super::render_target::{source_transform, RenderTarget};
use super::X11Capture;
use crate::core::{CapturedFrame, MonitorRect};
use crate::error::{Error, Result};
use x11rb::protocol::damage::ConnectionExt as _;
use x11rb::protocol::render::{self, ConnectionExt as _};
use x11rb::protocol::xproto::Rectangle;

impl X11Capture {
    /// One bounded SHM allocation and target pixmap for all packed-atlas regions.
    /// The image is made on request, so it does not watch for damage.
    pub fn workspace(rect: MonitorRect, width: u16, height: u16) -> Result<Self> {
        let mut result = Self::open_detail(rect, width, height)?;
        if result.render.is_none() {
            result.render = Some(RenderTarget::create(&result.link, rect, width, height)?);
        }
        if let Some(damage) = result.damage.take() {
            result.link.conn.damage_destroy(damage)?.check()?;
        }
        result.drain_damage()?;
        Ok(result)
    }

    /// Draw several rectangles of this capture's own source. Each tile is the source rectangle,
    /// then x, y, width and height in the image. See [`X11Capture::atlas_layers`].
    pub fn atlas_padded(
        &self,
        tiles: &[(MonitorRect, u16, u16, u16, u16)],
        gutter: u16,
    ) -> Result<CapturedFrame> {
        let layers: Vec<_> = tiles
            .iter()
            .map(|&(r, x, y, w, h)| (self, r, x, y, w, h))
            .collect();
        self.atlas_layers(&layers, gutter)
    }

    /// Composite named backing pixmaps together on the X server, then read once.
    ///
    /// Each tile is a capture, a rectangle of its source, and x, y, width and height in the image.
    /// Later tiles are drawn over earlier ones. `gutter` pixels around a tile repeat its
    /// surroundings, so that filtering at its edge does not pick up a neighbour.
    ///
    /// All drawing is queued before the one SHM reply; that reply is the error/barrier point.
    pub fn atlas_layers(
        &self,
        tiles: &[(&X11Capture, MonitorRect, u16, u16, u16, u16)],
        gutter: u16,
    ) -> Result<CapturedFrame> {
        let target = self
            .render
            .as_ref()
            .ok_or_else(|| Error::Msg("Missing atlas workspace".into()))?;
        let black = render::Color {
            red: 0,
            green: 0,
            blue: 0,
            alpha: u16::MAX,
        };
        let everything = Rectangle {
            x: 0,
            y: 0,
            width: self.width as u16,
            height: self.height as u16,
        };
        let conn = &self.link.conn;
        let mut queued = vec![conn.render_fill_rectangles(
            render::PictOp::SRC,
            target.destination,
            black,
            &[everything],
        )?];
        for (index, &(source, rect, x, y, width, height)) in tiles.iter().enumerate() {
            let picture = source
                .render
                .as_ref()
                .ok_or_else(|| Error::Msg("Missing layer source".into()))?
                .source;
            let end =
                |start: u16, length: u16| u32::from(start) + u32::from(length) + u32::from(gutter);
            if width == 0
                || height == 0
                || x < gutter
                || y < gutter
                || end(x, width) > self.width
                || end(y, height) > self.height
            {
                return Err(Error::Msg("Atlas tile exceeds allocation".into()));
            }
            let transform = source_transform(rect, width, height, gutter);
            queued.push(conn.render_set_picture_transform(picture, transform)?);
            let operation = if index == 0 {
                render::PictOp::SRC
            } else {
                render::PictOp::OVER
            };
            queued.push(conn.render_composite(
                operation,
                picture,
                0u32,
                target.destination,
                0,
                0,
                0,
                0,
                (x - gutter) as i16,
                (y - gutter) as i16,
                width + 2 * gutter,
                height + 2 * gutter,
            )?);
        }
        let frame = self.read(target.pixmap, 0, 0)?;
        for request in queued {
            request.check()?;
        }
        Ok(frame)
    }
}
