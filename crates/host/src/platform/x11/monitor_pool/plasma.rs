//! Display changes through Plasma, so that its own configuration stays in step.
//!
//! `kscreen-doctor` reads and writes the whole configuration. Without it, or if it describes
//! another X session, the callers use `xrandr`.

use super::outputs::Output;
use crate::error::{Error, Result};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use std::process::{Command, Output as Reply};

/// Screen priorities by output name. 1 is the primary screen.
pub(super) type Priorities = BTreeMap<String, u32>;

/// Run `kscreen-doctor` for at most `seconds`. A running input method would delay it.
fn kscreen_doctor(seconds: &str, args: &[String]) -> std::io::Result<Reply> {
    Command::new("timeout")
        .args([seconds, "kscreen-doctor"])
        .args(args)
        .env("QT_IM_MODULE", "none")
        .output()
}

/// Plasma's configuration and priorities, or `None` if it does not match `outputs` exactly.
pub(super) fn plasma_snapshot(outputs: &[Output]) -> Option<(Value, Priorities)> {
    let reply = kscreen_doctor("1", &["-j".into()]).ok()?;
    let value: Value = serde_json::from_slice(&reply.stdout).ok()?;
    let rows = value["outputs"].as_array()?;
    let active: BTreeSet<_> = outputs
        .iter()
        .filter(|o| o.geometry.is_some())
        .map(|o| o.name.as_str())
        .collect();
    let reported: BTreeSet<_> = rows
        .iter()
        .filter(|o| o["enabled"].as_bool() == Some(true))
        .filter_map(|o| o["name"].as_str())
        .collect();
    // Never address another X session's KScreen daemon (e.g. private Xvfb checks).
    if active != reported {
        return None;
    }
    for output in outputs {
        let Some((x, y, width, height)) = output.geometry else {
            continue;
        };
        let row = rows
            .iter()
            .find(|r| r["name"].as_str() == Some(output.name.as_str()))?;
        if row["pos"]["x"].as_i64() != Some(x.into())
            || row["pos"]["y"].as_i64() != Some(y.into())
            || row["size"]["width"].as_u64() != Some(width.into())
            || row["size"]["height"].as_u64() != Some(height.into())
        {
            return None;
        }
    }
    let priorities = rows
        .iter()
        .filter_map(|row| Some((row["name"].as_str()?, row["priority"].as_u64()?)))
        .filter(|(name, priority)| active.contains(name) && (1..=100).contains(priority))
        .map(|(name, priority)| (name.to_owned(), priority as u32))
        .collect();
    Some((value, priorities))
}

/// Plasma's id of the mode that XRandR lists with this size and rate. Both round rates differently.
pub(super) fn plasma_mode_id<'a>(
    snapshot: &'a Value,
    name: &str,
    width: u16,
    height: u16,
    rate: f32,
) -> Result<&'a str> {
    let distance =
        |mode: &Value| (mode["refreshRate"].as_f64().unwrap_or(1e9) - f64::from(rate)).abs();
    snapshot["outputs"]
        .as_array()
        .and_then(|rows| rows.iter().find(|row| row["name"].as_str() == Some(name)))
        .and_then(|row| row["modes"].as_array())
        .and_then(|modes| {
            modes
                .iter()
                .filter(|m| {
                    m["size"]["width"].as_u64() == Some(width.into())
                        && m["size"]["height"].as_u64() == Some(height.into())
                })
                .min_by(|a, b| distance(a).total_cmp(&distance(b)))
        })
        .filter(|mode| distance(mode) < 0.1)
        .and_then(|mode| mode["id"].as_str())
        .ok_or_else(|| {
            Error::Msg(format!(
                "Requested mode is not available in Plasma on {name}"
            ))
        })
}

/// Apply all commands as one change, together with the priorities, numbered from 1 without gaps.
pub(super) fn plasma_transaction(mut commands: Vec<String>, priorities: Priorities) -> Result<()> {
    let mut ordered: Vec<_> = priorities.into_iter().collect();
    ordered.sort_by_key(|(_, priority)| *priority);
    commands.extend(
        ordered
            .iter()
            .zip(1..)
            .map(|((name, _), priority)| format!("output.{name}.priority.{priority}")),
    );
    let result = kscreen_doctor("120", &commands)?;
    if !result.status.success() {
        return Err(Error::Msg(format!(
            "Plasma rejected screen change: {}",
            String::from_utf8_lossy(&result.stderr).trim()
        )));
    }
    Ok(())
}
