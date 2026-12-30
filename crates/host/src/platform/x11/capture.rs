//! MIT-SHM capture of one rectangle, gated by XDamage.
//!
//! The server copies pixels into shared memory, and scales them first if the output has another
//! size. A capture has its own X connection and belongs to one thread.

mod atlas;
mod render_target;
mod shared_memory;
mod window;

#[cfg(test)]
mod damage_checks;
#[cfg(test)]
mod pacing_checks;
#[cfg(test)]
mod scaled_checks;

use self::render_target::RenderTarget;
use self::shared_memory::SharedMemory;
use self::window::WindowPixmap;
use super::X11Link;
use crate::core::{CaptureBackend, CapturedFrame, MonitorRect};
use crate::error::{Error, Result};
use std::time::{Duration, Instant};
use x11rb::connection::Connection;
use x11rb::protocol::damage::{self, ConnectionExt as _};
use x11rb::protocol::render::{self, ConnectionExt as _};
use x11rb::protocol::shm::ConnectionExt as _;
use x11rb::protocol::xproto::ImageFormat;

/// Ask for one notice whenever the root window changes after its damage was cleared. Fails if the
/// server has no DAMAGE extension.
fn create_damage(link: &X11Link) -> Result<u32> {
    link.conn.damage_query_version(1, 1)?.reply()?;
    let damage = link.conn.generate_id()?;
    link.conn
        .damage_create(damage, link.root, damage::ReportLevel::NON_EMPTY)?
        .check()?;
    Ok(damage)
}

/// Reads pixels of the screen or of one window.
pub struct X11Capture {
    link: X11Link,
    /// The captured rectangle in root pixels.
    rect: MonitorRect,
    /// Present if the server scales or composes the image before it is read.
    render: Option<RenderTarget>,
    /// Output size in pixels.
    width: u32,
    height: u32,
    /// The server's id for `memory`.
    seg: u32,
    memory: SharedMemory,
    /// Bytes per output row.
    stride: u32,
    /// Reports changes of the root window. Without it every due poll takes a frame.
    damage: Option<u32>,
    /// Something changed since the last frame.
    dirty: bool,
    /// Counts the changes seen, for the frames' `damage_generation`.
    generation: u64,
    /// When the last frame was started.
    last: Option<Instant>,
    /// Set if a single window is captured.
    window_pixmap: Option<WindowPixmap>,
}

// SAFETY: the raw mapping in `memory` is only reachable through this value, and one capture
// thread uses it at a time.
unsafe impl Send for X11Capture {}

impl X11Capture {
    /// Capture a rectangle of the desktop in its own size.
    pub fn open(rect: MonitorRect) -> Result<Self> {
        Self::open_scaled(rect, rect.width as u16, rect.height as u16)
    }

    /// Capture a rectangle scaled to `width` by `height`, or in its own size if the server cannot
    /// scale. [`X11Capture::pixel_size`] tells which.
    pub fn open_scaled(rect: MonitorRect, width: u16, height: u16) -> Result<Self> {
        Self::open_scaled_policy(rect, width, height, true)
    }

    /// Capture a rectangle scaled to exactly `width` by `height`, or fail.
    pub fn open_detail(rect: MonitorRect, width: u16, height: u16) -> Result<Self> {
        Self::open_scaled_policy(rect, width, height, false)
    }

    /// Capture `rect`, scaled by the X server to `width` by `height`. If the server cannot scale,
    /// `fallback` captures at full size instead of failing.
    fn open_scaled_policy(
        rect: MonitorRect,
        width: u16,
        height: u16,
        fallback: bool,
    ) -> Result<Self> {
        let link = X11Link::open()?;
        let render = if u32::from(width) != rect.width || u32::from(height) != rect.height {
            match RenderTarget::create(&link, rect, width, height) {
                Ok(target) => Some(target),
                Err(error) => {
                    if !fallback {
                        return Err(error);
                    }
                    tracing::warn!(%error,"Server scaling unavailable; using full desktop capture");
                    None
                }
            }
        } else {
            None
        };
        let (width, height) = render.as_ref().map_or((rect.width, rect.height), |r| {
            (u32::from(r.width), u32::from(r.height))
        });
        let stride = link.pixel_format()?.stride(width)?;

        let shm_ver = link.conn.shm_query_version()?.reply()?;
        if shm_ver.major_version == 0 && shm_ver.minor_version == 0 {
            return Err(Error::X11("MIT-SHM is not available".into()));
        }
        let memory = SharedMemory::create(stride as usize * height as usize)?;
        let seg = link.conn.generate_id()?;
        link.conn.shm_attach(seg, memory.id(), false)?.check()?;

        let damage = create_damage(&link)
            .inspect_err(|error| {
                tracing::warn!(%error, "Change notices unavailable; capturing at the full frame rate");
            })
            .ok();

        Ok(Self {
            link,
            rect,
            render,
            width,
            height,
            seg,
            memory,
            stride,
            damage,
            dirty: true,
            generation: 1,
            last: None,
            window_pixmap: None,
        })
    }

    /// Take a frame of the captured rectangle now.
    fn grab(&self) -> Result<CapturedFrame> {
        let x = i16::try_from(self.rect.x)
            .map_err(|_| Error::X11("capture x does not fit in i16".into()))?;
        let y = i16::try_from(self.rect.y)
            .map_err(|_| Error::X11("capture y does not fit in i16".into()))?;
        let Some(target) = &self.render else {
            return self.read(self.link.root, x, y);
        };
        self.link
            .conn
            .render_composite(
                render::PictOp::SRC,
                target.source,
                0u32,
                target.destination,
                0,
                0,
                0,
                0,
                0,
                0,
                target.width,
                target.height,
            )?
            .check()?;
        self.read(target.pixmap, 0, 0)
    }

    /// Copy an output-sized rectangle of `drawable`, starting at `x`, `y`, into a new frame. This
    /// waits until the server has done everything requested before.
    fn read(&self, drawable: u32, x: i16, y: i16) -> Result<CapturedFrame> {
        let reply = self
            .link
            .conn
            .shm_get_image(
                drawable,
                x,
                y,
                self.width as u16,
                self.height as u16,
                u32::MAX,
                u8::from(ImageFormat::Z_PIXMAP),
                self.seg,
                0,
            )?
            .reply()?;
        let need = self.stride as usize * self.height as usize;
        if reply.size != 0 && reply.size as usize > need {
            return Err(Error::X11(format!(
                "server wrote {} bytes into a {need} byte mapping",
                reply.size
            )));
        }
        let pixels = self
            .memory
            .bytes(need)
            .ok_or_else(|| Error::X11("shared-memory mapping is smaller than the frame".into()))?;
        Ok(CapturedFrame {
            width: self.width,
            height: self.height,
            stride: self.stride,
            bgra: pixels.to_vec(),
            monotonic_ns: crate::core::monotonic_ns(),
            damage_generation: self.generation,
        })
    }

    /// Read the queued events and remember whether one concerns this capture.
    fn drain_damage(&mut self) -> Result<()> {
        while let Some(event) = self.link.conn.poll_for_event()? {
            if self.event_hits_rect(&event) {
                self.note_change();
            }
        }
        Ok(())
    }

    /// Whether a damage notice overlaps the captured rectangle.
    ///
    /// With `NON_EMPTY` reporting the X server names the whole root window, whatever changed. Every
    /// notice therefore hits, which also makes sure that the damage is cleared. If a server named
    /// smaller areas, a miss would have to clear the damage too, or no further notice would come.
    fn event_hits_rect(&self, event: &x11rb::protocol::Event) -> bool {
        let x11rb::protocol::Event::DamageNotify(notify) = event else {
            return false;
        };
        let area_x = i32::from(notify.area.x);
        let area_y = i32::from(notify.area.y);
        let area_r = area_x + i32::from(notify.area.width);
        let area_b = area_y + i32::from(notify.area.height);
        let mine_r = self.rect.x + self.rect.width as i32;
        let mine_b = self.rect.y + self.rect.height as i32;
        self.rect.x < area_r && mine_r > area_x && self.rect.y < area_b && mine_b > area_y
    }

    /// Output size in pixels.
    pub fn pixel_size(&self) -> (u32, u32) {
        (self.width, self.height)
    }

    /// Socket the X server replies on. Closing it unblocks a grab that would
    /// otherwise wait forever.
    pub fn connection_fd(&self) -> i32 {
        use std::os::unix::io::AsRawFd;
        self.link.conn.stream().as_raw_fd()
    }

    /// The cursor is composited after the grab, so a pointer move has to
    /// request a frame even when the framebuffer itself is unchanged.
    pub fn note_cursor(&mut self) {
        self.note_change();
    }

    fn note_change(&mut self) {
        self.dirty = true;
        self.generation = self.generation.wrapping_add(1);
    }

    /// Clear the damage, so that the next change sends a new notice.
    fn subtract_damage(&self) {
        let Some(damage) = self.damage else { return };
        if self.link.conn.damage_subtract(damage, 0u32, 0u32).is_ok() {
            let _ = self.link.conn.flush();
        }
    }
}

impl CaptureBackend for X11Capture {
    fn poll(&mut self, min_interval: Duration, force: bool) -> Result<Option<CapturedFrame>> {
        if self.damage.is_some() {
            self.drain_damage()?;
        } else {
            self.dirty = true;
        }
        let due = self.last.is_none_or(|last| last.elapsed() >= min_interval);
        if !force && (!self.dirty || !due) {
            return Ok(None);
        }
        // Clear the damage region before reading pixels. A change that lands
        // during the grab then produces a new notification, instead of being
        // erased with the region we already decided to read.
        let started = Instant::now();
        self.subtract_damage();
        let frame = self.grab()?;
        self.dirty = false;
        if self.damage.is_some() {
            self.drain_damage()?;
        }
        // Pace capture starts, not capture completion plus another full interval.
        self.last = Some(started);
        Ok(Some(frame))
    }
}

impl Drop for X11Capture {
    fn drop(&mut self) {
        if let Some(target) = &self.render {
            target.free(&self.link);
        }
        if let Some(backing) = &self.window_pixmap {
            backing.free(&self.link);
        }
        if let Some(damage) = self.damage {
            let _ = self.link.conn.damage_destroy(damage);
        }
        // The server unmaps its side before `memory` is dropped after this function.
        let _ = self.link.conn.shm_detach(self.seg);
        let _ = self.link.conn.flush();
    }
}
