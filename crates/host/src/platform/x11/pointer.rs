//! The only way for the host to move the pointer or press its buttons.
//!
//! On a real X server this goes through a virtual mouse. XTest would be simpler, but the
//! modesetting driver before X.Org 26.1 keeps a cursor for the XTest device after a click and reads
//! it at later warps, when it may have been freed. That crashes the server and ends the desktop
//! session. `WarpPointer` moves through the same XTest device, so the virtual mouse replaces both.
//!
//! X servers without a graphics driver, such as Xvfb, have no such device and no such bug. There,
//! and without access to uinput, moves are warps and buttons use XTest if that is safe.

use super::X11Link;
use crate::error::{Error, Result};
use crate::platform::virtual_mouse::VirtualMouse;
use std::os::unix::ffi::OsStrExt;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::thread;
use std::time::{Duration, Instant};
use x11rb::connection::Connection as _;
use x11rb::protocol::randr::ConnectionExt as _;
use x11rb::protocol::xinput::{ConnectionExt as _, XIGetPropertyItems};
use x11rb::protocol::xproto::{AtomEnum, ConnectionExt as _};

/// How long the X server may take to start using a new device.
const DEVICE_WAIT: Duration = Duration::from_secs(3);
/// How long to wait for a move. A pointer that is held at an edge never arrives.
const MOVE_WAIT: Duration = Duration::from_millis(20);
/// How long to wait for a button. libinput holds a quick release back for 25 ms.
const BUTTON_WAIT: Duration = Duration::from_millis(60);
const POLL: Duration = Duration::from_micros(200);
const DEVICE_POLL: Duration = Duration::from_millis(20);
/// `XIAllDevices`
const ALL_DEVICES: u16 = 0;
/// First release of X.Org with the fix, as the server reports it: 26.1.0.
const FIXED_RELEASE: u32 = 12_601_000;

/// The pointer output. Clones share it, and each call holds it until its effect is visible, so
/// Hand Mouse and the mirrored physical mouse cannot overtake each other.
#[derive(Clone)]
pub struct X11Pointer {
    output: Arc<Mutex<Output>>,
    /// Number of the virtual mouse in the X server.
    device: Option<u16>,
}

struct Output {
    link: X11Link,
    mouse: Option<VirtualMouse>,
    /// Whether buttons may use XTest when there is no virtual mouse.
    xtest: bool,
    /// A button that was released, but whose release the X server had not yet shown.
    releasing: Option<u8>,
}

impl X11Pointer {
    /// Create the virtual mouse if this X server needs it, and wait until the server uses it.
    pub fn open() -> Result<Self> {
        let link = X11Link::open()?;
        let providers = provider_names(&link)?;
        let xtest = xtest_is_safe(link.conn.setup().release_number, &providers);
        let mouse = if providers.is_empty() {
            None
        } else {
            match virtual_mouse(&link) {
                Ok(found) => Some(found),
                Err(error) => {
                    tracing::warn!(%error, "virtual mouse unavailable");
                    None
                }
            }
        };
        let device = mouse.as_ref().map(|(_, id)| *id);
        match device {
            Some(id) => tracing::info!(id, "virtual mouse ready"),
            None if xtest => tracing::info!("mouse buttons use XTest"),
            None => tracing::error!(
                "Mouse buttons are off: they need write access to /dev/uinput, because XTest \
                 clicks can crash this X server"
            ),
        }
        Ok(Self {
            output: Arc::new(Mutex::new(Output {
                link,
                mouse: mouse.map(|(mouse, _)| mouse),
                xtest,
                releasing: None,
            })),
            device,
        })
    }

    fn output(&self) -> MutexGuard<'_, Output> {
        self.output.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// Whether raw motion with this source comes from here and not from a mouse on the desk.
    pub fn is_source(&self, device: u16) -> bool {
        self.device == Some(device)
    }

    pub fn has_buttons(&self) -> bool {
        self.device.is_some() || self.output().xtest
    }

    /// Move to root coordinates. Returns once the pointer is there, or cannot get there.
    pub fn move_to(&self, x: i32, y: i32) -> Result<()> {
        self.output().move_to(x, y)
    }

    /// Press or release a button by its X11 number at the current position.
    pub fn button(&self, button: u8, down: bool) -> Result<()> {
        self.output().button(button, down)
    }

    /// Move and click once, with nothing in between.
    pub fn click(&self, x: i32, y: i32, button: u8) -> Result<()> {
        let mut output = self.output();
        output.move_to(x, y)?;
        output.button(button, true)?;
        output.button(button, false)
    }
}

impl Output {
    fn move_to(&mut self, x: i32, y: i32) -> Result<()> {
        self.finish_release()?;
        let Some(mouse) = &mut self.mouse else {
            return self.link.warp_pointer(x, y);
        };
        let pointer = self.link.conn.query_pointer(self.link.root)?.reply()?;
        let start = (i32::from(pointer.root_x), i32::from(pointer.root_y));
        if start == (x, y) {
            return Ok(());
        }
        let root = self.link.geometry()?;
        mouse.move_to((x, y), (root.width.into(), root.height.into()))?;
        let link = &self.link;
        wait_until(MOVE_WAIT, POLL, || {
            let pointer = link.conn.query_pointer(link.root)?.reply()?;
            Ok((i32::from(pointer.root_x), i32::from(pointer.root_y)) != start)
        })?;
        Ok(())
    }

    fn button(&mut self, button: u8, down: bool) -> Result<()> {
        self.finish_release()?;
        let Some(mouse) = &self.mouse else {
            if self.xtest {
                return self.link.xtest_button(button, down);
            }
            return Err(Error::Msg("mouse buttons need /dev/uinput".into()));
        };
        mouse.button(button, down)?;
        if !down {
            // Only the next move or press has to wait for it.
            self.releasing = Some(button);
        } else if !self.wait_for_button(button, true)? {
            tracing::warn!(button, "the X server did not show a button press");
        }
        Ok(())
    }

    /// Wait for the last release, so that it happens where the button was released.
    fn finish_release(&mut self) -> Result<()> {
        if let Some(button) = self.releasing.take() {
            self.wait_for_button(button, false)?;
        }
        Ok(())
    }

    fn wait_for_button(&self, button: u8, down: bool) -> Result<bool> {
        // Button1Mask is bit 8, and the others follow.
        let mask = 1u16 << (7 + button);
        wait_until(BUTTON_WAIT, POLL, || {
            let pointer = self.link.conn.query_pointer(self.link.root)?.reply()?;
            Ok((u16::from(pointer.mask) & mask != 0) == down)
        })
    }
}

/// Whether the condition came true within `limit`. It is tested once every `poll`.
fn wait_until(
    limit: Duration,
    poll: Duration,
    mut condition: impl FnMut() -> Result<bool>,
) -> Result<bool> {
    let started = Instant::now();
    loop {
        if condition()? {
            return Ok(true);
        }
        if started.elapsed() >= limit {
            return Ok(false);
        }
        thread::sleep(poll);
    }
}

/// Create the virtual mouse and find the number that the X server gives it.
fn virtual_mouse(link: &X11Link) -> Result<(VirtualMouse, u16)> {
    link.conn.xinput_xi_query_version(2, 2)?.reply()?;
    let mouse = VirtualMouse::open()?;
    let node = mouse
        .event_node()
        .ok_or_else(|| Error::Msg("the virtual mouse has no event node".into()))?;
    let property = link.atom(b"Device Node")?;
    let mut id = None;
    wait_until(DEVICE_WAIT, DEVICE_POLL, || {
        let devices = link.conn.xinput_xi_query_device(ALL_DEVICES)?.reply()?;
        for device in devices.infos.iter().filter(|device| device.enabled) {
            // A device can go away between the two requests.
            let Ok(reply) = link
                .conn
                .xinput_xi_get_property(
                    device.deviceid,
                    false,
                    property,
                    AtomEnum::ANY.into(),
                    0,
                    64,
                )?
                .reply()
            else {
                continue;
            };
            if let XIGetPropertyItems::Data8(path) = reply.items {
                if path.strip_suffix(b"\0").unwrap_or(&path) == node.as_os_str().as_bytes() {
                    id = Some(device.deviceid);
                }
            }
        }
        Ok(id.is_some())
    })?;
    id.map(|id| (mouse, id))
        .ok_or_else(|| Error::Msg("the X server does not use the virtual mouse".into()))
}

/// How the mouse buttons will work on this X server, without creating a device. False if they are off.
pub(super) fn button_report(link: &X11Link) -> Result<(String, bool)> {
    let providers = provider_names(link)?;
    let uinput = std::fs::OpenOptions::new()
        .write(true)
        .open("/dev/uinput")
        .is_ok();
    let xtest = xtest_is_safe(link.conn.setup().release_number, &providers);
    Ok(if uinput && !providers.is_empty() {
        ("virtual mouse".into(), true)
    } else if xtest {
        ("XTest".into(), true)
    } else {
        let reason = "off, need write access to /dev/uinput, because XTest can crash this X server";
        (reason.into(), false)
    })
}

/// The graphics drivers of the X server. Servers without real screens have none.
fn provider_names(link: &X11Link) -> Result<Vec<String>> {
    let list = link.conn.randr_get_providers(link.root)?.reply()?;
    list.providers
        .iter()
        .map(|provider| {
            let info = link
                .conn
                .randr_get_provider_info(*provider, list.timestamp)?
                .reply()?;
            Ok(String::from_utf8_lossy(&info.name).into_owned())
        })
        .collect()
}

/// Whether XTest clicks cannot trigger the cursor bug described above. `release` is the vendor
/// release number of the X server.
fn xtest_is_safe(release: u32, providers: &[String]) -> bool {
    release >= FIXED_RELEASE || !providers.iter().any(|name| name == "modesetting")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn xtest_is_refused_only_with_the_faulty_driver() {
        let modesetting = ["modesetting".to_string()];
        assert!(!xtest_is_safe(12_101_022, &modesetting));
        assert!(!xtest_is_safe(12_101_026, &modesetting));
        assert!(xtest_is_safe(12_601_000, &modesetting));
        assert!(xtest_is_safe(12_101_022, &["NVIDIA-0".to_string()]));
        assert!(xtest_is_safe(12_101_022, &[]));
    }
}
