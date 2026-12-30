//! Encoding pictures and sound with GStreamer, and blanking the parts of the desktop that no screen shows.

mod audio;
mod encoder;
mod gst;

pub use audio::DesktopAudio;
pub use encoder::{available_encoders, EncodedOutput, GstEncoder};

pub mod desktop_mask;
