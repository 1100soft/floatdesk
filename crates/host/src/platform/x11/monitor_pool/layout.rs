//! Rules for the arrangement of screens. Nothing here changes a display.
//!
//! Screens must not overlap, and the pointer must be able to reach each of them from the primary
//! one across shared edges. An arrangement that already breaks this can be repaired step by step.

use super::outputs::{Geometry, Output};
use crate::core::MonitorRect;
use crate::error::{Error, Result};
use std::collections::BTreeSet;

/// One capture rectangle preserves X11's arrangement, including gaps and overlaps.
pub fn desktop_rect(sources: &[(String, MonitorRect)]) -> Result<MonitorRect> {
    let rects = || sources.iter().map(|(_, rect)| rect);
    let left = rects().map(|r| r.x).min();
    let top = rects().map(|r| r.y).min();
    let right = rects().map(|r| i64::from(r.x) + i64::from(r.width)).max();
    let bottom = rects().map(|r| i64::from(r.y) + i64::from(r.height)).max();
    let (Some(x), Some(y), Some(right), Some(bottom)) = (left, top, right, bottom) else {
        return Err(Error::Msg("No desktop outputs".into()));
    };
    Ok(MonitorRect {
        index: 0,
        x,
        y,
        width: u32::try_from(right - i64::from(x))
            .map_err(|_| Error::Msg("Desktop width overflow".into()))?,
        height: u32::try_from(bottom - i64::from(y))
            .map_err(|_| Error::Msg("Desktop height overflow".into()))?,
    })
}

const STREAM_MAX_WIDTH: u16 = 4096;
const STREAM_MAX_HEIGHT: u16 = 2160;

/// Fit a combined desktop within a practical single H.264 decoder envelope. Both sides are even,
/// as the encoder requires.
pub fn stream_size(rect: MonitorRect) -> (u16, u16) {
    let scale = (f64::from(STREAM_MAX_WIDTH) / f64::from(rect.width))
        .min(f64::from(STREAM_MAX_HEIGHT) / f64::from(rect.height))
        .min(1.0);
    let side = |length: u32| ((f64::from(length) * scale).floor() as u16 / 2 * 2).max(2);
    (side(rect.width), side(rect.height))
}

/// How far two rectangles overlap horizontally and vertically. 0 means that their edges are in
/// line, a negative number is the gap.
fn overlap(a: Geometry, b: Geometry) -> (i64, i64) {
    let along = |a: i32, a_length: u32, b: i32, b_length: u32| {
        (i64::from(a) + i64::from(a_length)).min(i64::from(b) + i64::from(b_length))
            - i64::from(a.max(b))
    };
    (along(a.0, a.2, b.0, b.2), along(a.1, a.3, b.1, b.3))
}

/// Whether they cover a common area.
fn intersects(a: Geometry, b: Geometry) -> bool {
    let (x, y) = overlap(a, b);
    x > 0 && y > 0
}

/// Whether they share a part of an edge without covering each other. A corner is not enough.
fn touches(a: Geometry, b: Geometry) -> bool {
    let (x, y) = overlap(a, b);
    (x == 0 && y > 0) || (y == 0 && x > 0)
}

/// For every rectangle, whether the pointer can get there from `root`.
fn reachable_screens(rects: &[Geometry], root: usize) -> Vec<bool> {
    let mut reached = vec![false; rects.len()];
    if rects.is_empty() {
        return reached;
    }
    let root = root.min(rects.len() - 1);
    reached[root] = true;
    let mut pending = vec![root];
    while let Some(from) = pending.pop() {
        for (to, rect) in rects.iter().enumerate() {
            if !reached[to] && (touches(rects[from], *rect) || intersects(rects[from], *rect)) {
                reached[to] = true;
                pending.push(to);
            }
        }
    }
    reached
}

/// The rectangle of an active output.
pub(super) fn target_geometry(outputs: &[Output], name: &str) -> Option<Geometry> {
    outputs
        .iter()
        .find(|o| o.name == name)
        .and_then(|o| o.geometry)
}

/// Check a change of one output: its new rectangle, or `None` to switch it off.
///
/// The result must be connected. If the current arrangement is not, a change that leaves fewer
/// screens out of reach is accepted too.
pub(super) fn validate_connectivity(
    outputs: &[Output],
    name: &str,
    placement: Option<Geometry>,
) -> Result<()> {
    let before: Vec<_> = outputs
        .iter()
        .filter_map(|o| Some((o.name.as_str(), o.geometry?)))
        .collect();
    let primary = outputs
        .iter()
        .find(|o| o.primary && o.geometry.is_some())
        .map(|o| o.name.as_str())
        .or_else(|| before.first().map(|(n, _)| *n));
    let mut after: Vec<_> = before.iter().filter(|(n, _)| *n != name).copied().collect();
    after.extend(placement.map(|geometry| (name, geometry)));
    if after.is_empty() {
        return Err(Error::Msg("Keep at least one active screen".into()));
    }
    for (i, (_, a)) in after.iter().enumerate() {
        if after[i + 1..].iter().any(|(_, b)| intersects(*a, *b)) {
            return Err(Error::Msg(
                "Screens cannot overlap. Place them against a shared edge.".into(),
            ));
        }
    }
    let unreachable = |items: &[(&str, Geometry)]| {
        let root = items
            .iter()
            .position(|(n, _)| Some(*n) == primary)
            .unwrap_or(0);
        let rects: Vec<_> = items.iter().map(|(_, geometry)| *geometry).collect();
        reachable_screens(&rects, root)
            .into_iter()
            .filter(|reached| !reached)
            .count()
    };
    let orphaned = unreachable(&after);
    let removes_primary = primary == Some(name) && placement.is_none();
    if orphaned == 0 || (!removes_primary && orphaned < unreachable(&before)) {
        return Ok(());
    }
    Err(Error::Msg("Screens must stay connected to the primary through shared edges. This change would leave a disconnected screen.".into()))
}

/// Check a complete arrangement from the client and return the outputs with their new positions.
///
/// The rows must name every active output with its current size. Otherwise the client edited an
/// arrangement that no longer exists.
pub(super) fn arrangement_draft(
    outputs: &[Output],
    rows: &serde_json::Value,
    limits: (u32, u32),
) -> Result<Vec<Output>> {
    let invalid = || Error::Msg("Screen arrangement changed; refresh before applying".into());
    let rows = rows.as_array().ok_or_else(invalid)?;
    let active = outputs.iter().filter(|o| o.geometry.is_some()).count();
    if rows.len() != active || active == 0 {
        return Err(invalid());
    }
    let mut proposed = outputs.to_vec();
    let mut seen = BTreeSet::new();
    for row in rows {
        let name = row["name"].as_str().ok_or_else(invalid)?;
        if !seen.insert(name) {
            return Err(invalid());
        }
        let geometry = proposed
            .iter_mut()
            .find(|o| o.name == name)
            .and_then(|o| o.geometry.as_mut())
            .ok_or_else(invalid)?;
        if row["width"].as_u64() != Some(geometry.2.into())
            || row["height"].as_u64() != Some(geometry.3.into())
        {
            return Err(invalid());
        }
        let position = |key: &str| {
            row[key]
                .as_i64()
                .and_then(|v| i16::try_from(v).ok())
                .map(i32::from)
                .ok_or_else(invalid)
        };
        (geometry.0, geometry.1) = (position("x")?, position("y")?);
    }
    let first = proposed
        .iter()
        .find(|o| o.geometry.is_some())
        .ok_or_else(invalid)?;
    validate_connectivity(&proposed, &first.name, first.geometry)?;
    // Unlike a single repair move, Apply requires a wholly connected layout.
    let rects: Vec<_> = proposed.iter().filter_map(|o| o.geometry).collect();
    if reachable_screens(&rects, 0).contains(&false) {
        return Err(Error::Msg("Screens must share edges without gaps".into()));
    }
    move_to_origin(&mut proposed, limits)?;
    Ok(proposed)
}

/// Positions of all active outputs after moving one of them.
///
/// X11 needs nonnegative positions: moving past top/left translates the entire
/// proposed layout in one transaction, preserving relative placement and priority.
pub(super) fn moved_positions(
    outputs: &[Output],
    name: &str,
    x: i32,
    y: i32,
    limits: (u32, u32),
) -> Result<Vec<(String, i32, i32)>> {
    let mut moved = outputs.to_vec();
    let target = moved.iter_mut().find(|o| o.name == name);
    if let Some(geometry) = target.and_then(|o| o.geometry.as_mut()) {
        (geometry.0, geometry.1) = (x, y);
    }
    move_to_origin(&mut moved, limits)?;
    Ok(positions(&moved))
}

/// Name and position of every active output.
pub(super) fn positions(outputs: &[Output]) -> Vec<(String, i32, i32)> {
    outputs
        .iter()
        .filter_map(|o| o.geometry.map(|g| (o.name.clone(), g.0, g.1)))
        .collect()
}

/// Translate the arrangement so that no position is negative. Space at the top and left stays.
/// Fails if it does not fit into the largest framebuffer, `limits`.
fn move_to_origin(outputs: &mut [Output], limits: (u32, u32)) -> Result<()> {
    let active = || outputs.iter().filter_map(|o| o.geometry);
    let left = active().map(|g| g.0).min().unwrap_or(0).min(0);
    let top = active().map(|g| g.1).min().unwrap_or(0).min(0);
    if active().any(|g| {
        i64::from(g.0) - i64::from(left) + i64::from(g.2) > i64::from(limits.0)
            || i64::from(g.1) - i64::from(top) + i64::from(g.3) > i64::from(limits.1)
    }) {
        return Err(Error::Msg(
            "Arrangement exceeds the X server’s framebuffer dimensions".into(),
        ));
    }
    for geometry in outputs.iter_mut().filter_map(|o| o.geometry.as_mut()) {
        geometry.0 -= left;
        geometry.1 -= top;
    }
    Ok(())
}

/// Give one output a new size and move the others as little as possible to stay connected.
pub(super) fn resize_layout(
    outputs: &[Output],
    name: &str,
    width: u32,
    height: u32,
    limits: (u32, u32),
) -> Result<Vec<Output>> {
    let mut proposed = outputs.to_vec();
    let geometry = proposed
        .iter_mut()
        .find(|o| o.name == name)
        .ok_or_else(|| Error::Msg("Unknown screen".into()))?
        .geometry
        .as_mut()
        .ok_or_else(|| Error::Msg("Screen is inactive".into()))?;
    (geometry.2, geometry.3) = (width, height);
    if validate_connectivity(&proposed, name, target_geometry(&proposed, name)).is_ok() {
        return Ok(proposed);
    }
    // Place the screens again one by one, from the primary one outwards along the old edges.
    let mut remaining: Vec<_> = (0..proposed.len())
        .filter(|i| proposed[*i].geometry.is_some())
        .collect();
    let root = remaining
        .iter()
        .position(|i| proposed[*i].primary)
        .unwrap_or(0);
    let mut placed = vec![remaining.remove(root)];
    let was_neighbour = |a: usize, b: usize| {
        let (a, b) = (outputs[a].geometry, outputs[b].geometry);
        a.zip(b).is_some_and(|(a, b)| touches(a, b))
    };
    while !remaining.is_empty() {
        let next = remaining
            .iter()
            .position(|i| placed.iter().any(|j| was_neighbour(*i, *j)))
            .unwrap_or(0);
        let next = remaining.remove(next);
        let neighbours: Vec<_> = placed
            .iter()
            .filter_map(|i| Some((proposed[*i].geometry?, was_neighbour(*i, next))))
            .collect();
        if let Some(geometry) = proposed[next].geometry.as_mut() {
            *geometry = nearest_place(*geometry, &neighbours, limits).ok_or_else(|| {
                Error::Msg("Resolution cannot fit the available framebuffer".into())
            })?;
        }
        placed.push(next);
    }
    move_to_origin(&mut proposed, limits)?;
    validate_connectivity(&proposed, name, target_geometry(&proposed, name))?;
    Ok(proposed)
}

/// Move a screen by the shortest way to where it touches one of `placed` and overlaps none.
///
/// Each placed screen comes with whether the two were neighbours before; touching an old neighbour
/// is always preferred. Returns `None` if every place needs more than the framebuffer `limits`.
fn nearest_place(
    screen: Geometry,
    placed: &[(Geometry, bool)],
    limits: (u32, u32),
) -> Option<Geometry> {
    const NEW_NEIGHBOUR: i64 = 1_000_000;
    let (old_x, old_y, width, height) = screen;
    // Along one axis: the old position, before and after the neighbour, and in line with its
    // start, end and centre.
    let candidates = |old: i32, length: u32, start: i32, extent: u32| {
        let (length, extent) = (length as i32, extent as i32);
        [
            old,
            start - length,
            start + extent,
            start,
            start + extent - length,
            start + (extent - length) / 2,
        ]
    };
    let fits = |place: Geometry| {
        let all = || placed.iter().map(|(other, _)| *other).chain([place]);
        let left = all().map(|g| g.0).min().unwrap_or(0).min(0);
        let top = all().map(|g| g.1).min().unwrap_or(0).min(0);
        all().all(|g| {
            i64::from(g.0) + i64::from(g.2) - i64::from(left) <= i64::from(limits.0)
                && i64::from(g.1) + i64::from(g.3) - i64::from(top) <= i64::from(limits.1)
        })
    };
    let mut best: Option<(i64, Geometry)> = None;
    for (neighbour, before) in placed {
        for x in candidates(old_x, width, neighbour.0, neighbour.2) {
            for y in candidates(old_y, height, neighbour.1, neighbour.3) {
                let place = (x, y, width, height);
                if !touches(*neighbour, place)
                    || placed.iter().any(|(other, _)| intersects(*other, place))
                    || !fits(place)
                {
                    continue;
                }
                let cost = i64::from((x - old_x).abs())
                    + i64::from((y - old_y).abs())
                    + if *before { 0 } else { NEW_NEIGHBOUR };
                // The first of equally near places wins.
                if best.is_none_or(|(least, _)| cost < least) {
                    best = Some((cost, place));
                }
            }
        }
    }
    best.map(|(_, place)| place)
}

/// Where a new screen goes: to the right of the rightmost one, in line with its top.
pub(super) fn added_position(outputs: &[Output]) -> (i32, i32) {
    outputs
        .iter()
        .filter_map(|o| o.geometry)
        .max_by_key(|g| (i64::from(g.0) + i64::from(g.2), std::cmp::Reverse(g.1)))
        .map(|g| (g.0 + g.2 as i32, g.1))
        .unwrap_or((0, 0))
}
