//! A real protocol-B virtual touchpad, so libinput/Touchégg receive native gestures.
//!
//! Two-finger movements from the headset become touches on a uinput device, and the desktop turns
//! them into scrolling as it does for a laptop.

use super::uinput::{Axis, UinputDevice, ABS_X, ABS_Y, BTN_LEFT, EV_ABS, EV_KEY};
use crate::error::{Error, Result};
use std::time::{Duration, Instant};

// Names and numbers of linux/input-event-codes.h.
const INPUT_PROP_POINTER: u32 = 0;
const INPUT_PROP_BUTTONPAD: u32 = 2;
const BTN_TOOL_FINGER: u32 = 0x145;
const BTN_TOUCH: u32 = 0x14a;
const BTN_TOOL_DOUBLETAP: u32 = 0x14d;
const BTN_TOOL_TRIPLETAP: u32 = 0x14e;
const BTN_TOOL_QUADTAP: u32 = 0x14f;
const ABS_PRESSURE: u32 = 0x18;
const ABS_MT_SLOT: u32 = 0x2f;
const ABS_MT_TOUCH_MAJOR: u32 = 0x30;
const ABS_MT_POSITION_X: u32 = 0x35;
const ABS_MT_POSITION_Y: u32 = 0x36;
const ABS_MT_TRACKING_ID: u32 = 0x39;
const ABS_MT_PRESSURE: u32 = 0x3a;
/// The button that tells how many fingers touch, for one to four of them.
const FINGER_COUNT_BUTTONS: [u32; 4] = [
    BTN_TOOL_FINGER,
    BTN_TOOL_DOUBLETAP,
    BTN_TOOL_TRIPLETAP,
    BTN_TOOL_QUADTAP,
];

/// Size of the pad in device units, at [`UNITS_PER_MM`].
const WIDTH: i32 = 10000;
const HEIGHT: i32 = 6000;
const UNITS_PER_MM: i32 = 100;
/// Touches are released when no input has arrived for this long, as after losing the headset.
const LEASE: Duration = Duration::from_millis(300);

/// The uinput device. Dropping it lifts the fingers and removes the device.
pub struct VirtualTouchpad {
    device: UinputDevice,
    /// Fingers that touch now: 0 or 2.
    fingers: u8,
    last_input: Instant,
}

impl VirtualTouchpad {
    /// Create the device. Fails without libevdev or without access to `/dev/uinput`.
    pub fn open() -> Result<Self> {
        let mut keys = vec![BTN_LEFT, BTN_TOUCH];
        keys.extend(FINGER_COUNT_BUTTONS);
        let axes = [
            (ABS_X, WIDTH, UNITS_PER_MM),
            (ABS_Y, HEIGHT, UNITS_PER_MM),
            (ABS_PRESSURE, 255, 0),
            (ABS_MT_SLOT, 3, 0),
            (ABS_MT_TOUCH_MAJOR, 100, 0),
            (ABS_MT_POSITION_X, WIDTH, UNITS_PER_MM),
            (ABS_MT_POSITION_Y, HEIGHT, UNITS_PER_MM),
            (ABS_MT_TRACKING_ID, 65535, 0),
            (ABS_MT_PRESSURE, 255, 0),
        ]
        .map(|(code, max, resolution)| Axis {
            code,
            max,
            resolution,
        });
        Ok(Self {
            device: UinputDevice::create(
                c"Floatdesk Air Touchpad",
                &[INPUT_PROP_POINTER, INPUT_PROP_BUTTONPAD],
                &keys,
                &axes,
            )?,
            fingers: 0,
            last_input: Instant::now(),
        })
    }

    /// Path of the device in sysfs, for the log and the test.
    pub fn syspath(&self) -> Option<String> {
        self.device.syspath()
    }

    /// Report `count` fingers side by side around a point. `x` and `y` are shares of the pad, kept
    /// away from its edges, where a driver may take them for a palm. `begin` marks new touches.
    fn contacts(&self, count: u8, x: f32, y: f32, begin: bool) -> Result<()> {
        /// Half the distance between neighbouring fingers.
        const HALF_GAP: i32 = 400;
        let center_x = (x.clamp(0.15, 0.85) * WIDTH as f32).round() as i32;
        let center_y = (y.clamp(0.1, 0.9) * HEIGHT as f32).round() as i32;
        for slot in 0..i32::from(count) {
            self.device.emit(EV_ABS, ABS_MT_SLOT, slot)?;
            if begin {
                self.device.emit(EV_ABS, ABS_MT_TRACKING_ID, slot + 1)?;
            }
            let offset = (slot * 2 - i32::from(count) + 1) * HALF_GAP;
            self.device
                .emit(EV_ABS, ABS_MT_POSITION_X, center_x + offset)?;
            self.device.emit(EV_ABS, ABS_MT_POSITION_Y, center_y)?;
            self.device.emit(EV_ABS, ABS_MT_TOUCH_MAJOR, 30)?;
            self.device.emit(EV_ABS, ABS_MT_PRESSURE, 80)?;
        }
        self.device.emit(EV_ABS, ABS_X, center_x)?;
        self.device.emit(EV_ABS, ABS_Y, center_y)?;
        self.device.emit(EV_ABS, ABS_PRESSURE, 80)?;
        self.device.emit(EV_KEY, BTN_TOUCH, 1)?;
        for (fingers, button) in (1..).zip(FINGER_COUNT_BUTTONS) {
            self.device
                .emit(EV_KEY, button, i32::from(count == fingers))?;
        }
        self.device.report()
    }

    /// Report the current touch: two fingers around `x` and `y`, or none. A touch always starts in
    /// the middle of the pad and then moves to its position.
    pub fn update(&mut self, fingers: u8, x: f32, y: f32) -> Result<()> {
        if !matches!(fingers, 0 | 2) || !x.is_finite() || !y.is_finite() {
            return Err(Error::Msg("invalid touchpad frame".into()));
        }
        if fingers != self.fingers {
            self.release()?;
            if fingers > 0 {
                self.contacts(fingers, 0.5, 0.5, true)?;
                self.fingers = fingers;
            }
        }
        if fingers > 0 {
            self.contacts(fingers, x, y, false)?;
        }
        self.last_input = Instant::now();
        Ok(())
    }

    /// Lift all fingers.
    pub fn release(&mut self) -> Result<()> {
        if self.fingers == 0 {
            return Ok(());
        }
        for slot in 0..i32::from(self.fingers) {
            self.device.emit(EV_ABS, ABS_MT_SLOT, slot)?;
            self.device.emit(EV_ABS, ABS_MT_TRACKING_ID, -1)?;
        }
        for button in [
            BTN_TOOL_FINGER,
            BTN_TOUCH,
            BTN_TOOL_DOUBLETAP,
            BTN_TOOL_TRIPLETAP,
            BTN_TOOL_QUADTAP,
        ] {
            self.device.emit(EV_KEY, button, 0)?;
        }
        self.device.emit(EV_ABS, ABS_PRESSURE, 0)?;
        self.device.report()?;
        self.fingers = 0;
        Ok(())
    }

    /// Lift the fingers if input has stopped arriving. The control loop calls this regularly.
    pub fn expire(&mut self) {
        if self.fingers > 0 && self.last_input.elapsed() >= LEASE {
            if let Err(error) = self.release() {
                tracing::warn!(%error,"virtual touchpad release failed");
            }
        }
    }
}
impl Drop for VirtualTouchpad {
    fn drop(&mut self) {
        let _ = self.release();
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    #[ignore = "requires writable /dev/uinput; creates a passive device without touch events"]
    fn creates_classified_touchpad_without_emitting_touches() {
        assert_eq!(std::env::var("FLOATDESK_UINPUT_TEST").as_deref(), Ok("1"));
        let device = VirtualTouchpad::open().unwrap();
        let path = device.syspath().unwrap();
        let _ = std::process::Command::new("udevadm")
            .args(["settle", "--timeout=2"])
            .status();
        let event = std::fs::read_dir(&path)
            .unwrap()
            .flatten()
            .find(|entry| entry.file_name().to_string_lossy().starts_with("event"))
            .unwrap();
        let info = std::process::Command::new("udevadm")
            .args([
                "info",
                "--query=property",
                "--path",
                event.path().to_str().unwrap(),
            ])
            .output()
            .unwrap();
        assert!(
            String::from_utf8_lossy(&info.stdout).contains("ID_INPUT_TOUCHPAD=1"),
            "{}",
            String::from_utf8_lossy(&info.stdout)
        );
        assert_eq!(device.fingers, 0);
    }
}
