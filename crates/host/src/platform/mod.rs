//! Access to the local desktop: the X server under [`x11`], the kernel's uinput touchpad under
//! [`touchpad`], and devices on a USB cable under [`adb`]. The session and media code call into this module. Nothing here knows
//! about the network protocol or the headset.

pub mod adb;
pub mod touchpad;
pub mod x11;
