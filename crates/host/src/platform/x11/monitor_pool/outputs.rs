//! The outputs XRandR knows: reading `xrandr`, naming, modes and roles.

use crate::core::MonitorRect;
use crate::error::{Error, Result};
use std::process::Command;

/// x, y, width and height in root pixels, after rotation.
pub type Geometry = (i32, i32, u32, u32);

/// A connected output. Without geometry it is switched off.
#[derive(Clone, Debug)]
pub struct Output {
    pub name: String,
    pub primary: bool,
    /// `left`, `right` or `inverted`, or `None` if the image is upright.
    pub rotation: Option<String>,
    pub current_rate: Option<f32>,
    pub geometry: Option<Geometry>,
    pub modes: Vec<Mode>,
}

/// One line of an output's mode list and one of its rates. The size is that before rotation.
#[derive(Clone, Debug, PartialEq)]
pub struct Mode {
    /// The name `xrandr --mode` expects. It need not be the size: `1920x1080_0.1`.
    pub name: String,
    pub width: u16,
    pub height: u16,
    pub hz: f32,
}

impl Output {
    /// Whether width and height of the picture are those of the mode swapped.
    pub fn quarter_turn(&self) -> bool {
        quarter_turn(self.rotation.as_deref())
    }

    /// The mode of this size with the lowest positive refresh rate, below 1 Hz included. A virtual
    /// screen shows nothing by itself, so a higher rate would only cost time.
    pub fn lowest_mode(&self, width: u16, height: u16) -> Option<&Mode> {
        self.modes
            .iter()
            .filter(|mode| (mode.width, mode.height) == (width, height))
            .filter(|mode| mode.hz.is_finite() && mode.hz > 0.0)
            .min_by(|a, b| a.hz.total_cmp(&b.hz))
    }
}

pub fn quarter_turn(rotation: Option<&str>) -> bool {
    matches!(rotation, Some("left" | "right"))
}

/// Parse a rectangle as XRandR prints it: `1920x1080-1920+40`.
pub(super) fn parse_geometry(value: &str) -> Option<Geometry> {
    let (width, rest) = value.split_once('x')?;
    let sign = rest.find(['+', '-'])?;
    let (height, positions) = rest.split_at(sign);
    let second = positions[1..].find(['+', '-'])? + 1;
    let (x, y) = positions.split_at(second);
    Some((
        x.parse().ok()?,
        y.parse().ok()?,
        width.parse().ok()?,
        height.parse().ok()?,
    ))
}

/// Parse the output of `xrandr --current`. Disconnected outputs are left out.
pub(super) fn parse_outputs(text: &str) -> Vec<Output> {
    let mut outputs: Vec<Output> = Vec::new();
    // Whether the indented lines that follow belong to the last output in the list.
    let mut listed = false;
    for line in text.lines() {
        let words: Vec<_> = line.split_whitespace().collect();
        if words.len() < 2 {
            continue;
        }
        if !line.starts_with(char::is_whitespace) {
            listed = words[1] == "connected";
            if listed {
                outputs.push(parse_output(&words));
            }
        } else if let Some(output) = outputs.last_mut().filter(|_| listed) {
            parse_mode(&words, output);
        }
    }
    outputs
}

/// Parse a line such as `DP-1 connected primary 1080x1920+0+0 left (normal left ...) 600mm x ...`.
/// The rotations in parentheses are the possible ones.
fn parse_output(words: &[&str]) -> Output {
    Output {
        name: words[0].into(),
        primary: words.contains(&"primary"),
        rotation: words
            .iter()
            .take_while(|word| !word.starts_with('('))
            .find(|word| matches!(**word, "left" | "right" | "inverted"))
            .map(|word| (*word).into()),
        current_rate: None,
        geometry: words.iter().find_map(|word| parse_geometry(word)),
        modes: Vec::new(),
    }
}

/// Parse a mode line such as `1920x1080_60 59.93*+ 50.00`. A star marks the current rate.
fn parse_mode(words: &[&str], output: &mut Output) {
    let size = words[0].split('_').next().unwrap_or("");
    let Some((width, height)) = size.split_once('x') else {
        return;
    };
    let (Ok(width), Ok(height)) = (width.parse(), height.parse()) else {
        return;
    };
    for rate in &words[1..] {
        let Ok(hz) = rate.trim_end_matches(['*', '+']).parse() else {
            continue;
        };
        if rate.contains('*') {
            output.current_rate = Some(hz);
        }
        output.modes.push(Mode {
            name: words[0].into(),
            width,
            height,
            hz,
        });
    }
}

/// Read all connected outputs.
pub fn query() -> Result<Vec<Output>> {
    let out = Command::new("xrandr").arg("--current").output()?;
    if !out.status.success() {
        return Err(Error::Msg("Cannot query XRandR outputs".into()));
    }
    Ok(parse_outputs(&String::from_utf8_lossy(&out.stdout)))
}

/// Run `xrandr` to change something. `failure` starts the message if it refuses.
pub(super) fn xrandr(args: Vec<String>, failure: &str) -> Result<()> {
    let result = Command::new("xrandr").args(args).output()?;
    if !result.status.success() {
        return Err(Error::Msg(format!(
            "{failure}: {}",
            String::from_utf8_lossy(&result.stderr).trim()
        )));
    }
    Ok(())
}

/// The active outputs in the order the client sees them: physical ones first, then by name. It
/// does not depend on position or on which one is primary.
pub(super) fn ordered_sources(mut outputs: Vec<Output>) -> Result<Vec<(String, MonitorRect)>> {
    outputs.sort_by_key(|o| (virtual_name(&o.name), o.name.clone()));
    let mut result = Vec::new();
    for output in outputs {
        if let Some((x, y, width, height)) = output.geometry {
            result.push((
                output.name,
                MonitorRect {
                    index: u8::try_from(result.len()).unwrap_or(u8::MAX),
                    x,
                    y,
                    width,
                    height,
                },
            ));
        }
    }
    if result.is_empty() {
        return Err(Error::Msg("No active X11 outputs".into()));
    }
    Ok(result)
}

/// Whether this is the name of a VKMS output, such as `Virtual-1` or `Virtual-1-2`.
pub fn virtual_name(name: &str) -> bool {
    name.strip_prefix("Virtual-").is_some_and(|s| {
        !s.is_empty()
            && s.split('-')
                .all(|p| !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit()))
    })
}

/// 0 unknown, 1 virtual, 2 physical, 3 built-in physical. No primary/order inference.
/// The numbers are part of the protocol.
pub(super) fn output_role(name: &str) -> u8 {
    const UNKNOWN: u8 = 0;
    const VIRTUAL: u8 = 1;
    const PHYSICAL: u8 = 2;
    const BUILT_IN: u8 = 3;
    if virtual_name(name) {
        return VIRTUAL;
    }
    let Ok(entries) = std::fs::read_dir("/sys/class/drm") else {
        return UNKNOWN;
    };
    // Entries are named `card1-HDMI-A-1`. X drivers call the same connector `HDMI-1`.
    let card = entries.flatten().find_map(|entry| {
        let full = entry.file_name().to_string_lossy().into_owned();
        let (card, connector) = full.split_once('-')?;
        let number = card.strip_prefix("card")?;
        let is_card = !number.is_empty() && number.bytes().all(|c| c.is_ascii_digit());
        let same = connector == name
            || connector
                .strip_prefix("HDMI-A-")
                .is_some_and(|n| name.strip_prefix("HDMI-") == Some(n));
        (is_card && same).then(|| card.to_owned())
    });
    let driver = card
        .and_then(|card| std::fs::canonicalize(format!("/sys/class/drm/{card}/device/driver")).ok())
        .and_then(|path| Some(path.file_name()?.to_str()?.to_owned()));
    match driver.as_deref() {
        None => UNKNOWN,
        Some("vkms" | "evdi") => VIRTUAL,
        Some(_)
            if ["eDP-", "LVDS-", "DSI-"]
                .iter()
                .any(|p| name.starts_with(p)) =>
        {
            BUILT_IN
        }
        Some(_) => PHYSICAL,
    }
}
