//! Host boundaries. Platform modules and the media backend implement these
//! traits; the session loop only talks to them. Wayland, Windows, and macOS
//! are further `CaptureBackend` / `DisplayBackend` implementations, not forks
//! of the session.

mod time;

pub use time::{epoch_ns, monotonic_ns};

use crate::error::Result;
use std::path::{Path, PathBuf};
use std::time::Duration;

/// Root of the installed scripts, or of the source tree when run from a checkout.
pub fn data_dir() -> PathBuf {
    std::env::var_os("FLOATDESK_DATA_DIR").map_or_else(
        || Path::new(env!("CARGO_MANIFEST_DIR")).join("../.."),
        PathBuf::from,
    )
}

/// A rectangle of the X11 root window in pixels. `index` numbers the stream that shows it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct MonitorRect {
    pub index: u8,
    pub x: i32,
    pub y: i32,
    pub width: u32,
    pub height: u32,
}

impl MonitorRect {
    pub fn name(&self) -> String {
        format!("Floatdesk-{}", self.index + 1)
    }
}

/// One picture as BGRA rows of `stride` bytes.
#[derive(Debug, Clone)]
pub struct CapturedFrame {
    pub width: u32,
    pub height: u32,
    pub stride: u32,
    pub bgra: Vec<u8>,
    pub monotonic_ns: u64,
    /// Counts the changes that the X server reported. Equal generations show the same content.
    pub damage_generation: u64,
}

/// One encoded picture in Annex-B format.
#[derive(Debug, Clone)]
pub struct EncodedAccessUnit {
    pub bytes: Vec<u8>,
}

/// The pointer: the root position of its hotspot, and its image if that has changed.
#[derive(Debug, Clone)]
pub struct CursorSample {
    pub root_x: i32,
    pub root_y: i32,
    pub hotspot_x: i16,
    pub hotspot_y: i16,
    pub width: u16,
    pub height: u16,
    /// Host-endian 0xAARRGGBB pixels. Empty when the pointer shape is unchanged
    /// and the caller only needs a position.
    pub argb: Vec<u32>,
}

/// Format of an encoded stream. The bit rate is in bits per second.
#[derive(Debug, Clone, Copy)]
pub struct EncoderConfig {
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub bitrate_bps: u32,
}

/// Creates and removes displays.
pub trait DisplayBackend {
    /// The primary screen.
    fn primary(&self) -> Result<MonitorRect>;
    /// Add `count` displays of this size in pixels, and return where they are.
    fn create_virtual(&mut self, count: u8, width: u16, height: u16) -> Result<Vec<MonitorRect>>;
    /// Remove the created displays and put the old arrangement back.
    fn restore(&mut self) -> Result<()>;
}

/// Reads the picture of one rectangle or window.
pub trait CaptureBackend {
    /// Return a frame if the picture has changed since the last one and `min_interval` has passed.
    /// `force` returns one without a change.
    fn poll(&mut self, min_interval: Duration, force: bool) -> Result<Option<CapturedFrame>>;
}

/// Reads the pointer.
pub trait CursorBackend {
    /// The pointer now. Its image is only filled in after it has changed.
    fn poll(&mut self) -> Result<CursorSample>;
}

/// Encodes the pictures of one stream.
pub trait EncodeBackend {
    /// Hand over one frame. A frame that the encoder has not started may be dropped for it.
    fn submit(&mut self, frame: &CapturedFrame) -> Result<()>;
    /// Make the next submitted frame decodable without earlier ones.
    fn request_keyframe(&mut self);
    fn set_bitrate(&mut self, bps: u32) -> Result<()>;
}
