//! Adding, resizing and removing one virtual screen.

use super::layout::{added_position, resize_layout, target_geometry, validate_connectivity};
use super::outputs::{query, virtual_name, xrandr, Output};
use super::plasma::{plasma_mode_id, plasma_snapshot, plasma_transaction, Priorities};
use super::{desktop_limits, MonitorPool, ADD, REMOVE, RESIZE};
use crate::core::MonitorRect;
use crate::error::{Error, Result};
use serde_json::Value;
use std::path::PathBuf;
use std::process::Command;

/// A checked change of one output, ready to be sent to Plasma or XRandR.
struct Change<'a> {
    action: u8,
    outputs: &'a [Output],
    output: &'a Output,
    /// Size of the mode.
    width: u16,
    height: u16,
    /// Size of the picture, which is rotated on some outputs.
    dimensions: (u32, u32),
    position: (i32, i32),
    /// The whole new arrangement, if other screens move too.
    layout: Option<Vec<Output>>,
}

impl<'a> Change<'a> {
    /// Work out where every screen will be. Fails if a screen would become unreachable for the
    /// mouse.
    fn plan(
        action: u8,
        outputs: &'a [Output],
        output: &'a Output,
        width: u16,
        height: u16,
    ) -> Result<Self> {
        let mut dimensions = (u32::from(width), u32::from(height));
        if output.quarter_turn() {
            dimensions = (dimensions.1, dimensions.0);
        }
        let name = &output.name;
        let layout = (action == RESIZE)
            .then(|| resize_layout(outputs, name, dimensions.0, dimensions.1, desktop_limits()))
            .transpose()?;
        let position = layout
            .as_ref()
            .and_then(|layout| target_geometry(layout, name))
            .or(output.geometry)
            .map_or_else(|| added_position(outputs), |g| (g.0, g.1));
        if layout.is_none() {
            let placement = (position.0, position.1, dimensions.0, dimensions.1);
            validate_connectivity(outputs, name, (action != REMOVE).then_some(placement))?;
        }
        Ok(Self {
            action,
            outputs,
            output,
            width,
            height,
            dimensions,
            position,
            layout,
        })
    }

    /// New positions of the other active screens, if they move too.
    fn others(&self) -> impl Iterator<Item = (&str, i32, i32)> {
        self.layout
            .iter()
            .flatten()
            .filter(|o| o.name != self.output.name)
            .filter_map(|o| o.geometry.map(|g| (o.name.as_str(), g.0, g.1)))
    }

    /// The change as commands for `kscreen-doctor`. `priorities` is the order of the screens in
    /// Plasma, updated here to match.
    fn plasma_commands(
        &self,
        snapshot: &Value,
        priorities: &mut Priorities,
    ) -> Result<Vec<String>> {
        let name = &self.output.name;
        let (width, height) = (self.width, self.height);
        let mut commands = Vec::new();
        if self.action == REMOVE {
            commands.push(format!("output.{name}.disable"));
            priorities.remove(name);
        } else {
            let selected = self
                .output
                .lowest_mode(width, height)
                .ok_or_else(|| Error::Msg(format!("{width}x{height} is unavailable")))?;
            let mode = plasma_mode_id(snapshot, name, width, height, selected.hz)?;
            let (x, y) = self.position;
            commands.extend([
                format!("output.{name}.mode.{mode}"),
                format!("output.{name}.enable"),
                format!("output.{name}.position.{x},{y}"),
            ]);
            // A new screen comes last.
            let last = priorities.values().max().copied().unwrap_or(0);
            priorities.entry(name.clone()).or_insert(last + 1);
        }
        commands.extend(
            self.others()
                .map(|(name, x, y)| format!("output.{name}.position.{x},{y}")),
        );
        Ok(commands)
    }

    /// The change as arguments for one call of `xrandr`.
    fn xrandr_args(&self) -> Result<Vec<String>> {
        let name = &self.output.name;
        let (width, height) = (self.width, self.height);
        let mut args = vec!["--output".into(), name.clone()];
        if self.action == REMOVE {
            args.push("--off".into());
        } else {
            let mode = self.output.lowest_mode(width, height).ok_or_else(|| {
                Error::Msg(format!(
                    "{width}x{height} at a usable refresh rate is not provisioned"
                ))
            })?;
            args.extend(["--mode".into(), mode.name.clone()]);
            args.extend(["--rate".into(), mode.hz.to_string()]);
            args.extend([
                "--pos".into(),
                format!("{}x{}", self.position.0, self.position.1),
            ]);
        }
        for (name, x, y) in self.others() {
            args.extend(["--output".into(), name.into()]);
            args.extend(["--pos".into(), format!("{x}x{y}")]);
        }
        if let Some(primary) = self
            .outputs
            .iter()
            .find(|o| o.primary && (self.action != REMOVE || o.name != *name))
        {
            args.extend(["--output".into(), primary.name.clone(), "--primary".into()]);
        }
        Ok(args)
    }

    /// XRandR and Plasma can report success without having done everything.
    fn verify(&self) -> Result<()> {
        let name = &self.output.name;
        let current = target_geometry(&query()?, name);
        if self.action == REMOVE {
            if current.is_some() {
                return Err(Error::Msg(format!("Display {name} is still active")));
            }
            return Ok(());
        }
        let current = current.map(|g| (g.2, g.3));
        if current != Some(self.dimensions) {
            return Err(Error::Msg(format!(
                "Display did not apply {}×{}; current size is {:?}",
                self.dimensions.0, self.dimensions.1, current
            )));
        }
        Ok(())
    }
}

/// The first virtual output that is switched off.
fn unused_output(outputs: &[Output]) -> Option<&Output> {
    outputs
        .iter()
        .find(|o| virtual_name(&o.name) && o.geometry.is_none())
}

/// Let a script register a new mode with the X server. The kernel driver accepts any size.
fn provision_mode(width: u16, height: u16) -> Result<()> {
    let script = std::env::var_os("FLOATDESK_DATA_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../.."))
        .join("scripts/vkms/modes.py");
    let status = Command::new("python3")
        .arg(script)
        .args(["--resolution", &width.to_string(), &height.to_string()])
        .status()?;
    if !status.success() {
        return Err(Error::Msg("Could not provision requested X11 mode".into()));
    }
    Ok(())
}

impl MonitorPool {
    /// Add, remove or resize a virtual screen. The user's arrangement is preserved: a new screen
    /// starts at the right, and removal does not move the others. The caller holds the transaction
    /// lock.
    pub(super) fn change_output(
        &mut self,
        action: u8,
        index: usize,
        width: u16,
        height: u16,
        sources: &[(String, MonitorRect)],
    ) -> Result<()> {
        let mut outputs = query()?;
        if action == ADD || action == RESIZE {
            let candidate = if action == ADD {
                unused_output(&outputs)
            } else {
                sources.get(index).and_then(|(name, _)| {
                    outputs
                        .iter()
                        .find(|o| o.name == *name && self.owned.contains(name))
                })
            };
            if candidate.is_some_and(|o| o.lowest_mode(width, height).is_none()) {
                provision_mode(width, height)?;
                outputs = query()?;
            }
        }
        let output = if action == ADD {
            unused_output(&outputs).ok_or_else(|| {
                Error::Msg(
                    "No unused VKMS outputs. Provision a larger pool before Xorg starts.".into(),
                )
            })?
        } else {
            let (name, _) = sources
                .get(index)
                .ok_or_else(|| Error::Msg("Unknown screen".into()))?;
            if !virtual_name(name) {
                return Err(Error::Msg(
                    "Only virtual displays can be changed or removed here".into(),
                ));
            }
            outputs
                .iter()
                .find(|o| o.name == *name)
                .ok_or_else(|| Error::Msg("Output disappeared".into()))?
        };
        let change = Change::plan(action, &outputs, output, width, height)?;
        if let Some((snapshot, mut priorities)) = plasma_snapshot(&outputs) {
            let commands = change.plasma_commands(&snapshot, &mut priorities)?;
            // Claim a newly inactive output before the transaction: a timed-out
            // desktop service can have applied part of the requested configuration.
            if action == ADD {
                self.owned.insert(output.name.clone());
            }
            plasma_transaction(commands, priorities)?;
            change.verify()?;
            self.note_owner(action, &output.name);
            return Ok(());
        }
        if let Err(error) = xrandr(change.xrandr_args()?, "XRandR rejected the display change") {
            // XRandR can apply part of a multi-output request before reporting failure.
            // Do not strand a newly created output outside this session's ownership.
            if action == ADD {
                let off = vec!["--output".into(), output.name.clone(), "--off".into()];
                let _ = xrandr(off, "Cannot undo");
            }
            return Err(error);
        }
        // XRandR has accepted the change, so the output is ours even if its size is wrong.
        if action != REMOVE {
            self.note_owner(action, &output.name);
        }
        change.verify()?;
        self.note_owner(action, &output.name);
        Ok(())
    }

    /// Remember which virtual screens this host switches off when it ends.
    fn note_owner(&mut self, action: u8, name: &str) {
        if action == REMOVE {
            self.owned.remove(name);
        } else {
            self.owned.insert(name.to_owned());
        }
    }
}
