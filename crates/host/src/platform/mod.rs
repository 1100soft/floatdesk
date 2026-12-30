//! Access to the local desktop: the X server under [`x11`], virtual input devices under
//! [`touchpad`] and [`virtual_mouse`], and devices on a USB cable under [`adb`]. The session and
//! media code call into this module. Nothing here knows about the network protocol or the headset.

pub mod adb;
pub mod touchpad;
mod uinput;
mod virtual_mouse;
pub mod x11;
