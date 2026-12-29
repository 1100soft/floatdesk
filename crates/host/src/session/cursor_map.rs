//! View-plane cursor topology. Raw physical motion is independent of root-edge clamping.
use serde::Deserialize;
/// A surface as the viewer sees it. `points` are its corners in the space in which the mouse moves,
/// and `source` is the part of the desktop it shows, as left, top, right and bottom in root pixels.
/// The corners of both run around in the same order. A smaller `depth` is in front.
#[derive(Clone, Debug, Deserialize)]
pub(super) struct Surface {
    #[serde(default)]
    pub key: String,
    pub points: [[f64; 2]; 4],
    pub source: [f64; 4],
    pub depth: f64,
}
impl Surface {
    /// Map a point of the surface to root pixels, or back if `inverse` is set. None if it lies
    /// outside.
    fn map(&self, p: [f64; 2], inverse: bool) -> Option<[f64; 2]> {
        let source = [
            [self.source[0], self.source[1]],
            [self.source[2], self.source[1]],
            [self.source[2], self.source[3]],
            [self.source[0], self.source[3]],
        ];
        let (from, to) = if inverse {
            (&source, &self.points)
        } else {
            (&self.points, &source)
        };
        for [a, b, c] in [[0, 1, 2], [0, 2, 3]] {
            let det = (from[b][1] - from[c][1]) * (from[a][0] - from[c][0])
                + (from[c][0] - from[b][0]) * (from[a][1] - from[c][1]);
            if det.abs() < 1e-12 {
                continue;
            }
            let u = ((from[b][1] - from[c][1]) * (p[0] - from[c][0])
                + (from[c][0] - from[b][0]) * (p[1] - from[c][1]))
                / det;
            let v = ((from[c][1] - from[a][1]) * (p[0] - from[c][0])
                + (from[a][0] - from[c][0]) * (p[1] - from[c][1]))
                / det;
            if u >= -1e-6 && v >= -1e-6 && u + v <= 1.0 + 1e-6 {
                return Some([
                    u * to[a][0] + v * to[b][0] + (1.0 - u - v) * to[c][0],
                    u * to[a][1] + v * to[b][1] + (1.0 - u - v) * to[c][1],
                ]);
            }
        }
        None
    }
    pub fn valid(&self) -> bool {
        self.depth > 0.0
            && self.depth.is_finite()
            && self
                .points
                .iter()
                .flatten()
                .chain(self.source.iter())
                .all(|v| v.is_finite())
            && self.source[2] > self.source[0]
            && self.source[3] > self.source[1]
    }
}
/// The point on any of the surfaces that is nearest to `point`, taking each as an upright
/// rectangle.
fn nearest_point<'a>(
    surfaces: impl Iterator<Item = &'a Surface>,
    point: [f64; 2],
) -> Option<[f64; 2]> {
    surfaces
        .map(|surface| {
            let candidate = [0, 1].map(|axis| {
                let first = surface.points[0][axis];
                let last = surface.points[2][axis];
                point[axis].clamp(first.min(last), first.max(last))
            });
            let distance = (candidate[0] - point[0]).powi(2) + (candidate[1] - point[1]).powi(2);
            (distance, candidate)
        })
        .min_by(|a, b| a.0.total_cmp(&b.0))
        .map(|(_, point)| point)
}

fn overlaps(a: &Surface, b: &Surface) -> [f64; 2] {
    [0, 1].map(|axis| {
        a.points[2][axis].min(b.points[2][axis]) - a.points[0][axis].max(b.points[0][axis])
    })
}

fn shares_edge(a: &Surface, b: &Surface) -> bool {
    let [x, y] = overlaps(a, b);
    x >= 0.0 && y >= 0.0 && (x > 0.0 || y > 0.0)
}

/// Clip the motion segment against each rectangle, then traverse only through
/// intersections with a shared edge or area. A single shared corner is a wall.
fn sweep(
    surfaces: &[Surface],
    start: [f64; 2],
    travel: [f64; 2],
    owner: Option<&str>,
) -> ([f64; 2], Vec<bool>) {
    /// Which part of the way from `start` along `travel` lies on the surface, as fractions of it.
    fn interval(surface: &Surface, start: [f64; 2], travel: [f64; 2]) -> Option<(f64, f64)> {
        let mut enter: f64 = 0.0;
        let mut exit: f64 = 1.0;
        for axis in 0..2 {
            let low = surface.points[0][axis];
            let high = surface.points[2][axis];
            if travel[axis] == 0.0 {
                if start[axis] < low || start[axis] > high {
                    return None;
                }
            } else {
                let a = (low - start[axis]) / travel[axis];
                let b = (high - start[axis]) / travel[axis];
                enter = enter.max(a.min(b));
                exit = exit.min(a.max(b));
            }
        }
        (enter <= exit).then_some((enter, exit))
    }

    let intervals: Vec<_> = surfaces
        .iter()
        .map(|s| interval(s, start, travel))
        .collect();
    let seed = surfaces
        .iter()
        .enumerate()
        .filter(|(i, _)| intervals[*i].is_some_and(|(enter, _)| enter == 0.0))
        .min_by(|(_, a), (_, b)| {
            (Some(a.key.as_str()) != owner)
                .cmp(&(Some(b.key.as_str()) != owner))
                .then_with(|| a.depth.total_cmp(&b.depth))
        });
    let mut arrival = vec![f64::INFINITY; surfaces.len()];
    let mut pending = Vec::new();
    if let Some((i, _)) = seed {
        arrival[i] = 0.0;
        pending.push(i);
    }
    let mut end: f64 = 0.0;
    let mut last = seed.map(|(i, _)| i);
    while let Some(i) = pending.pop() {
        let (_, exit) = intervals[i].unwrap();
        if exit > end {
            end = exit;
            last = Some(i);
        }
        for (j, bounds) in intervals.iter().enumerate() {
            let Some((enter, next_exit)) = *bounds else {
                continue;
            };
            // A rectangle touched at one point cannot serve as a bridge.
            if enter == next_exit {
                continue;
            }
            let crossing = enter.max(arrival[i]);
            if crossing < arrival[j]
                && crossing <= exit
                && crossing <= next_exit
                && shares_edge(&surfaces[i], &surfaces[j])
            {
                arrival[j] = crossing;
                pending.push(j);
            }
        }
    }
    let mut point = [start[0] + travel[0] * end, start[1] + travel[1] * end];
    if let Some(i) = last {
        for (axis, value) in point.iter_mut().enumerate() {
            *value = value.clamp(surfaces[i].points[0][axis], surfaces[i].points[2][axis]);
        }
    }
    let reached = arrival
        .into_iter()
        .zip(intervals)
        .map(|(at, bounds)| at <= end && bounds.is_some_and(|(_, exit)| exit >= end))
        .collect();
    (point, reached)
}

/// Cross only the gap directly opposite the exit face. Keep the perpendicular
/// coordinate at the impact point and land on the first facing rectangle.
fn cross_gap(
    surfaces: &[Surface],
    reached: &[bool],
    impact: [f64; 2],
    intended: [f64; 2],
    travel: [f64; 2],
) -> Option<[f64; 2]> {
    let mut axes = (0..2).filter(|&axis| {
        let other = 1 - axis;
        travel[axis] != 0.0
            && (intended[axis] - impact[axis]) * travel[axis] > 0.0
            && surfaces.iter().zip(reached).any(|(surface, &reached)| {
                let [low, _, high, _] = surface.points;
                let edge = if travel[axis] > 0.0 {
                    high[axis]
                } else {
                    low[axis]
                };
                reached
                    && impact[axis] == edge
                    && impact[other] > low[other]
                    && impact[other] < high[other]
            })
    });
    let axis = axes.next()?;
    if axes.next().is_some() {
        return None;
    }
    let other = 1 - axis;
    let direction = travel[axis].signum();
    let edge = surfaces
        .iter()
        .filter_map(|surface| {
            let [low, _, high, _] = surface.points;
            if impact[other] <= low[other] || impact[other] >= high[other] {
                return None;
            }
            let edge = if direction > 0.0 {
                low[axis]
            } else {
                high[axis]
            };
            let gap = (edge - impact[axis]) * direction;
            (gap > 0.0).then_some((gap, edge))
        })
        .min_by(|a, b| a.0.total_cmp(&b.0))?
        .1;
    let mut landing = impact;
    landing[axis] = edge;
    Some(landing)
}

/// Moves the pointer across surfaces that overlap or have gaps between them, which X11 cannot
/// represent. `point` is its place in the space of the surfaces and `owner` the key of the surface
/// that it is on.
#[derive(Default)]
pub(super) struct Router {
    point: Option<[f64; 2]>,
    owner: Option<String>,
}
impl Router {
    /// Move by `delta`, a raw mouse movement, and return the root position for the X11 pointer.
    /// `root` is where that pointer is now and serves to find a first point. `scale` converts the
    /// movement to the space of the surfaces. None leaves the X11 pointer alone.
    pub fn advance(
        &mut self,
        surfaces: &[Surface],
        root: [f64; 2],
        delta: [f64; 2],
        scale: [f64; 2],
    ) -> Option<[f64; 2]> {
        if surfaces.is_empty() {
            self.point = None;
            return None;
        }
        if self
            .owner
            .as_ref()
            .is_some_and(|key| !surfaces.iter().any(|s| &s.key == key))
        {
            // A pane can disappear temporarily while its capture restarts.
            // Preserve its logical point until the physical mouse moves again.
            if delta == [0.0, 0.0] {
                return None;
            }
            self.owner = None;
            if let Some(point) = self.point {
                self.point = nearest_point(surfaces.iter(), point);
            }
        }
        let mut point = self.point.or_else(|| {
            surfaces
                .iter()
                .filter_map(|s| s.map(root, true).map(|p| (s.depth, p)))
                .max_by(|a, b| a.0.total_cmp(&b.0))
                .map(|(_, p)| p)
        })?;
        // Content can change the bounds of the owning pane. Clamp within that
        // same space instead of reinterpreting the mirrored OS cursor as input.
        if let Some(key) = self.owner.as_ref() {
            let owned: Vec<_> = surfaces.iter().filter(|s| &s.key == key).collect();
            if !owned.is_empty() && !owned.iter().any(|s| s.map(point, false).is_some()) {
                if let Some(p) = nearest_point(owned.into_iter(), point) {
                    point = p;
                    self.point = Some(p);
                }
            }
        }
        if delta == [0.0, 0.0] {
            if let Some(key) = self.owner.as_deref().filter(|key| *key != "desktop") {
                return surfaces
                    .iter()
                    .filter(|s| s.key == key)
                    .find_map(|s| s.map(point, false));
            }
        }
        let travel = [delta[0] * scale[0], delta[1] * scale[1]];
        let intended = [point[0] + travel[0], point[1] + travel[1]];
        let (end, mut reachable) = sweep(surfaces, point, travel, self.owner.as_deref());
        point = end;
        if let Some(landing) = cross_gap(surfaces, &reachable, end, intended, travel) {
            point = landing;
            for (surface, reached) in surfaces.iter().zip(&mut reachable) {
                *reached = (0..2).all(|axis| {
                    point[axis] >= surface.points[0][axis] && point[axis] <= surface.points[2][axis]
                });
            }
        }
        let (surface, target) = surfaces
            .iter()
            .zip(reachable.iter().copied())
            .filter(|(surface, reached)| {
                // Even when motion ends exactly at the leading edge of a foreground
                // panel, its shadow owns the point. A corner-only contact is still a wall.
                *reached
                    || surfaces.iter().zip(&reachable).any(|(back, reached)| {
                        *reached && overlaps(surface, back).iter().all(|size| *size > 0.0)
                    })
            })
            .filter_map(|(surface, _)| surface.map(point, false).map(|target| (surface, target)))
            .min_by(|a, b| a.0.depth.total_cmp(&b.0.depth))?;
        self.point = Some(point);
        self.owner = Some(surface.key.clone());
        Some(target)
    }
    /// Like [`Self::claim`], but `key` becomes the owner even if another surface covers it.
    pub fn claim_exact(&mut self, surfaces: &[Surface], key: &str, root: [f64; 2]) -> bool {
        if let Some(point) = surfaces
            .iter()
            .filter(|surface| surface.key == key)
            .find_map(|surface| surface.map(root, true))
        {
            self.point = Some(point);
            self.owner = Some(key.to_owned());
            true
        } else {
            false
        }
    }

    /// Put the pointer at the root position `root` as the surface `key` shows it. The frontmost
    /// surface there becomes the owner. False if the surface does not show the position.
    pub fn claim(&mut self, surfaces: &[Surface], key: &str, root: [f64; 2]) -> bool {
        if let Some(point) = surfaces
            .iter()
            .filter(|s| s.key == key)
            .find_map(|s| s.map(root, true))
        {
            self.point = Some(point);
            self.owner = surfaces
                .iter()
                .filter(|surface| surface.map(point, false).is_some())
                .min_by(|a, b| a.depth.total_cmp(&b.depth))
                .map(|surface| surface.key.clone());
            true
        } else {
            false
        }
    }
    pub fn location(&self, surfaces: &[Surface]) -> Option<(String, [f64; 2], [f64; 2])> {
        let point = self.point?;
        let key = self.owner.as_ref()?;
        let surface = surfaces
            .iter()
            .find(|s| &s.key == key && s.map(point, false).is_some())?;
        let root = surface.map(point, false)?;
        Some((
            key.clone(),
            [
                (root[0] - surface.source[0]) / (surface.source[2] - surface.source[0]),
                (root[1] - surface.source[1]) / (surface.source[3] - surface.source[1]),
            ],
            root,
        ))
    }
    pub fn observe_root_warp(&mut self, root: [f64; 2], expected: Option<[f64; 2]>) {
        if self.owner.as_deref() == Some("desktop") && expected != Some(root) {
            self.reset();
        }
    }

    pub fn inactive(&mut self, motion: [f64; 2]) {
        // A sleeping viewer does not move the virtual cursor. Real desktop use
        // while XR is inactive deliberately relinquishes the old virtual owner.
        if motion != [0.0, 0.0] {
            self.reset()
        }
    }
    pub fn virtual_position(&self) -> Option<[f64; 2]> {
        self.point
    }
    pub fn has_point(&self) -> bool {
        self.point.is_some()
    }
    pub fn reset(&mut self) {
        self.owner = None;
        self.point = None;
    }
}
#[cfg(test)]
mod tests;
