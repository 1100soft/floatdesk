//! The pointer as driven by Hand Mouse: moves, clicks and one held left button.
//!
//! How moves and buttons reach the X server is up to [`X11Pointer`]. The session's input loop owns the only [`X11Mouse`]. A held button is a lease: it is
//! released if input stops arriving, so losing the headset never leaves it pressed.

use super::X11Pointer;
use crate::error::Result;
use std::time::{Duration, Instant};

/// X11 number of the left button.
const LEFT_BUTTON: u8 = 1;
/// A held button is released when no pointer input has arrived for this long.
const HOLD_LEASE: Duration = Duration::from_millis(300);

/// Pointer control for the hands. Dropping it releases a held button.
pub struct X11Mouse {
    pointer: X11Pointer,
    /// False if buttons cannot be pressed on this host. Then the hands only move the pointer.
    has_buttons: bool,
    left_down: bool,
    /// When the lease was last renewed.
    pub(super) last_input: Instant,
}

impl X11Mouse {
    pub fn new(pointer: X11Pointer) -> Self {
        Self {
            has_buttons: pointer.has_buttons(),
            pointer,
            left_down: false,
            last_input: Instant::now(),
        }
    }

    /// Move the pointer to root coordinates, then press or release the left button if
    /// `left_down` differs from its current state. This renews the lease of a held button.
    pub fn move_pointer(&mut self, x: i32, y: i32, left_down: bool) -> Result<()> {
        self.pointer.move_to(x, y)?;
        let left_down = left_down && self.has_buttons;
        if self.left_down != left_down {
            self.pointer.button(LEFT_BUTTON, left_down)?;
            self.left_down = left_down;
        }
        self.last_input = Instant::now();
        Ok(())
    }

    /// Move to root coordinates and click once. The click is ignored during a left drag.
    pub fn click(&mut self, x: i32, y: i32, button: u8) -> Result<()> {
        if self.left_down {
            tracing::warn!(button, "atomic click ignored while left drag held");
            return Ok(());
        }
        self.pointer.click(x, y, button)
    }

    /// Release the left button if this mouse holds it.
    pub fn release(&mut self) -> Result<()> {
        if self.left_down {
            self.pointer.button(LEFT_BUTTON, false)?;
            self.left_down = false;
        }
        Ok(())
    }

    /// Release a held button whose lease has run out. The input loop calls this regularly.
    pub fn expire(&mut self) {
        if self.left_down && self.last_input.elapsed() >= HOLD_LEASE {
            if let Err(error) = self.release() {
                tracing::warn!(%error,"could not release timed-out drag");
            }
        }
    }
}

impl Drop for X11Mouse {
    fn drop(&mut self) {
        let _ = self.release();
    }
}
