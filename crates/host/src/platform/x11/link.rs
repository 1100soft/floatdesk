//! One connection to the X server, with the requests that every other X11 file shares.
//!
//! A void X request is sent without waiting, and x11rb delivers its error to the event queue
//! unless the caller checks the returned cookie. A later round trip therefore succeeds even if
//! the server rejected the request. Use `.check()` wherever a failure matters.

use crate::error::{Error, Result};
use x11rb::connection::Connection;
use x11rb::errors::{ConnectError, ConnectionError, ReplyError, ReplyOrIdError};
use x11rb::protocol::xproto::{
    ConnectionExt as _, Screen, BUTTON_PRESS_EVENT, BUTTON_RELEASE_EVENT,
};
use x11rb::protocol::xtest::ConnectionExt as _;
use x11rb::rust_connection::RustConnection;

/// Implements `From` for the x11rb error types, so `?` reports them as [`Error::X11`].
macro_rules! report_as_x11_error {
    ($($source:ty),+) => {
        $(impl From<$source> for Error {
            fn from(error: $source) -> Self {
                Self::x11(error)
            }
        })+
    };
}
report_as_x11_error!(ConnectError, ConnectionError, ReplyError, ReplyOrIdError);

/// An open connection to the display named by `DISPLAY`.
///
/// The X server frees the windows, pixmaps, pictures and damage objects of a connection when
/// it closes, so dropping a link also releases whatever was created through it.
pub struct X11Link {
    pub conn: RustConnection,
    /// Index of the default screen in the connection setup.
    pub screen: usize,
    /// Root window of the default screen. Root coordinates are pixels from its top left corner.
    pub root: u32,
    pub root_depth: u8,
}

impl X11Link {
    /// Connect to the display named by `DISPLAY`.
    pub fn open() -> Result<Self> {
        let (conn, screen) = x11rb::connect(None)?;
        let Screen {
            root, root_depth, ..
        } = conn.setup().roots[screen];
        Ok(Self {
            conn,
            screen,
            root,
            root_depth,
        })
    }

    /// Move the real pointer to a position in root coordinates.
    pub fn move_pointer(&self, x: i32, y: i32) -> Result<()> {
        let x = i16::try_from(x).map_err(|_| Error::Msg("pointer x outside X11 range".into()))?;
        let y = i16::try_from(y).map_err(|_| Error::Msg("pointer y outside X11 range".into()))?;
        self.conn
            .warp_pointer(x11rb::NONE, self.root, 0, 0, 0, 0, x, y)?
            .check()?;
        Ok(self.conn.flush()?)
    }

    /// Press or release a pointer button through XTEST at the current pointer position.
    /// `button` is the X11 number: 1 left, 2 middle, 3 right.
    pub fn mouse_button(&self, button: u8, down: bool) -> Result<()> {
        let event = if down {
            BUTTON_PRESS_EVENT
        } else {
            BUTTON_RELEASE_EVENT
        };
        self.conn
            .xtest_fake_input(event, button, 0, self.root, 0, 0, 0)?
            .check()?;
        Ok(self.conn.flush()?)
    }

    /// Wait until the server has processed every request sent so far. Errors of earlier void
    /// requests are not reported here.
    pub fn roundtrip(&self) -> Result<()> {
        self.conn.get_input_focus()?.reply()?;
        Ok(())
    }

    /// Current size of the root window in pixels, with the physical size the server reported
    /// when the connection opened.
    pub fn geometry(&self) -> Result<FrameBuffer> {
        let root = self.conn.get_geometry(self.root)?.reply()?;
        let screen = &self.conn.setup().roots[self.screen];
        Ok(FrameBuffer {
            width: root.width,
            height: root.height,
            width_mm: screen.width_in_millimeters,
            height_mm: screen.height_in_millimeters,
        })
    }

    /// How the server lays out image rows at the depth of the root window.
    pub fn pixel_format(&self) -> Result<PixelFormat> {
        let format = self
            .conn
            .setup()
            .pixmap_formats
            .iter()
            .find(|format| format.depth == self.root_depth)
            .ok_or_else(|| Error::X11(format!("no pixmap format for depth {}", self.root_depth)))?;
        Ok(PixelFormat {
            depth: self.root_depth,
            bits_per_pixel: format.bits_per_pixel,
            scanline_pad: format.scanline_pad,
        })
    }
}

/// Size of the root window in pixels and millimetres.
#[derive(Debug, Clone, Copy)]
pub struct FrameBuffer {
    pub width: u16,
    pub height: u16,
    pub width_mm: u16,
    pub height_mm: u16,
}

/// Row layout of an image the server writes.
#[derive(Debug, Clone, Copy)]
pub struct PixelFormat {
    pub depth: u8,
    pub bits_per_pixel: u8,
    /// Every row is padded to a multiple of this many bits.
    pub scanline_pad: u8,
}

impl PixelFormat {
    /// Bytes per row of an image `width` pixels wide. Fails unless pixels are 32 bits, the
    /// only layout the encoder input supports.
    pub fn stride(&self, width: u32) -> Result<u32> {
        if self.bits_per_pixel != 32 {
            return Err(Error::X11(format!(
                "root pixmap is {} bpp; this build captures 32 bpp BGRX",
                self.bits_per_pixel
            )));
        }
        let pad = u32::from(self.scanline_pad.max(8));
        let bits = width.saturating_mul(u32::from(self.bits_per_pixel));
        Ok(bits.div_ceil(pad) * pad / 8)
    }
}
