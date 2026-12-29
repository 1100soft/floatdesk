//! A real protocol-B virtual touchpad, so libinput/Touchégg receive native gestures.
//!
//! Two-finger movements from the headset become touches on a uinput device, and the desktop turns
//! them into scrolling as it does for a laptop. This needs write access to `/dev/uinput`.
//! `libevdev` is loaded when the device is opened, so the host builds and starts without it.

use crate::error::{Error, Result};
use libloading::Library;
use std::ffi::c_void;
use std::time::{Duration, Instant};

// Names and numbers of linux/input-event-codes.h.
const EV_SYN: u32 = 0;
const EV_KEY: u32 = 1;
const EV_ABS: u32 = 3;
const SYN_REPORT: u32 = 0;
const INPUT_PROP_POINTER: u32 = 0;
const INPUT_PROP_BUTTONPAD: u32 = 2;
const BTN_LEFT: u32 = 0x110;
const BTN_TOOL_FINGER: u32 = 0x145;
const BTN_TOUCH: u32 = 0x14a;
const BTN_TOOL_DOUBLETAP: u32 = 0x14d;
const BTN_TOOL_TRIPLETAP: u32 = 0x14e;
const BTN_TOOL_QUADTAP: u32 = 0x14f;
const ABS_X: u32 = 0;
const ABS_Y: u32 = 1;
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
/// libevdev opens and closes /dev/uinput itself.
const LIBEVDEV_UINPUT_OPEN_MANAGED: i32 = -2;

/// Size of the pad in device units, at [`UNITS_PER_MM`].
const WIDTH: i32 = 10000;
const HEIGHT: i32 = 6000;
const UNITS_PER_MM: i32 = 100;
/// Touches are released when no input has arrived for this long, as after losing the headset.
const LEASE: Duration = Duration::from_millis(300);

type WriteEvent = unsafe extern "C" fn(*mut c_void, u32, u32, i32) -> i32;
type Destroy = unsafe extern "C" fn(*mut c_void);

/// The uinput device. Dropping it lifts the fingers and removes the device.
pub struct VirtualTouchpad {
    /// Keeps the functions below loaded.
    _library: Library,
    device: *mut c_void,
    write_event: WriteEvent,
    destroy: Destroy,
    /// Fingers that touch now: 0 or 2.
    fingers: u8,
    last_input: Instant,
}

impl VirtualTouchpad {
    /// Create the device. Fails without libevdev or without access to `/dev/uinput`.
    pub fn open() -> Result<Self> {
        // SAFETY: the types are those of libevdev 1.x. The library stays loaded as long as its
        // functions are used, and the descriptor is freed on every path after its creation.
        unsafe {
            let library = Library::new("libevdev.so.2").map_err(|e| Error::Msg(e.to_string()))?;
            let new = *library
                .get::<unsafe extern "C" fn() -> *mut c_void>(b"libevdev_new\0")
                .map_err(|e| Error::Msg(e.to_string()))?;
            let free = *library
                .get::<Destroy>(b"libevdev_free\0")
                .map_err(|e| Error::Msg(e.to_string()))?;
            let name = *library
                .get::<unsafe extern "C" fn(*mut c_void, *const i8)>(b"libevdev_set_name\0")
                .map_err(|e| Error::Msg(e.to_string()))?;
            let property = *library
                .get::<unsafe extern "C" fn(*mut c_void, u32) -> i32>(b"libevdev_enable_property\0")
                .map_err(|e| Error::Msg(e.to_string()))?;
            let enable = *library
                .get::<unsafe extern "C" fn(*mut c_void, u32, u32, *const c_void) -> i32>(
                    b"libevdev_enable_event_code\0",
                )
                .map_err(|e| Error::Msg(e.to_string()))?;
            let create = *library
                .get::<unsafe extern "C" fn(*mut c_void, i32, *mut *mut c_void) -> i32>(
                    b"libevdev_uinput_create_from_device\0",
                )
                .map_err(|e| Error::Msg(e.to_string()))?;
            let write_event = *library
                .get::<WriteEvent>(b"libevdev_uinput_write_event\0")
                .map_err(|e| Error::Msg(e.to_string()))?;
            let destroy = *library
                .get::<Destroy>(b"libevdev_uinput_destroy\0")
                .map_err(|e| Error::Msg(e.to_string()))?;
            let descriptor = new();
            if descriptor.is_null() {
                return Err(Error::Msg("could not allocate virtual touchpad".into()));
            }
            let result: Result<*mut c_void> = (|| {
                name(descriptor, c"Floatdesk Air Touchpad".as_ptr());
                check(property(descriptor, INPUT_PROP_POINTER))?;
                check(property(descriptor, INPUT_PROP_BUTTONPAD))?;
                for code in [BTN_LEFT, BTN_TOUCH]
                    .into_iter()
                    .chain(FINGER_COUNT_BUTTONS)
                {
                    check(enable(descriptor, EV_KEY, code, std::ptr::null()))?;
                }
                for (code, max, resolution) in [
                    (ABS_X, WIDTH, UNITS_PER_MM),
                    (ABS_Y, HEIGHT, UNITS_PER_MM),
                    (ABS_PRESSURE, 255, 0),
                    (ABS_MT_SLOT, 3, 0),
                    (ABS_MT_TOUCH_MAJOR, 100, 0),
                    (ABS_MT_POSITION_X, WIDTH, UNITS_PER_MM),
                    (ABS_MT_POSITION_Y, HEIGHT, UNITS_PER_MM),
                    (ABS_MT_TRACKING_ID, 65535, 0),
                    (ABS_MT_PRESSURE, 255, 0),
                ] {
                    let info = libc::input_absinfo {
                        value: 0,
                        minimum: 0,
                        maximum: max,
                        fuzz: 0,
                        flat: 0,
                        resolution,
                    };
                    check(enable(
                        descriptor,
                        EV_ABS,
                        code,
                        &info as *const _ as *const c_void,
                    ))?;
                }
                let mut device = std::ptr::null_mut();
                check(create(
                    descriptor,
                    LIBEVDEV_UINPUT_OPEN_MANAGED,
                    &mut device,
                ))?;
                Ok(device)
            })();
            free(descriptor);
            let device = result?;
            Ok(Self {
                _library: library,
                device,
                write_event,
                destroy,
                fingers: 0,
                last_input: Instant::now(),
            })
        }
    }

    /// Queue one event. The desktop sees it with the next SYN_REPORT.
    fn emit(&self, kind: u32, code: u32, value: i32) -> Result<()> {
        // SAFETY: `device` was created by this library and is destroyed only on drop.
        check(unsafe { (self.write_event)(self.device, kind, code, value) })
    }

    /// Path of the device in sysfs, for the log and the test.
    pub fn syspath(&self) -> Option<String> {
        // SAFETY: as in `emit`. The returned string belongs to the device and is copied at once.
        unsafe {
            let get = self
                ._library
                .get::<unsafe extern "C" fn(*mut c_void) -> *const i8>(
                    b"libevdev_uinput_get_syspath\0",
                )
                .ok()?;
            let path = get(self.device);
            if path.is_null() {
                None
            } else {
                Some(
                    std::ffi::CStr::from_ptr(path)
                        .to_string_lossy()
                        .into_owned(),
                )
            }
        }
    }

    /// Report `count` fingers side by side around a point. `x` and `y` are shares of the pad, kept
    /// away from its edges, where a driver may take them for a palm. `begin` marks new touches.
    fn contacts(&self, count: u8, x: f32, y: f32, begin: bool) -> Result<()> {
        /// Half the distance between neighbouring fingers.
        const HALF_GAP: i32 = 400;
        let center_x = (x.clamp(0.15, 0.85) * WIDTH as f32).round() as i32;
        let center_y = (y.clamp(0.1, 0.9) * HEIGHT as f32).round() as i32;
        for slot in 0..i32::from(count) {
            self.emit(EV_ABS, ABS_MT_SLOT, slot)?;
            if begin {
                self.emit(EV_ABS, ABS_MT_TRACKING_ID, slot + 1)?;
            }
            let offset = (slot * 2 - i32::from(count) + 1) * HALF_GAP;
            self.emit(EV_ABS, ABS_MT_POSITION_X, center_x + offset)?;
            self.emit(EV_ABS, ABS_MT_POSITION_Y, center_y)?;
            self.emit(EV_ABS, ABS_MT_TOUCH_MAJOR, 30)?;
            self.emit(EV_ABS, ABS_MT_PRESSURE, 80)?;
        }
        self.emit(EV_ABS, ABS_X, center_x)?;
        self.emit(EV_ABS, ABS_Y, center_y)?;
        self.emit(EV_ABS, ABS_PRESSURE, 80)?;
        self.emit(EV_KEY, BTN_TOUCH, 1)?;
        for (fingers, button) in (1..).zip(FINGER_COUNT_BUTTONS) {
            self.emit(EV_KEY, button, i32::from(count == fingers))?;
        }
        self.emit(EV_SYN, SYN_REPORT, 0)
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
            self.emit(EV_ABS, ABS_MT_SLOT, slot)?;
            self.emit(EV_ABS, ABS_MT_TRACKING_ID, -1)?;
        }
        for button in [
            BTN_TOOL_FINGER,
            BTN_TOUCH,
            BTN_TOOL_DOUBLETAP,
            BTN_TOOL_TRIPLETAP,
            BTN_TOOL_QUADTAP,
        ] {
            self.emit(EV_KEY, button, 0)?;
        }
        self.emit(EV_ABS, ABS_PRESSURE, 0)?;
        self.emit(EV_SYN, SYN_REPORT, 0)?;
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
        // SAFETY: the device is destroyed once and not used afterwards.
        unsafe { (self.destroy)(self.device) };
    }
}
/// Turn a libevdev result, 0 or a negative errno, into an error.
fn check(code: i32) -> Result<()> {
    if code < 0 {
        Err(Error::Msg(format!(
            "virtual touchpad: {}",
            std::io::Error::from_raw_os_error(-code)
        )))
    } else {
        Ok(())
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
