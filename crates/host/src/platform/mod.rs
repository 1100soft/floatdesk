//! Access to the local desktop: the X server under [`x11`] and the kernel's uinput touchpad
//! under [`touchpad`]. The session and media code call into this module. Nothing here knows
//! about the network protocol or the headset.

pub mod touchpad;
pub mod x11;
