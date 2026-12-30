//! A virtual mouse that points at absolute positions, like the tablet of a virtual machine.
//!
//! It only writes to the kernel. `x11/pointer.rs` decides when it is used and waits for its effect.

use super::uinput::{Axis, UinputDevice, ABS_X, ABS_Y, BTN_LEFT, EV_ABS, EV_KEY};
use crate::error::{Error, Result};
use std::path::PathBuf;

const BTN_RIGHT: u32 = 0x111;
const BTN_MIDDLE: u32 = 0x112;
/// Both axes go from 0 to this value over the whole desktop. X.Org's libinput driver uses the same
/// range, so a pixel of any desktop up to 32767 pixels wide is at least two units.
const AXIS_MAX: i32 = 65535;

/// The device. Dropping it removes it.
pub struct VirtualMouse {
    device: UinputDevice,
    /// Units reported last. The kernel drops a value that repeats.
    last: (i32, i32),
}

impl VirtualMouse {
    /// Create the device. The desktop needs a moment before it follows it.
    pub fn open() -> Result<Self> {
        let axis = |code| Axis {
            code,
            max: AXIS_MAX,
            resolution: 0,
        };
        Ok(Self {
            // With a middle button of its own, libinput does not wait for a chord of the others.
            device: UinputDevice::create(
                c"Floatdesk Air Mouse",
                &[],
                &[BTN_LEFT, BTN_RIGHT, BTN_MIDDLE],
                &[axis(ABS_X), axis(ABS_Y)],
            )?,
            last: (0, 0),
        })
    }

    pub fn event_node(&self) -> Option<PathBuf> {
        self.device.event_node()
    }

    /// Point at a pixel of a desktop of `size` pixels, also if this device pointed there last and
    /// another one has moved the pointer since.
    pub fn move_to(&mut self, (x, y): (i32, i32), size: (u32, u32)) -> Result<()> {
        let mut units = (axis_units(x, size.0), axis_units(y, size.1));
        if units == self.last {
            units.0 ^= 1;
        }
        self.device.emit(EV_ABS, ABS_X, units.0)?;
        self.device.emit(EV_ABS, ABS_Y, units.1)?;
        self.device.report()?;
        self.last = units;
        Ok(())
    }

    /// Press or release a button by its X11 number: 1 left, 2 middle, 3 right.
    pub fn button(&self, button: u8, down: bool) -> Result<()> {
        let code = match button {
            1 => BTN_LEFT,
            2 => BTN_MIDDLE,
            3 => BTN_RIGHT,
            _ => return Err(Error::Msg(format!("the mouse has no button {button}"))),
        };
        self.device.emit(EV_KEY, code, i32::from(down))?;
        self.device.report()
    }
}

/// The units for the centre of a pixel, so that rounding and one unit more or less stay inside it.
fn axis_units(pixel: i32, size: u32) -> i32 {
    let size = i64::from(size.max(1));
    let pixel = i64::from(pixel).clamp(0, size - 1);
    ((pixel * 2 + 1) * (i64::from(AXIS_MAX) + 1) / (size * 2)) as i32
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn units_return_to_their_pixel() {
        for size in [1, 800, 2560, 5120, 7680, 16384] {
            for pixel in 0..size {
                let units = axis_units(pixel, size as u32);
                // The way back through libinput and the X server, which both round down.
                for units in [units, units ^ 1] {
                    let driver = i64::from(units) * 65535 / 65536;
                    assert_eq!(driver * i64::from(size) / 65536, i64::from(pixel), "{size}");
                }
            }
        }
        assert_eq!(axis_units(-5, 800), axis_units(0, 800));
        assert_eq!(axis_units(900, 800), axis_units(799, 800));
    }
}
