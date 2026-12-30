//! Input devices and the mapping from normalized monitor positions to root pixels.
use super::shared::ClientTarget;
use crate::core::MonitorRect;
use crate::error::Result;
use crate::platform::touchpad::VirtualTouchpad;
use crate::platform::x11::{X11Mouse, X11Pointer};
use std::net::SocketAddr;

/// The devices through which the client controls the desktop.
pub(super) struct InputDevices {
    mouse: X11Mouse,
    /// Absent when uinput is unavailable. Mouse input still works then.
    touchpad: Option<VirtualTouchpad>,
}
impl InputDevices {
    /// Devices that point through `pointer`, which the cursor thread shares.
    pub fn open(pointer: X11Pointer) -> Self {
        let touchpad = match VirtualTouchpad::open() {
            Ok(device) => {
                tracing::info!(syspath=?device.syspath(),"native virtual touchpad ready");
                Some(device)
            }
            Err(error) => {
                tracing::warn!(%error,"native touchpad unavailable; mouse input remains available");
                None
            }
        };
        Self {
            mouse: X11Mouse::new(pointer),
            touchpad,
        }
    }
    pub fn move_pointer(&mut self, x: i32, y: i32, down: bool) -> Result<()> {
        self.mouse.move_pointer(x, y, down)
    }
    pub fn click(&mut self, x: i32, y: i32, button: u8) -> Result<()> {
        self.mouse.click(x, y, button)
    }
    pub fn touch(&mut self, fingers: u8, x: f32, y: f32) -> Result<()> {
        self.touchpad
            .as_mut()
            .map_or(Ok(()), |pad| pad.update(fingers, x, y))
    }
    pub fn release(&mut self) {
        if let Err(error) = self.mouse.release() {
            tracing::warn!(%error,"could not release the mouse button");
        }
        if let Some(Err(error)) = self.touchpad.as_mut().map(VirtualTouchpad::release) {
            tracing::warn!(%error,"could not release the touchpad contacts");
        }
    }
    pub fn expire(&mut self) {
        self.mouse.expire();
        if let Some(pad) = &mut self.touchpad {
            pad.expire();
        }
    }
}

/// Input sequences wrap, so compare them by signed distance. The first one is always new.
pub(super) fn is_newer(sequence: u32, last: Option<u32>) -> bool {
    last.is_none_or(|last| (sequence.wrapping_sub(last) as i32) > 0)
}

/// A normalized contact from the headset.
#[derive(Clone, Copy)]
pub(super) struct Contact {
    pub monitor: u8,
    pub x: f32,
    pub y: f32,
    pub sequence: u32,
}
impl Contact {
    /// Root pixel under the contact, if it lies on a known monitor.
    pub fn root_position(&self, monitors: &[MonitorRect]) -> Option<(i32, i32)> {
        if !(0.0..=1.0).contains(&self.x) || !(0.0..=1.0).contains(&self.y) {
            return None;
        }
        let rect = monitors
            .iter()
            .find(|rect| rect.index == self.monitor && rect.width > 0 && rect.height > 0)?;
        Some((
            rect.x + (self.x * (rect.width - 1) as f32).round() as i32,
            rect.y + (self.y * (rect.height - 1) as f32).round() as i32,
        ))
    }
    /// Map the contact and consume its sequence. An unmapped contact consumes nothing.
    fn accept(&self, last: &mut Option<u32>, monitors: &[MonitorRect]) -> Option<(i32, i32)> {
        if !is_newer(self.sequence, *last) {
            return None;
        }
        let position = self.root_position(monitors)?;
        *last = Some(self.sequence);
        Some(position)
    }
}

/// Accept a pointer move from the connected client.
pub(super) fn pointer_position(
    client: &mut Option<ClientTarget>,
    monitors: &[MonitorRect],
    from: SocketAddr,
    contact: Contact,
) -> Option<(i32, i32)> {
    let client = client.as_mut().filter(|client| client.control == from)?;
    contact.accept(&mut client.pointer_sequence, monitors)
}

/// Accept a click. Clicks are retried, so they are deduplicated independently of motion.
pub(super) fn click_position(
    client: &mut Option<ClientTarget>,
    monitors: &[MonitorRect],
    from: SocketAddr,
    contact: Contact,
) -> Option<(i32, i32)> {
    let client = client.as_mut().filter(|client| client.control == from)?;
    contact.accept(&mut client.click_sequence, monitors)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn at(monitor: u8, x: f32, y: f32, sequence: u32) -> Contact {
        Contact {
            monitor,
            x,
            y,
            sequence,
        }
    }

    #[test]
    fn pointer_requires_active_peer_and_fresh_sequence_and_maps_monitor_bounds() {
        let peer: SocketAddr = "127.0.0.1:4000".parse().unwrap();
        let other: SocketAddr = "127.0.0.1:4001".parse().unwrap();
        let mut client = Some(ClientTarget::new(peer, 48000, 1));
        let monitors = [MonitorRect {
            index: 2,
            x: 2560,
            y: 100,
            width: 1920,
            height: 1080,
        }];
        assert_eq!(
            pointer_position(&mut None, &monitors, peer, at(2, 0.0, 0.0, 1)),
            None
        );
        let mut position = |from, contact| pointer_position(&mut client, &monitors, from, contact);
        assert_eq!(position(other, at(2, 0.0, 0.0, 1)), None);
        assert_eq!(position(peer, at(0, 0.0, 0.0, 1)), None);
        assert_eq!(position(peer, at(2, f32::NAN, 0.0, 1)), None);
        assert_eq!(position(peer, at(2, 1.01, 0.0, 1)), None);
        assert_eq!(position(peer, at(2, 0.0, 0.0, u32::MAX)), Some((2560, 100)));
        assert_eq!(position(peer, at(2, 1.0, 1.0, 0)), Some((4479, 1179)));
        assert_eq!(position(peer, at(2, 0.5, 0.5, 0)), None);
        assert_eq!(position(peer, at(2, 0.5, 0.5, u32::MAX)), None);
    }

    #[test]
    fn atomic_click_retries_are_deduplicated_independently_of_motion() {
        let peer: SocketAddr = "127.0.0.1:4000".parse().unwrap();
        let mut client = Some(ClientTarget::new(peer, 48000, 1));
        client.as_mut().unwrap().pointer_sequence = Some(900);
        let monitors = [MonitorRect {
            index: 0,
            x: 100,
            y: 200,
            width: 101,
            height: 51,
        }];
        let mut click =
            |sequence| click_position(&mut client, &monitors, peer, at(0, 0.5, 0.5, sequence));
        assert_eq!(click(1), Some((150, 225)));
        assert_eq!(click(1), None);
        assert_eq!(click(1), None);
        assert_eq!(click(2), Some((150, 225)));
    }
}
