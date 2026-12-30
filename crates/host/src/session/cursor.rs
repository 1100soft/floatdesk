//! Cursor polling, routing through the headset's topology, and compositing.
use super::cursor_map::Router;
use super::shared::{lock, read, CursorMap, CursorSprite, Shared};
use super::transport::send_json;
use crate::core::{CapturedFrame, CursorBackend, CursorSample, MonitorRect};
use crate::platform::x11::{X11Cursor, X11Pointer};
use serde_json::json;
use std::net::UdpSocket;
use std::sync::atomic::Ordering;
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant};

/// Follow the pointer until the host stops: route physical mouse movement between surfaces, and
/// publish the sprite that the captures draw.
pub(super) fn cursor_loop(shared: Arc<Shared>, socket: UdpSocket, pointer: X11Pointer) {
    let mut cursor = match X11Cursor::open(pointer) {
        Ok(cursor) => cursor,
        Err(err) => {
            tracing::error!("cursor: {err}");
            return;
        }
    };
    let mut tracker = CursorTracker::new();
    while !shared.stopping() {
        match cursor.poll() {
            Ok(sample) => {
                let motion = cursor.take_motion();
                tracker.follow(&shared, &socket, &cursor, &sample, motion);
                if update_sprite(&mut lock(&shared.cursor), &sample) {
                    shared.cursor_generation.fetch_add(1, Ordering::Relaxed);
                }
            }
            Err(err) => tracing::debug!("cursor poll: {err}"),
        }
        thread::sleep(Duration::from_millis(2));
    }
}

/// Returns whether the cursor moved or changed shape.
fn update_sprite(sprite: &mut CursorSprite, sample: &CursorSample) -> bool {
    let moved = sprite.root_x != sample.root_x || sprite.root_y != sample.root_y;
    let reshaped = !sample.argb.is_empty();
    sprite.root_x = sample.root_x;
    sprite.root_y = sample.root_y;
    if reshaped {
        sprite.hotspot_x = sample.hotspot_x;
        sprite.hotspot_y = sample.hotspot_y;
        sprite.width = sample.width;
        sprite.height = sample.height;
        sprite.pixels = argb_to_bgra(&sample.argb);
    }
    moved || reshaped
}

/// Follows the physical mouse through the client's cursor map while that map is leased.
/// The OS cursor then mirrors the position on the owning surface.
struct CursorTracker {
    router: Router,
    client_generation: Option<u64>,
    /// OS cursor position at the previous poll.
    last_root: Option<[f64; 2]>,
    /// Last position the router asked for, whether or not the OS cursor had to move.
    last_mirror: Option<(i32, i32)>,
    /// Position the OS cursor was just moved to. The next poll must not read it as a warp.
    pending_mirror: Option<[f64; 2]>,
    /// Lease state at the previous poll, once known.
    map_available: Option<bool>,
    last_owner: Option<String>,
    owner_sent: Instant,
}
impl CursorTracker {
    const OWNER_INTERVAL: Duration = Duration::from_millis(33);
    /// How long after Hand Mouse input the physical mouse stays out of the way.
    const HAND_HOLD: Duration = Duration::from_millis(200);

    fn new() -> Self {
        Self {
            router: Router::default(),
            client_generation: None,
            last_root: None,
            last_mirror: None,
            pending_mirror: None,
            map_available: None,
            last_owner: None,
            owner_sent: Instant::now() - Duration::from_secs(1),
        }
    }

    /// Process one sample of the pointer. `motion` is the raw mouse movement since the last one.
    /// Without a current map from the client the pointer moves as X11 moves it.
    fn follow(
        &mut self,
        shared: &Shared,
        socket: &UdpSocket,
        cursor: &X11Cursor,
        sample: &CursorSample,
        motion: [f64; 2],
    ) {
        let root = [f64::from(sample.root_x), f64::from(sample.root_y)];
        let expected_root = self.pending_mirror.take();
        let generation = read(&shared.client).as_ref().map(|c| c.generation);
        if generation != self.client_generation {
            self.router.reset();
            self.last_mirror = None;
            self.client_generation = generation;
        }
        let map = lock(&shared.cursor_map);
        if self.note_lease(&map) {
            let hand_driven = self.route(shared, &map, cursor, root, expected_root, motion);
            if self.owner_sent.elapsed() >= Self::OWNER_INTERVAL {
                self.publish_owner(shared, socket, &map, root, hand_driven);
                self.owner_sent = Instant::now();
            }
        } else {
            self.last_mirror = None;
            lock(&shared.cursor_claim).take();
            if self.last_root.is_some_and(|old| old != root) {
                self.router.reset();
            } else {
                self.router.inactive(motion);
            }
        }
        self.last_root = Some(root);
    }

    /// Whether the map of the client is still current. Logs when that changes.
    fn note_lease(&mut self, map: &CursorMap) -> bool {
        let available = map.available();
        if self.map_available != Some(available) {
            tracing::info!(
                available,
                map_age_ms = map.received.elapsed().as_millis(),
                surfaces = map.surfaces.len(),
                keys = ?map.surfaces.iter().map(|surface| surface.key.as_str()).collect::<Vec<_>>(),
                "Physical cursor topology lease changed"
            );
            self.map_available = Some(available);
            if !available {
                self.last_owner = None;
            }
        }
        available
    }

    /// Advance the virtual cursor and mirror it to the OS cursor. Returns whether Hand Mouse
    /// is driving instead. `cursor_hand_at` stays locked so that the two cannot interleave.
    fn route(
        &mut self,
        shared: &Shared,
        map: &CursorMap,
        cursor: &X11Cursor,
        root: [f64; 2],
        expected_root: Option<[f64; 2]>,
        motion: [f64; 2],
    ) -> bool {
        let driving = lock(&shared.cursor_hand_at);
        let hand_driven = driving.is_some_and(|at| at.elapsed() < Self::HAND_HOLD);
        let claim = lock(&shared.cursor_claim).take();
        let claimed = claim.is_some_and(|claim| {
            if hand_driven {
                self.router
                    .claim_exact(&map.surfaces, &claim.key, claim.root)
            } else {
                self.router.claim(&map.surfaces, &claim.key, claim.root)
            }
        });
        if hand_driven {
            return true;
        }
        let moving = motion != [0.0, 0.0];
        // Root coordinates can be clamped or moved by the window manager.
        // While a pane owns the cursor, those coordinates are only its mirror.
        if !claimed && !moving && self.last_root.is_some_and(|old| old != root) {
            self.router.observe_root_warp(root, expected_root);
        }
        if !moving && !self.router.has_point() {
            return false;
        }
        let from = self.last_root.unwrap_or(root);
        let Some(target) = self.router.advance(&map.surfaces, from, motion, map.scale) else {
            return false;
        };
        let mirror = (target[0].round() as i32, target[1].round() as i32);
        let position = [f64::from(mirror.0), f64::from(mirror.1)];
        let changed = self.last_mirror != Some(mirror);
        if (changed || claimed || moving || self.last_root != Some(root)) && position != root {
            match cursor.move_to(mirror.0, mirror.1) {
                Ok(()) => self.pending_mirror = Some(position),
                Err(error) => tracing::debug!(%error, "cursor mirror failed"),
            }
        }
        self.last_mirror = Some(mirror);
        false
    }

    /// Tell the client which surface the pointer is on, and where.
    fn publish_owner(
        &mut self,
        shared: &Shared,
        socket: &UdpSocket,
        map: &CursorMap,
        root: [f64; 2],
        hand_driven: bool,
    ) {
        let location = self.router.location(&map.surfaces);
        let owner = location.as_ref().map(|(key, _, _)| key.clone());
        if owner != self.last_owner {
            tracing::info!(
                owner = owner.as_deref().unwrap_or(""),
                root_x = root[0] as i32,
                root_y = root[1] as i32,
                hand_driven,
                "Physical cursor owner changed"
            );
            self.last_owner = owner;
        }
        let value = if let Some((key, uv, source)) = location {
            let point = self.router.virtual_position().unwrap_or(source);
            json!({
                "type": "cursorOwner", "key": key, "u": uv[0], "v": uv[1],
                "x": point[0], "y": point[1], "sourceX": source[0], "sourceY": source[1],
            })
        } else {
            json!({"type": "cursorOwner", "key": ""})
        };
        if let Some(client) = shared.client_address() {
            send_json(socket, &value, client);
        }
    }
}

pub(super) fn paint_cursor_scaled(
    frame: &mut CapturedFrame,
    rect: MonitorRect,
    cursor: &CursorSprite,
) {
    let destination = (0, 0, frame.width, frame.height);
    paint_cursor_scaled_at(frame, rect, cursor, destination);
}
/// Draw the pointer into a frame that shows `rect` of the desktop scaled into `destination`, given
/// as x, y, width and height in the frame.
pub(super) fn paint_cursor_scaled_at(
    frame: &mut CapturedFrame,
    rect: MonitorRect,
    cursor: &CursorSprite,
    destination: (u32, u32, u32, u32),
) {
    let (x, y, width_px, height_px) = destination;
    let clip = (
        x as i32,
        y as i32,
        (x + width_px) as i32,
        (y + height_px) as i32,
    );
    if (width_px, height_px) == (rect.width, rect.height) {
        paint_cursor_clipped(frame, rect.x - x as i32, rect.y - y as i32, cursor, clip);
        return;
    }
    if cursor.width == 0
        || cursor.height == 0
        || cursor.pixels.len() != usize::from(cursor.width) * usize::from(cursor.height) * 4
    {
        return;
    }
    let sx = f64::from(width_px) / f64::from(rect.width);
    let sy = f64::from(height_px) / f64::from(rect.height);
    let width = (f64::from(cursor.width) * sx).ceil().max(1.0) as u16;
    let height = (f64::from(cursor.height) * sy).ceil().max(1.0) as u16;
    let mut pixels = vec![0; usize::from(width) * usize::from(height) * 4];
    for y in 0..height {
        for x in 0..width {
            let source_x = (f64::from(x) / sx).floor().min(f64::from(cursor.width - 1)) as usize;
            let source_y = (f64::from(y) / sy)
                .floor()
                .min(f64::from(cursor.height - 1)) as usize;
            let src = (source_y * usize::from(cursor.width) + source_x) * 4;
            let dst = (usize::from(y) * usize::from(width) + usize::from(x)) * 4;
            pixels[dst..dst + 4].copy_from_slice(&cursor.pixels[src..src + 4]);
        }
    }
    let scaled = CursorSprite {
        root_x: x as i32 + (f64::from(cursor.root_x - rect.x) * sx).round() as i32,
        root_y: y as i32 + (f64::from(cursor.root_y - rect.y) * sy).round() as i32,
        hotspot_x: (f64::from(cursor.hotspot_x) * sx).round() as i16,
        hotspot_y: (f64::from(cursor.hotspot_y) * sy).round() as i16,
        width,
        height,
        pixels,
    };
    paint_cursor_clipped(frame, 0, 0, &scaled, clip);
}

/// Blend the pointer into the frame without scaling. The origin is the root position of the first
/// pixel, and `clip` holds left, top, right and bottom in the frame.
fn paint_cursor_clipped(
    frame: &mut CapturedFrame,
    origin_x: i32,
    origin_y: i32,
    cursor: &CursorSprite,
    clip: (i32, i32, i32, i32),
) {
    let width = cursor.width as i32;
    let height = cursor.height as i32;
    if width <= 0 || height <= 0 {
        return;
    }
    let expected = cursor.width as usize * cursor.height as usize * 4;
    if cursor.pixels.len() < expected {
        return;
    }
    let left = cursor.root_x - i32::from(cursor.hotspot_x) - origin_x;
    let top = cursor.root_y - i32::from(cursor.hotspot_y) - origin_y;
    let frame_w = frame.width as i32;
    let frame_h = frame.height as i32;
    let stride = frame.stride as usize;
    for row in 0..height {
        let dst_y = top + row;
        if dst_y < clip.1.max(0) || dst_y >= clip.3.min(frame_h) {
            continue;
        }
        for col in 0..width {
            let dst_x = left + col;
            if dst_x < clip.0.max(0) || dst_x >= clip.2.min(frame_w) {
                continue;
            }
            let src = ((row as usize * cursor.width as usize) + col as usize) * 4;
            let alpha = cursor.pixels[src + 3] as u32;
            if alpha == 0 {
                continue;
            }
            let dst = dst_y as usize * stride + dst_x as usize * 4;
            if dst + 2 >= frame.bgra.len() {
                continue;
            }
            if alpha == 255 {
                frame.bgra[dst] = cursor.pixels[src];
                frame.bgra[dst + 1] = cursor.pixels[src + 1];
                frame.bgra[dst + 2] = cursor.pixels[src + 2];
            } else {
                for channel in 0..3 {
                    let blended = cursor.pixels[src + channel] as u32 * alpha
                        + frame.bgra[dst + channel] as u32 * (255 - alpha);
                    frame.bgra[dst + channel] = (blended / 255) as u8;
                }
            }
        }
    }
}

fn argb_to_bgra(pixels: &[u32]) -> Vec<u8> {
    let mut out = Vec::with_capacity(pixels.len() * 4);
    for pixel in pixels {
        out.push(*pixel as u8);
        out.push((pixel >> 8) as u8);
        out.push((pixel >> 16) as u8);
        out.push((pixel >> 24) as u8);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn cursor_is_offset_into_its_atlas_tile_and_clipped_at_the_tile_edge() {
        let mut frame = CapturedFrame {
            width: 12,
            height: 8,
            stride: 48,
            bgra: vec![0; 384],
            monotonic_ns: 0,
            damage_generation: 0,
        };
        let rect = MonitorRect {
            index: 0,
            x: 0,
            y: 0,
            width: 8,
            height: 8,
        };
        let cursor = CursorSprite {
            root_x: 6,
            root_y: 4,
            hotspot_x: 0,
            hotspot_y: 0,
            width: 4,
            height: 4,
            pixels: [0, 255, 0, 255].repeat(16),
        };
        paint_cursor_scaled_at(&mut frame, rect, &cursor, (4, 2, 4, 4));
        for y in 0..8 {
            for x in 0..12 {
                assert_eq!(
                    frame.bgra[y * 48 + x * 4 + 1],
                    if x == 7 && (4..6).contains(&y) {
                        255
                    } else {
                        0
                    }
                );
            }
        }
    }
    #[test]
    fn scaled_cursor_tracks_full_desktop_coordinates() {
        let mut frame = CapturedFrame {
            width: 100,
            height: 50,
            stride: 400,
            bgra: vec![0; 20000],
            monotonic_ns: 0,
            damage_generation: 0,
        };
        let rect = MonitorRect {
            index: 0,
            x: 200,
            y: 300,
            width: 200,
            height: 100,
        };
        let cursor = CursorSprite {
            root_x: 300,
            root_y: 350,
            hotspot_x: 0,
            hotspot_y: 0,
            width: 2,
            height: 2,
            pixels: vec![
                0, 255, 0, 255, 0, 255, 0, 255, 0, 255, 0, 255, 0, 255, 0, 255,
            ],
        };
        paint_cursor_scaled(&mut frame, rect, &cursor);
        assert_eq!(
            frame.bgra[25 * 400 + 50 * 4..25 * 400 + 50 * 4 + 3],
            [0, 255, 0]
        );
    }
}
