//! Virtual screens: switching prepared VKMS outputs on and off, and arranging all screens.
//!
//! The kernel driver provides a fixed number of outputs before Xorg starts. This module never
//! rebuilds them and never changes the mode of a physical screen. A change goes through Plasma if
//! its configuration describes this X session, and through `xrandr` otherwise. Each change is one
//! request, so that no invalid arrangement appears in between.
//!
//! All of this runs programs and can take seconds. The session calls it from a worker thread.

mod change;
mod layout;
mod outputs;
mod plasma;
mod power;
mod status;
#[cfg(test)]
mod tests;

pub use layout::{desktop_rect, stream_size};
pub use outputs::{query, virtual_name};
pub use power::set_disabled as set_virtual_screens_disabled;

use self::layout::{arrangement_draft, moved_positions, positions, validate_connectivity};
use self::outputs::{ordered_sources, output_role, xrandr, Output};
use self::plasma::{plasma_snapshot, plasma_transaction};
use super::X11Link;
use crate::core::MonitorRect;
use crate::error::{Error, Result};
use std::collections::BTreeSet;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::OnceLock;
use x11rb::protocol::randr::ConnectionExt as _;

/// Actions of [`MonitorPool::apply`]. The numbers are part of the protocol. The session handles 0
/// (refresh) and 5 (whole arrangement) itself. Any other number sets the mode of a screen without
/// moving the others.
const ADD: u8 = 1;
const REMOVE: u8 = 2;
const RESIZE: u8 = 3;
const MOVE: u8 = 4;
const DISABLE_ALL: u8 = 6;
const RESTORE_ALL: u8 = 7;

/// How many screens the client's status messages describe.
const MAX_REPORTED: usize = 6;

/// The largest framebuffer the X server allows. Read once.
fn desktop_limits() -> (u32, u32) {
    static LIMITS: OnceLock<(u32, u32)> = OnceLock::new();
    *LIMITS.get_or_init(|| {
        (|| -> Result<(u32, u32)> {
            let link = X11Link::open()?;
            let size = link.conn.randr_get_screen_size_range(link.root)?.reply()?;
            Ok((u32::from(size.max_width), u32::from(size.max_height)))
        })()
        .unwrap_or((32767, 32767))
    })
}

/// Changes screens, and switches off the virtual screens it owns when it is dropped.
pub struct MonitorPool {
    /// Outputs that this host switched on.
    owned: BTreeSet<String>,
}

/// The outputs of a comma-separated list that are active virtual screens.
fn resume_outputs(names: &str, outputs: &[Output]) -> BTreeSet<String> {
    names
        .split(',')
        .filter(|name| {
            outputs
                .iter()
                .any(|o| o.name == *name && virtual_name(name) && o.geometry.is_some())
        })
        .map(str::to_owned)
        .collect()
}

impl MonitorPool {
    /// Create the pool of this process. `FLOATDESK_RESUME_OUTPUTS` can name virtual screens that an
    /// earlier host left on; the first pool takes them over.
    pub fn new() -> Self {
        // One-time explicit ownership transfer for a host upgrade that retains scanout.
        // Worker placeholders must never adopt the same outputs a second time.
        static RESUMED: AtomicBool = AtomicBool::new(false);
        let owned = if !RESUMED.swap(true, Ordering::Relaxed) {
            std::env::var("FLOATDESK_RESUME_OUTPUTS")
                .ok()
                .map(|names| resume_outputs(&names, &query().unwrap_or_default()))
                .unwrap_or_default()
        } else {
            BTreeSet::new()
        };
        Self { owned }
    }

    /// Create a pool that only reads.
    pub fn observer() -> Self {
        Self {
            owned: BTreeSet::new(),
        }
    }

    /// The active screens by name, in the order in which the client numbers them.
    pub fn sources(&self) -> Result<Vec<(String, MonitorRect)>> {
        ordered_sources(query()?)
    }

    /// Names, roles and the bit of the primary screen, for the first screens of `sources`.
    pub fn identity(&self, sources: &[(String, MonitorRect)]) -> (Vec<String>, Vec<u8>, u8) {
        let primary = query()
            .ok()
            .and_then(|rows| rows.into_iter().find(|o| o.primary))
            .map(|o| o.name);
        let sources = &sources[..sources.len().min(MAX_REPORTED)];
        let names = sources.iter().map(|(n, _)| n.clone()).collect();
        let roles = sources.iter().map(|(n, _)| output_role(n)).collect();
        let mask = screen_mask(sources, |name| Some(name) == primary.as_deref());
        (names, roles, mask)
    }

    /// How many virtual screens can still be added.
    pub fn capacity(&self) -> u8 {
        query()
            .map(|o| {
                o.iter()
                    .filter(|o| virtual_name(&o.name) && o.geometry.is_none())
                    .count()
                    .min(255) as u8
            })
            .unwrap_or(0)
    }

    /// The bits of the screens the client may change: all virtual ones, also those that this host
    /// did not switch on.
    pub fn owned_mask(&self, sources: &[(String, MonitorRect)]) -> u8 {
        screen_mask(&sources[..sources.len().min(MAX_REPORTED)], virtual_name)
    }

    /// Arrangement editing changes position only, including explicitly dragged physical screens.
    fn move_output(
        &self,
        index: usize,
        x: i16,
        y: i16,
        sources: &[(String, MonitorRect)],
    ) -> Result<()> {
        let (name, _) = sources
            .get(index)
            .ok_or_else(|| Error::Msg("Unknown screen".into()))?;
        let outputs = query()?;
        let (_, _, width, height) = outputs
            .iter()
            .find(|o| o.name == *name)
            .ok_or_else(|| Error::Msg("Output changed; refresh the arrangement".into()))?
            .geometry
            .ok_or_else(|| Error::Msg("Screen is no longer active".into()))?;
        let (x, y) = (i32::from(x), i32::from(y));
        validate_connectivity(&outputs, name, Some((x, y, width, height)))?;
        let positions = moved_positions(&outputs, name, x, y, desktop_limits())?;
        self.commit_positions(&outputs, positions)
    }

    /// Validate the complete draft before one native display transaction.
    pub fn apply_arrangement(&self, rows: &serde_json::Value) -> Result<()> {
        let _transaction = power::transaction_lock()?;
        let outputs = query()?;
        let proposed = arrangement_draft(&outputs, rows, desktop_limits())?;
        self.commit_positions(&outputs, positions(&proposed))
    }

    /// Move all active outputs at once.
    fn commit_positions(
        &self,
        outputs: &[Output],
        positions: Vec<(String, i32, i32)>,
    ) -> Result<()> {
        if super::arrange::move_positions(&positions)? {
            return Ok(());
        }
        if let Some((_, priorities)) = plasma_snapshot(outputs) {
            let commands = positions
                .iter()
                .map(|(n, x, y)| format!("output.{n}.position.{x},{y}"))
                .collect();
            return plasma_transaction(commands, priorities);
        }
        let mut args = Vec::new();
        for (n, x, y) in positions {
            args.extend(["--output".into(), n, "--pos".into(), format!("{x}x{y}")]);
        }
        if let Some(primary) = outputs.iter().find(|o| o.primary && o.geometry.is_some()) {
            args.extend(["--output".into(), primary.name.clone(), "--primary".into()]);
        }
        xrandr(args, "Cannot move screen")
    }

    /// Carry out a screen action of the client. `index` is the screen's place in `sources`, and
    /// `width` and `height` are the size of its mode in pixels. [`MOVE`] passes a signed position in
    /// them instead.
    pub fn apply(
        &mut self,
        action: u8,
        index: usize,
        width: u16,
        height: u16,
        sources: &[(String, MonitorRect)],
    ) -> Result<()> {
        if matches!(action, DISABLE_ALL | RESTORE_ALL) {
            // This takes the transaction lock itself. The saved arrangement now decides which
            // virtual screens are on, so none is switched off when this host ends.
            power::set_disabled(action == DISABLE_ALL)?;
            self.owned.retain(|name| !virtual_name(name));
            return Ok(());
        }
        let _transaction = power::transaction_lock()?;
        if action == MOVE {
            return self.move_output(index, width as i16, height as i16, sources);
        }
        self.change_output(action, index, width, height, sources)
    }
}

/// One bit per screen for which `matches` is true, at its stream index.
fn screen_mask(sources: &[(String, MonitorRect)], matches: impl Fn(&str) -> bool) -> u8 {
    sources
        .iter()
        .filter(|(name, _)| matches(name))
        .fold(0, |mask, (_, rect)| mask | 1 << rect.index)
}

impl Drop for MonitorPool {
    fn drop(&mut self) {
        if self.owned.is_empty() {
            return;
        }
        let outputs = query().unwrap_or_default();
        if let Some((_, mut priorities)) = plasma_snapshot(&outputs) {
            priorities.retain(|name, _| !self.owned.contains(name));
            let commands = self
                .owned
                .iter()
                .map(|n| format!("output.{n}.disable"))
                .collect();
            if plasma_transaction(commands, priorities).is_ok() {
                return;
            }
        }
        let mut args = Vec::new();
        for name in &self.owned {
            args.extend(["--output".into(), name.clone(), "--off".into()]);
        }
        let remaining = || {
            outputs
                .iter()
                .filter(|o| o.geometry.is_some() && !self.owned.contains(&o.name))
        };
        if let Some(primary) = remaining()
            .find(|o| o.primary)
            .or_else(|| remaining().next())
        {
            args.extend(["--output".into(), primary.name.clone(), "--primary".into()]);
        }
        let _ = xrandr(args, "Cannot switch off virtual screens");
    }
}
