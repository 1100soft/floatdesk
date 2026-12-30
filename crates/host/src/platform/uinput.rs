//! Virtual input devices of the kernel. [`touchpad`](super::touchpad) and
//! [`virtual_mouse`](super::virtual_mouse) decide what their devices look like and report.
//!
//! This needs write access to `/dev/uinput`. `libevdev` is loaded when a device is created, so the
//! host builds and starts without it.

use crate::error::{Error, Result};
use libloading::Library;
use std::ffi::{c_void, CStr};
use std::path::PathBuf;

// Names and numbers of linux/input-event-codes.h.
pub(super) const EV_KEY: u32 = 1;
pub(super) const EV_ABS: u32 = 3;
pub(super) const BTN_LEFT: u32 = 0x110;
pub(super) const ABS_X: u32 = 0;
pub(super) const ABS_Y: u32 = 1;
const EV_SYN: u32 = 0;
const SYN_REPORT: u32 = 0;
/// libevdev opens and closes /dev/uinput itself.
const LIBEVDEV_UINPUT_OPEN_MANAGED: i32 = -2;

type WriteEvent = unsafe extern "C" fn(*mut c_void, u32, u32, i32) -> i32;
type Destroy = unsafe extern "C" fn(*mut c_void);

/// An absolute axis from 0 to `max`, with `resolution` in units per millimetre or 0.
pub(super) struct Axis {
    pub code: u32,
    pub max: i32,
    pub resolution: i32,
}

/// One device. Dropping it removes it from the system, which also releases its buttons.
pub(super) struct UinputDevice {
    /// Keeps the functions below loaded.
    library: Library,
    device: *mut c_void,
    write_event: WriteEvent,
    destroy: Destroy,
}

// SAFETY: libevdev ties a uinput device to no thread. The type is not `Sync`, so only one thread
// uses the device at a time.
unsafe impl Send for UinputDevice {}

impl UinputDevice {
    /// Create a device with these input properties, keys and axes. Fails without libevdev or
    /// without access to `/dev/uinput`.
    pub fn create(name: &CStr, properties: &[u32], keys: &[u32], axes: &[Axis]) -> Result<Self> {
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
            let set_name = *library
                .get::<unsafe extern "C" fn(*mut c_void, *const i8)>(b"libevdev_set_name\0")
                .map_err(|e| Error::Msg(e.to_string()))?;
            let enable_property = *library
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
                return Err(Error::Msg("could not allocate a virtual device".into()));
            }
            let result: Result<*mut c_void> = (|| {
                set_name(descriptor, name.as_ptr());
                for property in properties {
                    check(enable_property(descriptor, *property))?;
                }
                for key in keys {
                    check(enable(descriptor, EV_KEY, *key, std::ptr::null()))?;
                }
                for axis in axes {
                    let info = libc::input_absinfo {
                        value: 0,
                        minimum: 0,
                        maximum: axis.max,
                        fuzz: 0,
                        flat: 0,
                        resolution: axis.resolution,
                    };
                    check(enable(
                        descriptor,
                        EV_ABS,
                        axis.code,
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
                library,
                device,
                write_event,
                destroy,
            })
        }
    }

    /// Queue one event. The desktop sees it with the next [`UinputDevice::report`].
    pub fn emit(&self, kind: u32, code: u32, value: i32) -> Result<()> {
        // SAFETY: `device` was created by this library and is destroyed only on drop.
        check(unsafe { (self.write_event)(self.device, kind, code, value) })
    }

    /// Finish a group of events that happened at the same time.
    pub fn report(&self) -> Result<()> {
        self.emit(EV_SYN, SYN_REPORT, 0)
    }

    /// Path of the device in sysfs.
    pub fn syspath(&self) -> Option<String> {
        // SAFETY: as in `emit`. The returned string belongs to the device and is copied at once.
        unsafe {
            let get = self
                .library
                .get::<unsafe extern "C" fn(*mut c_void) -> *const i8>(
                    b"libevdev_uinput_get_syspath\0",
                )
                .ok()?;
            let path = get(self.device);
            (!path.is_null()).then(|| CStr::from_ptr(path).to_string_lossy().into_owned())
        }
    }

    /// Path of the event node, such as `/dev/input/event7`, by which an X server names the device.
    pub fn event_node(&self) -> Option<PathBuf> {
        let name = std::fs::read_dir(self.syspath()?)
            .ok()?
            .flatten()
            .map(|entry| entry.file_name())
            .find(|name| name.to_string_lossy().starts_with("event"))?;
        Some(PathBuf::from("/dev/input").join(name))
    }
}

impl Drop for UinputDevice {
    fn drop(&mut self) {
        // SAFETY: the device is destroyed once and not used afterwards.
        unsafe { (self.destroy)(self.device) };
    }
}

/// Turn a libevdev result, 0 or a negative errno, into an error.
fn check(code: i32) -> Result<()> {
    if code < 0 {
        Err(Error::Msg(format!(
            "virtual input device: {}",
            std::io::Error::from_raw_os_error(-code)
        )))
    } else {
        Ok(())
    }
}
