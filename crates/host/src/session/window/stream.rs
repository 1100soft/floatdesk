//! Capture and encoding for one magnifier connection.
//!
//! A frame is an atlas: the owner window plus its attached companion windows, placed where
//! they are on the desktop. The header maps the atlas back to root pixels.
use super::Reply;
use crate::core::{CapturedFrame, EncodeBackend, EncoderConfig, MonitorRect};
use crate::error::{Error, Result};
use crate::media::GstEncoder;
use crate::platform::x11::windows::{self, FocusWindow};
use crate::platform::x11::{X11Capture, X11Link};
use crate::session::cursor::paint_cursor_scaled_at;
use crate::session::shared::{lock, Shared};
use serde_json::{json, Value};
use std::collections::hash_map::Entry;
use std::collections::HashMap;
use std::sync::atomic::Ordering;
use std::thread;
use std::time::{Duration, Instant};
use x11rb::connection::Connection as _;
use x11rb::protocol::xproto::{ChangeWindowAttributesAux, ConnectionExt as _, EventMask, MapState};
use x11rb::protocol::Event;

/// X, y, width and height in root pixels.
type Bounds = (i32, i32, u32, u32);

const MAX_FRAME: usize = 8 * 1024 * 1024;
/// Frames sent in full after a restart or pause, so that the client's decoder has output.
const PRIMING_FRAMES: u8 = 3;
/// A companion capture supplies its named pixmap only; its own output size is unused.
const COMPANION_OUTPUT: u16 = 32;

/// Keep window-stream bits per pixel from collapsing when a snapped window grows.
/// A 9-tile ~854×534 frame is the reference; larger coded frames scale up from the
/// live session bitrate and never drop below that base.
fn window_stream_bitrate(session_bps: u32, width: u32, height: u32) -> u32 {
    const REF_PIXELS: u64 = 854 * 534;
    let base = session_bps.clamp(4_000_000, 20_000_000);
    let pixels = u64::from(width).saturating_mul(u64::from(height)).max(1);
    let scaled = u64::from(base).saturating_mul(pixels) / REF_PIXELS;
    scaled.clamp(u64::from(base), 40_000_000) as u32
}

fn local_rect(x: i32, y: i32, width: u32, height: u32) -> MonitorRect {
    MonitorRect {
        index: 0,
        x,
        y,
        width,
        height,
    }
}

fn long_ago() -> Instant {
    Instant::now() - Duration::from_secs(1)
}

/// Placement of root pixels in the coded atlas.
#[derive(Clone, Copy)]
struct Atlas {
    source: Bounds,
    coded: (u16, u16),
}
impl Atlas {
    /// Atlas pixels covered by a root rectangle. Never empty.
    fn place(&self, (x, y, width, height): Bounds) -> (u16, u16, u16, u16) {
        let (source_x, source_y, source_width, source_height) = self.source;
        let (w, h) = self.coded;
        // Float to integer casts saturate, so a position left of the atlas becomes 0.
        let scale = |offset: f64, coded: u16, extent: u32| {
            (offset * f64::from(coded) / f64::from(extent)).round() as u16
        };
        let left = f64::from(x - source_x);
        let top = f64::from(y - source_y);
        let x0 = scale(left, w, source_width).min(w - 1);
        let y0 = scale(top, h, source_height).min(h - 1);
        let x1 = scale(left + f64::from(width), w, source_width).min(w);
        let y1 = scale(top + f64::from(height), h, source_height).min(h);
        (x0, y0, (x1 - x0).max(1), (y1 - y0).max(1))
    }
}

/// The window a request resolved to.
struct Target {
    window: FocusWindow,
    /// A shell window such as a taskbar preview, which can unmap and return at any time.
    shell_preview: bool,
}

/// What the capture and encoder must match for the next frame.
struct CapturePlan {
    window: u32,
    root_capture: bool,
    /// The window's pixmap was replaced, so the capture must reopen.
    remapped: bool,
    fps: u32,
    owner: Bounds,
    source: Bounds,
    /// Coded size to use if the capture reopens.
    fitted: (u16, u16),
}

/// A capture and encoder pair. Both are replaced together.
struct ActiveCapture {
    // Declared first, so the encoder stops before its capture closes.
    encoder: GstEncoder,
    capture: X11Capture,
    window: u32,
    root_capture: bool,
    /// Atlas source size when the capture opened.
    source_size: (u32, u32),
    owner_size: (u16, u16),
    coded: (u16, u16),
    encoder_generation: u64,
    bitrate: u32,
}

/// The last resolution of a window that the catalogue does not list, such as a menu.
struct CompanionLookup {
    id: u32,
    at: Instant,
    /// The owner it was found under, and the window.
    found: Option<(u32, FocusWindow)>,
}

/// Captures and encodes one window with its menus and dialogs, for one connection.
pub(super) struct WindowStream<'a> {
    shared: &'a Shared,
    encoder_name: &'a str,
    max_fps: u32,
    link: X11Link,
    companion: CompanionLookup,
    /// Shell preview whose map state this connection watches.
    watched_preview: u32,
    popups: Vec<FocusWindow>,
    popups_at: Instant,
    /// By window ID and size, because a resized window needs a new pixmap.
    popup_captures: HashMap<(u32, u32, u32), X11Capture>,
    /// Desktop behind the popups, opened once a window has any.
    popup_background: Option<X11Capture>,
    occluders: Vec<[i32; 4]>,
    occluders_at: Instant,
    active: Option<ActiveCapture>,
    /// Pixels and header of the last frame, kept only for clients that skip identical ones.
    last_sent: Option<(Vec<u8>, Value)>,
    priming: u8,
    /// A changed frame can remain queued in the client's decoder until another follows it.
    pending_tail: bool,
    frames: u64,
    last_frame_at: Instant,
}

impl<'a> WindowStream<'a> {
    pub fn open(shared: &'a Shared, encoder_name: &'a str, max_fps: u32) -> Result<Self> {
        Ok(Self {
            shared,
            encoder_name,
            max_fps,
            link: X11Link::open()?,
            companion: CompanionLookup {
                id: 0,
                at: long_ago(),
                found: None,
            },
            watched_preview: 0,
            popups: Vec::new(),
            popups_at: long_ago(),
            popup_captures: HashMap::new(),
            popup_background: None,
            occluders: Vec::new(),
            occluders_at: long_ago(),
            active: None,
            last_sent: None,
            priming: 0,
            pending_tail: false,
            frames: 0,
            last_frame_at: long_ago(),
        })
    }

    pub fn pause(&mut self) {
        self.last_sent = None;
        self.priming = PRIMING_FRAMES;
    }

    /// Capture the window now. An error ends the connection, and the client reconnects.
    pub fn next_frame(&mut self, id: u32, request: &Value) -> Result<Reply> {
        let target = self.resolve(id)?;
        let owner = self.owner_bounds(id, &target.window)?;
        let remapped = target.shell_preview && self.poll_preview(id)?;
        let root_capture = request["rootCapture"].as_bool().unwrap_or(false);
        self.refresh_popups(id, owner, root_capture || target.shell_preview);
        let attached: Vec<_> = self
            .popups
            .iter()
            .filter(|p| !p.detached)
            .cloned()
            .collect();
        let source = windows::capture_bounds(owner, &attached);
        let fps = self.pace(request);
        self.prepare_capture(&CapturePlan {
            window: id,
            root_capture,
            remapped,
            fps,
            owner,
            source,
            fitted: coded_size(request, (source.2, source.3)),
        })?;
        let Some(active) = &self.active else {
            return Err(Error::Msg("Window capture is not running".into()));
        };
        let atlas = Atlas {
            source,
            coded: active.coded,
        };
        let mut image = if root_capture {
            let (w, h) = atlas.coded;
            let source = local_rect(source.0, source.1, source.2, source.3);
            active.capture.atlas_padded(&[(source, 0, 0, w, h)], 0)?
        } else {
            self.open_popup_captures(&attached)?;
            let owner_part = self.owner_part(id, &target.window, owner)?;
            match self.compose(owner, owner_part, &attached, atlas) {
                Ok(image) => image,
                Err(error) if !attached.is_empty() => {
                    // A child can be destroyed between the catalogue and the
                    // composite request. Keep the owner stream alive and rebuild
                    // the child captures on the next frame.
                    tracing::debug!(%error, id, "Retrying companion window capture");
                    self.popup_captures.clear();
                    self.popup_background = None;
                    return Ok(Reply::Unchanged);
                }
                Err(error) => return Err(error),
            }
        };
        let regions = if root_capture {
            vec![source]
        } else {
            let popups = attached.iter().rev();
            popups
                .map(|p| (p.x, p.y, p.width, p.height))
                .chain([owner])
                .collect()
        };
        self.paint_cursor(&mut image, &regions, root_capture, atlas);
        let header = self.header(id, owner, atlas);
        self.encode(
            image,
            header,
            request["skipIdentical"].as_bool() == Some(true),
        )
    }

    fn resolve(&mut self, id: u32) -> Result<Target> {
        let (_, windows) = windows::observed_catalogue();
        let system = windows::observed_system_catalogue();
        let shell_preview = system.iter().any(|w| w.id == id && !w.panel);
        let catalogued = windows.iter().chain(&system).find(|w| w.id == id).cloned();
        let window = match catalogued {
            Some(window) => Some(window),
            None => self.resolve_companion(id, windows, system),
        };
        Ok(Target {
            window: window.ok_or_else(|| Error::Msg("Window is no longer visible".into()))?,
            shell_preview,
        })
    }

    /// Find an uncatalogued window under its owner, trying the previous owner first.
    fn resolve_companion(
        &mut self,
        id: u32,
        mut owners: Vec<FocusWindow>,
        system: Vec<FocusWindow>,
    ) -> Option<FocusWindow> {
        const RECHECK: Duration = Duration::from_millis(100);
        if self.companion.id != id || self.companion.at.elapsed() >= RECHECK {
            owners.extend(system);
            let previous = self
                .companion
                .found
                .as_ref()
                .map(|(owner, popup)| (*owner, popup.id));
            let preferred = previous.map(|(owner, _)| owner);
            let mut found = windows::owned_popup(&self.link, id, &owners, preferred);
            if found.is_none() && preferred.is_some() {
                found = windows::owned_popup(&self.link, id, &owners, None);
            }
            if let Some((_, popup)) = &found {
                if previous.map(|(_, id)| id) != Some(popup.id) {
                    tracing::info!(id, parent = ?popup.transient_for, "Resolved uncatalogued companion stream");
                }
            }
            self.companion = CompanionLookup {
                id,
                at: Instant::now(),
                found,
            };
        }
        self.companion
            .found
            .as_ref()
            .map(|(_, popup)| popup.clone())
    }

    fn owner_bounds(&self, id: u32, window: &FocusWindow) -> Result<Bounds> {
        if window.panel {
            return Ok((window.x, window.y, window.width, window.height));
        }
        let frame = windows::window_frame_bounds(&self.link, id)?;
        Ok((frame.x, frame.y, frame.width, frame.height))
    }

    /// Returns whether a shell preview was unmapped or remapped, which replaces its pixmap.
    fn poll_preview(&mut self, id: u32) -> Result<bool> {
        let conn = &self.link.conn;
        if self.watched_preview != id {
            conn.change_window_attributes(
                id,
                &ChangeWindowAttributesAux::new().event_mask(EventMask::STRUCTURE_NOTIFY),
            )?
            .check()?;
            self.watched_preview = id;
        }
        let mut remapped = false;
        while let Some(event) = conn.poll_for_event()? {
            remapped |= match event {
                Event::MapNotify(event) => event.window == id,
                Event::UnmapNotify(event) => event.window == id,
                _ => false,
            };
        }
        let attributes = conn.get_window_attributes(id)?.reply()?;
        if attributes.map_state != MapState::VIEWABLE {
            return Err(Error::Msg("Shell preview closed".into()));
        }
        Ok(remapped)
    }

    /// Update the menus and dialogs of window `id`. With `alone` it is shown without them.
    fn refresh_popups(&mut self, id: u32, owner: Bounds, alone: bool) {
        const REFRESH: Duration = Duration::from_millis(80);
        if alone {
            self.popups.clear();
            return;
        }
        let current = self.active.as_ref().map(|active| active.window);
        if current != Some(id) || self.popups_at.elapsed() >= REFRESH {
            if current != Some(id) {
                self.popups.clear();
            }
            match windows::window_popups(&self.link, id) {
                Ok(next) => {
                    if next != self.popups {
                        let stack: Vec<_> = next
                            .iter()
                            .map(|p| (p.id, p.transient_for, p.x, p.y, p.width, p.height))
                            .collect();
                        tracing::info!(owner = id, ?stack, "Updated X11 companion stack");
                    }
                    self.popups = next;
                }
                Err(error) => tracing::debug!(%error, id, "Could not list companion windows"),
            }
            self.popups_at = Instant::now();
        }
        windows::detach_far_popups(id, owner, &mut self.popups);
    }

    /// Wait for the requested frame interval and return the frame rate it came from.
    fn pace(&mut self, request: &Value) -> u32 {
        let limit = u64::from(self.max_fps.clamp(5, 60));
        let fps = request["fps"].as_u64().unwrap_or(30).clamp(5, limit) as u32;
        let interval = Duration::from_secs_f64(1.0 / f64::from(fps));
        if let Some(wait) = interval.checked_sub(self.last_frame_at.elapsed()) {
            thread::sleep(wait)
        }
        self.last_frame_at = Instant::now();
        fps
    }

    /// Reopen the capture and encoder if the window, its size or the encoder settings changed.
    fn prepare_capture(&mut self, plan: &CapturePlan) -> Result<()> {
        let &CapturePlan {
            window: id,
            root_capture,
            owner,
            source,
            ..
        } = plan;
        let source_size = (source.2, source.3);
        let owner_size = (owner.2 as u16, owner.3 as u16);
        // The client crops from per-frame source coordinates. Changes
        // to atlas bounds do not require replacing its codec or EGL input.
        let kept = self.active.as_ref().filter(|active| {
            !plan.remapped
                && active.root_capture == root_capture
                && active.window == id
                && active.owner_size == owner_size
                && (!root_capture || active.source_size == source_size)
        });
        let (w, h) = kept.map_or(plan.fitted, |kept| kept.coded);
        let encoder_generation = self.shared.encoder.generation();
        let bitrate = window_stream_bitrate(
            self.shared.encoder.bitrate.load(Ordering::Relaxed),
            u32::from(w),
            u32::from(h),
        );
        if kept.is_some_and(|kept| {
            kept.encoder_generation == encoder_generation && kept.bitrate == bitrate
        }) {
            return Ok(());
        }
        self.last_sent = None;
        self.priming = PRIMING_FRAMES;
        // Release the old hardware encoder and pixmaps before opening their replacements.
        self.active = None;
        self.popup_captures.clear();
        let capture = if root_capture {
            X11Capture::workspace(local_rect(source.0, source.1, source.2, source.3), w, h)?
        } else {
            X11Capture::window(id, w, h)?
        };
        let config = EncoderConfig {
            width: w.into(),
            height: h.into(),
            fps: plan.fps,
            bitrate_bps: bitrate,
        };
        let encoder = GstEncoder::open_scaled_quality(
            self.encoder_name,
            config,
            (config.width, config.height),
            self.shared.encoder.quality.load(Ordering::Relaxed),
        )?;
        self.active = Some(ActiveCapture {
            encoder,
            capture,
            window: id,
            root_capture,
            source_size,
            owner_size,
            coded: (w, h),
            encoder_generation,
            bitrate,
        });
        tracing::info!(
            id,
            w,
            h,
            live_bitrate = bitrate,
            "Window stream encoder restarted"
        );
        Ok(())
    }

    /// The part of the owner's pixmap to show. A panel's catalogued bounds can be inset.
    fn owner_part(&self, id: u32, window: &FocusWindow, owner: Bounds) -> Result<MonitorRect> {
        if !window.panel {
            return Ok(local_rect(0, 0, owner.2, owner.3));
        }
        let origin = self
            .link
            .conn
            .translate_coordinates(id, self.link.root, 0, 0)?
            .reply()?;
        Ok(local_rect(
            owner.0 - i32::from(origin.dst_x),
            owner.1 - i32::from(origin.dst_y),
            owner.2,
            owner.3,
        ))
    }

    /// Composite the owner and its attached companions on the X server.
    fn compose(
        &self,
        owner: Bounds,
        owner_part: MonitorRect,
        attached: &[FocusWindow],
        atlas: Atlas,
    ) -> Result<CapturedFrame> {
        let Some(active) = &self.active else {
            return Err(Error::Msg("Window capture is not running".into()));
        };
        let mut layers = Vec::new();
        if let Some(background) = self
            .popup_background
            .as_ref()
            .filter(|_| !attached.is_empty())
        {
            let (x, y, width, height) = atlas.source;
            let (w, h) = atlas.coded;
            layers.push((background, local_rect(x, y, width, height), 0, 0, w, h));
        }
        let (x, y, w, h) = atlas.place(owner);
        layers.push((&active.capture, owner_part, x, y, w, h));
        for popup in attached {
            let key = (popup.id, popup.width, popup.height);
            if let Some(capture) = self.popup_captures.get(&key) {
                let (x, y, w, h) = atlas.place((popup.x, popup.y, popup.width, popup.height));
                let whole = local_rect(0, 0, popup.width, popup.height);
                layers.push((capture, whole, x, y, w, h));
            }
        }
        active.capture.atlas_layers(&layers, 0)
    }

    /// Keep one capture for each attached popup and close the others. A popup that cannot be
    /// captured yet is tried again with the next frame.
    fn open_popup_captures(&mut self, attached: &[FocusWindow]) -> Result<()> {
        self.popup_captures
            .retain(|key, _| attached.iter().any(|p| (p.id, p.width, p.height) == *key));
        for popup in attached {
            let key = (popup.id, popup.width, popup.height);
            if let Entry::Vacant(slot) = self.popup_captures.entry(key) {
                match X11Capture::window(popup.id, COMPANION_OUTPUT, COMPANION_OUTPUT) {
                    Ok(capture) => {
                        slot.insert(capture);
                    }
                    Err(error) => {
                        tracing::debug!(%error, id = popup.id, "Companion window is not capturable yet")
                    }
                }
            }
        }
        // Fill only the extra popup canvas with the current desktop,
        // then overlay unobscured owner/menu pixmaps. This prevents
        // black margins from erasing the shared in-place desktop patch.
        if !attached.is_empty() && self.popup_background.is_none() {
            let size = u32::from(COMPANION_OUTPUT);
            self.popup_background = Some(X11Capture::workspace(
                local_rect(0, 0, size, size),
                COMPANION_OUTPUT,
                COMPANION_OUTPUT,
            )?);
        }
        Ok(())
    }

    /// Paint the cursor into the first region that contains it. `regions` is front to back.
    fn paint_cursor(
        &self,
        image: &mut CapturedFrame,
        regions: &[Bounds],
        root_capture: bool,
        atlas: Atlas,
    ) {
        let cursor = lock(&self.shared.cursor);
        let contains = |&(x, y, width, height): &Bounds| {
            cursor.root_x >= x
                && cursor.root_y >= y
                && i64::from(cursor.root_x) - i64::from(x) < i64::from(width)
                && i64::from(cursor.root_y) - i64::from(y) < i64::from(height)
        };
        // A root capture also shows a cursor that only overlaps its edge.
        let region = regions.iter().find(|r| root_capture || contains(r));
        if let Some(&region) = region {
            let (px, py, pw, ph) = atlas.place(region);
            let (x, y, width, height) = region;
            paint_cursor_scaled_at(
                image,
                local_rect(x, y, width, height),
                &cursor,
                (px.into(), py.into(), pw.into(), ph.into()),
            );
        }
    }

    /// Describe the frame for the client: where the window, its popups and the parts covered by
    /// other windows are. Positions are in root pixels.
    fn header(&mut self, id: u32, owner: Bounds, atlas: Atlas) -> Value {
        const REFRESH: Duration = Duration::from_millis(100);
        if self.occluders_at.elapsed() >= REFRESH {
            self.occluders = windows::occluders(&self.link, id).unwrap_or_default();
            self.occluders_at = Instant::now();
        }
        let source = atlas.source;
        json!({
            "type": "window-h264-v1",
            "windowId": id,
            "width": atlas.coded.0,
            "height": atlas.coded.1,
            "occluders": self.occluders,
            "ownerX": owner.0,
            "ownerY": owner.1,
            "ownerWidth": owner.2,
            "ownerHeight": owner.3,
            "popups": self.popups,
            "sourceX": source.0,
            "sourceY": source.1,
            "sourceWidth": source.2,
            "sourceHeight": source.3,
        })
    }

    /// Encode the frame. With `skip_identical` a frame equal to the last one is not sent again.
    fn encode(
        &mut self,
        image: CapturedFrame,
        mut header: Value,
        skip_identical: bool,
    ) -> Result<Reply> {
        // Compare the exact capture and mapping. A static surface can keep its
        // last buffer, including at full resolution and with all overlays.
        let identical = self
            .last_sent
            .as_ref()
            .is_some_and(|(pixels, sent)| pixels == &image.bgra && sent == &header);
        if self.priming == 0 && skip_identical && identical && !self.pending_tail {
            return Ok(Reply::Unchanged);
        }
        let Some(active) = &mut self.active else {
            return Err(Error::Msg("Window capture is not running".into()));
        };
        active.encoder.submit(&image)?;
        let encoded = active
            .encoder
            .pull_wait(500_000_000)?
            .ok_or_else(|| Error::Msg("Window encode timeout".into()))?;
        if encoded.bytes.len() > MAX_FRAME {
            return Err(Error::Msg("Window frame too large".into()));
        }
        if skip_identical {
            self.pending_tail = !identical;
            self.last_sent = Some((image.bgra, header.clone()));
        } else {
            self.last_sent = None;
        }
        self.priming = self.priming.saturating_sub(1);
        self.frames += 1;
        header["frame"] = self.frames.into();
        header["bytes"] = encoded.bytes.len().into();
        Ok(Reply::Frame {
            header,
            h264: encoded.bytes,
        })
    }
}

/// Fit the source into the requested limits. H.264 needs even dimensions.
fn coded_size(request: &Value, (width, height): (u32, u32)) -> (u16, u16) {
    let (width, height) = (f64::from(width), f64::from(height));
    let dimension = request["maxDimension"]
        .as_u64()
        .unwrap_or(2048)
        .clamp(128, 2048) as f64;
    let pixels = request["maxPixels"]
        .as_u64()
        .unwrap_or(2_097_152)
        .clamp(16_384, 2_097_152) as f64;
    let scale = 1f64
        .min(dimension / width)
        .min(dimension / height)
        .min((pixels / (width * height)).sqrt());
    let even = |extent: f64| ((extent * scale) as u32 / 2 * 2).max(128) as u16;
    (even(width), even(height))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn larger_snapped_windows_keep_the_nine_tile_bit_budget() {
        let nine = window_stream_bitrate(12_000_000, 854, 534);
        let four = window_stream_bitrate(12_000_000, 1280, 828);
        assert_eq!(nine, 12_000_000);
        assert!(four > nine);
        let nine_bpp = f64::from(nine) / (854.0 * 534.0);
        let four_bpp = f64::from(four) / (1280.0 * 828.0);
        assert!((four_bpp - nine_bpp).abs() / nine_bpp < 0.02);
        assert_eq!(window_stream_bitrate(12_000_000, 640, 400), 12_000_000);
        assert_eq!(window_stream_bitrate(2_000_000, 854, 534), 4_000_000);
        assert_eq!(window_stream_bitrate(80_000_000, 854, 534), 20_000_000);
    }

    #[test]
    fn coded_sizes_are_even_and_respect_both_limits() {
        assert_eq!(coded_size(&json!({}), (801, 601)), (800, 600));
        assert_eq!(coded_size(&json!({}), (4096, 1024)), (2048, 512));
        assert_eq!(
            coded_size(&json!({"maxPixels": 250_000}), (1000, 1000)),
            (500, 500)
        );
        assert_eq!(
            coded_size(&json!({"maxDimension": 1}), (900, 90)),
            (128, 128)
        );
    }

    #[test]
    fn atlas_places_companions_at_their_desktop_position() {
        let atlas = Atlas {
            source: (-100, 50, 800, 400),
            coded: (400, 200),
        };
        assert_eq!(atlas.place(atlas.source), (0, 0, 400, 200));
        assert_eq!(atlas.place((100, 150, 200, 100)), (100, 50, 100, 50));
        // Outside the atlas and smaller than a pixel both still cover one pixel.
        assert_eq!(atlas.place((-500, 50, 10, 10)), (0, 0, 1, 5));
        assert_eq!(atlas.place((5000, 5000, 1, 1)), (399, 199, 1, 1));
    }
}
