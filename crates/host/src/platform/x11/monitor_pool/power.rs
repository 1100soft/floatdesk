//! Switching all virtual screens off and restoring them.
//!
//! One persisted transaction shared by headset controls and the desktop shortcut. The arrangement
//! is saved to disk before anything changes, so it can be restored after a failure or a restart.

use super::outputs::{quarter_turn, query, virtual_name, xrandr, Geometry, Output};
use super::plasma::{plasma_mode_id, plasma_snapshot, plasma_transaction, Priorities};
use crate::error::{Error, Result};
use crate::platform::x11::user_state_dir;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::fs::{self, File, OpenOptions};
use std::io::{ErrorKind, Write as _};
use std::os::fd::AsRawFd;
use std::path::{Path, PathBuf};

/// One screen that was active. The field names are part of the saved file.
#[derive(Clone, Debug, Serialize, Deserialize)]
struct SavedOutput {
    name: String,
    geometry: Geometry,
    primary: bool,
    /// Missing in files of older hosts.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    rotation: Option<String>,
}

/// The arrangement before the virtual screens were switched off. While `disabled` is false, the
/// rest is history.
#[derive(Default, Serialize, Deserialize)]
struct SavedLayout {
    disabled: bool,
    outputs: Vec<SavedOutput>,
    priorities: Priorities,
}

/// The same change for Plasma and for XRandR. Only one of them is used.
struct Change {
    plasma: Vec<String>,
    priorities: Priorities,
    xrandr: Vec<String>,
}

fn state_path() -> Result<PathBuf> {
    let directory = user_state_dir().ok_or_else(|| Error::Msg("No user state directory".into()))?;
    Ok(directory.join("virtual-screens.json"))
}

fn load(path: &Path) -> Result<SavedLayout> {
    match fs::read(path) {
        Ok(bytes) => serde_json::from_slice(&bytes)
            .map_err(|e| Error::Msg(format!("Invalid saved virtual-screen layout: {e}"))),
        Err(e) if e.kind() == ErrorKind::NotFound => Ok(SavedLayout::default()),
        Err(e) => Err(e.into()),
    }
}

/// Replace the file so that a crash or power loss leaves either the old or the new one.
fn save(path: &Path, layout: &SavedLayout) -> Result<()> {
    let bytes = serde_json::to_vec_pretty(layout).map_err(|e| Error::Msg(e.to_string()))?;
    let temporary = path.with_extension("tmp");
    let mut file = File::create(&temporary)?;
    file.write_all(&bytes)?;
    file.sync_all()?;
    fs::rename(temporary, path)?;
    if let Some(directory) = path.parent() {
        File::open(directory)?.sync_all()?;
    }
    Ok(())
}

/// Whether the virtual screens are switched off and can be restored.
pub(super) fn disabled() -> bool {
    state_path()
        .and_then(|path| load(&path))
        .is_ok_and(|saved| saved.disabled)
}

/// Claim the right to change screens until the returned file is dropped. Fails if another process
/// or thread is changing them.
pub(super) fn transaction_lock() -> Result<File> {
    let path = state_path()?;
    if let Some(directory) = path.parent() {
        fs::create_dir_all(directory)?;
    }
    let lock = OpenOptions::new()
        .create(true)
        .truncate(false)
        .read(true)
        .write(true)
        .open(path.with_extension("lock"))?;
    // SAFETY: the descriptor belongs to `lock`, which is open.
    if unsafe { libc::flock(lock.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) } != 0 {
        return Err(Error::Msg(
            "A virtual-screen change is already running".into(),
        ));
    }
    Ok(lock)
}

/// Switch all virtual screens off, or restore the arrangement they had. Does nothing if that is
/// already so.
pub fn set_disabled(disable: bool) -> Result<()> {
    let _lock = transaction_lock()?;
    let path = state_path()?;
    let saved = load(&path)?;
    let outputs = query()?;
    let plasma = plasma_snapshot(&outputs);
    if disable {
        disable_all(&path, saved, &outputs, plasma)
    } else if saved.disabled {
        restore_all(&path, saved, &outputs, plasma)
    } else {
        Ok(())
    }
}

fn apply(change: Change, plasma: bool) -> Result<()> {
    if plasma {
        plasma_transaction(change.plasma, change.priorities)
    } else {
        xrandr(change.xrandr, "Virtual-screen change failed")
    }
}

/// Save the arrangement to `path` and switch off all virtual screens. Does nothing if none is on,
/// and refuses if no physical screen would stay on. `plasma` is its configuration and screen order,
/// if it manages this session.
///
/// `previous` is what the file holds. If an earlier attempt switched off only some of the screens,
/// that arrangement is kept, because the present one no longer contains them.
fn disable_all(
    path: &Path,
    previous: SavedLayout,
    outputs: &[Output],
    plasma: Option<(Value, Priorities)>,
) -> Result<()> {
    let active = || outputs.iter().filter(|o| o.geometry.is_some());
    let virtuals: Vec<_> = active().filter(|o| virtual_name(&o.name)).collect();
    if virtuals.is_empty() {
        return Ok(()); // Never overwrite a restorable snapshot.
    }
    if active().all(|o| virtual_name(&o.name)) {
        return Err(Error::Msg(
            "Keep a physical display enabled before disabling virtual screens".into(),
        ));
    }
    let unfinished = previous.disabled
        && virtuals.iter().all(|output| {
            previous
                .outputs
                .iter()
                .any(|row| row.name == output.name && Some(row.geometry) == output.geometry)
        });
    let saved = if unfinished {
        previous
    } else {
        let current = SavedLayout {
            disabled: true,
            outputs: active()
                .filter_map(|o| {
                    Some(SavedOutput {
                        name: o.name.clone(),
                        geometry: o.geometry?,
                        primary: o.primary,
                        rotation: o.rotation.clone(),
                    })
                })
                .collect(),
            priorities: plasma.as_ref().map(|(_, p)| p.clone()).unwrap_or_default(),
        };
        // Persist before touching scanout, including on partial desktop-service failure.
        save(path, &current)?;
        current
    };
    let mut change = Change {
        plasma: Vec::new(),
        priorities: saved.priorities,
        xrandr: Vec::new(),
    };
    change.priorities.retain(|name, _| !virtual_name(name));
    for output in virtuals {
        let name = &output.name;
        change
            .xrandr
            .extend(["--output".into(), name.clone(), "--off".into()]);
        change.plasma.push(format!("output.{name}.disable"));
    }
    apply(change, plasma.is_some())?;
    if query()?
        .iter()
        .any(|o| virtual_name(&o.name) && o.geometry.is_some())
    {
        return Err(Error::Msg(
            "Some virtual screens are still enabled; saved layout retained".into(),
        ));
    }
    Ok(())
}

/// Bring back the `saved` arrangement. Nothing is changed if one of its screens or modes is
/// missing. The file stays marked as disabled unless every virtual screen is back in its place.
fn restore_all(
    path: &Path,
    mut saved: SavedLayout,
    outputs: &[Output],
    plasma: Option<(Value, Priorities)>,
) -> Result<()> {
    let mut change = Change {
        plasma: Vec::new(),
        priorities: saved.priorities.clone(),
        xrandr: Vec::new(),
    };
    // Resolve every output/mode before making any change. Never silently restore a subset.
    for row in &saved.outputs {
        let output = outputs
            .iter()
            .find(|o| o.name == row.name)
            .ok_or_else(|| Error::Msg(format!("Saved output {} is unavailable", row.name)))?;
        restore_output(
            row,
            output,
            plasma.as_ref().map(|(snapshot, _)| snapshot),
            &mut change,
        )?;
    }
    apply(change, plasma.is_some())?;
    let now = query()?;
    for row in saved.outputs.iter().filter(|o| virtual_name(&o.name)) {
        let restored = now.iter().find(|o| o.name == row.name);
        if restored.and_then(|o| o.geometry) != Some(row.geometry) {
            return Err(Error::Msg(format!(
                "{} was not restored completely; saved layout retained",
                row.name
            )));
        }
    }
    saved.disabled = false;
    save(path, &saved)
}

/// Add what restores one screen: mode, rotation and position of a virtual one, and only the
/// position of a physical one.
fn restore_output(
    row: &SavedOutput,
    output: &Output,
    snapshot: Option<&Value>,
    change: &mut Change,
) -> Result<()> {
    let name = &row.name;
    let (x, y, width, height) = row.geometry;
    change.xrandr.extend(["--output".into(), name.clone()]);
    if virtual_name(name) {
        let side = |value: u32, label: &str| {
            u16::try_from(value).map_err(|_| Error::Msg(format!("Saved {label} is invalid")))
        };
        // The saved size is that of the picture, a mode is listed as it is before rotation.
        let mut size = (side(width, "width")?, side(height, "height")?);
        if quarter_turn(row.rotation.as_deref()) {
            size = (size.1, size.0);
        }
        let mode = output.lowest_mode(size.0, size.1).ok_or_else(|| {
            Error::Msg(format!(
                "Saved mode {width}x{height} is unavailable on {name}"
            ))
        })?;
        change.xrandr.extend(["--mode".into(), mode.name.clone()]);
        change.xrandr.extend(["--rate".into(), mode.hz.to_string()]);
        change.plasma.push(format!("output.{name}.enable"));
        if let Some(snapshot) = snapshot {
            let mode = plasma_mode_id(snapshot, name, size.0, size.1, mode.hz)?;
            change.plasma.push(format!("output.{name}.mode.{mode}"));
        }
        if let Some(rotation) = &row.rotation {
            change.xrandr.extend(["--rotate".into(), rotation.clone()]);
            change
                .plasma
                .push(format!("output.{name}.rotation.{rotation}"));
        }
    } else if output.geometry.is_none() {
        return Err(Error::Msg(format!(
            "Saved physical output {name} is disconnected"
        )));
    }
    change.xrandr.extend(["--pos".into(), format!("{x}x{y}")]);
    change
        .plasma
        .push(format!("output.{name}.position.{x},{y}"));
    if row.primary {
        change
            .xrandr
            .extend(["--output".into(), name.clone(), "--primary".into()]);
    }
    Ok(())
}
