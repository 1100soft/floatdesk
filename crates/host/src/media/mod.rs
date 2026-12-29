//! Encoding with GStreamer, and blanking the parts of the desktop that no screen shows.

mod encoder;
mod gst;

pub use encoder::{available_encoders, EncodedOutput, GstEncoder};

pub mod desktop_mask;
