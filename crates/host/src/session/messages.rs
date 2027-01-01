//! Handlers for the JSON messages carried by `ControlPacket::Workspace`.
//!
//! A message with missing or invalid fields is ignored. Messages with a `requestId` are
//! retried by the client, so each one is answered from the reply cache after its first run.
use super::control::Session;
use super::cursor_map::Surface;
use super::display::DisplayCommand;
use super::pointer::{click_position, is_newer, pointer_position, Contact, InputDevices};
use super::shared::{lock, read, write, CursorMap, Rendering};
use super::transport::{json_packet, send_bytes, send_json};
use super::Source;
use crate::error::{Error, Result};
use crate::platform::x11::monitor_pool::desktop_rect;
use crate::platform::x11::{typing, windows};
use floatdesk_protocol::ControlPacket;
use serde_json::{json, Value};
use std::collections::{HashMap, VecDeque};
use std::net::SocketAddr;
use std::time::Instant;

/// Surface keys come from the client; longer ones are rejected.
const MAX_KEY_LEN: usize = 256;

/// What earlier messages from a peer established. It outlives a goodbye on purpose: a
/// client that reconnects may still retry a request that has already run.
#[derive(Default)]
pub(super) struct MessageHistory {
    replies: ReplyCache,
    cursor_claim: Newest<u64>,
    cursor_map: Newest<u64>,
    gaze_focus: Newest<u32>,
    /// Newest action per window. Actions on different windows do not supersede each other.
    window_actions: HashMap<(SocketAddr, u32), u32>,
    /// Last topology logged, so that only changes are.
    cursor_map_shape: Option<CursorMapShape>,
}

/// Recent replies by peer and request ID.
#[derive(Default)]
struct ReplyCache(VecDeque<(SocketAddr, u32, Vec<u8>)>);
impl ReplyCache {
    const CAPACITY: usize = 32;

    fn find(&self, peer: SocketAddr, request_id: u32) -> Option<&[u8]> {
        self.0
            .iter()
            .find(|(to, id, _)| *to == peer && *id == request_id)
            .map(|(_, _, reply)| reply.as_slice())
    }
    fn remember(&mut self, peer: SocketAddr, request_id: u32, reply: Vec<u8>) {
        self.0.push_back((peer, request_id, reply));
        if self.0.len() > Self::CAPACITY {
            self.0.pop_front();
        }
    }
}

/// The newest sequence accepted from the last peer that sent one.
struct Newest<T>(Option<(SocketAddr, T)>);
impl<T> Default for Newest<T> {
    fn default() -> Self {
        Self(None)
    }
}
impl<T: Copy + PartialOrd> Newest<T> {
    /// An equal sequence is a retry or a renewal, not stale.
    fn is_stale(&self, peer: SocketAddr, sequence: T) -> bool {
        self.0
            .is_some_and(|(from, newest)| from == peer && sequence < newest)
    }
    fn accept(&mut self, peer: SocketAddr, sequence: T) {
        self.0 = Some((peer, sequence));
    }
}

/// What identifies a cursor map in the log, so that only real changes are logged.
#[derive(PartialEq)]
struct CursorMapShape {
    peer: SocketAddr,
    /// Thousandths, so that jitter in the scale is not a change.
    scale: [i32; 2],
    surfaces: Vec<(String, [i32; 4])>,
}
impl CursorMapShape {
    fn new(peer: SocketAddr, scale: [f64; 2], surfaces: &[Surface]) -> Self {
        Self {
            peer,
            scale: scale.map(|v| (v * 1000.0).round() as i32),
            surfaces: surfaces
                .iter()
                .map(|s| (s.key.clone(), s.source.map(|v| v.round() as i32)))
                .collect(),
        }
    }
}

/// A pointer position from Hand Mouse. `key` is the surface it is on.
struct HandPointer<'a> {
    contact: Contact,
    dragging: bool,
    key: &'a str,
}
impl<'a> HandPointer<'a> {
    fn parse(value: &'a Value) -> Option<Self> {
        Some(Self {
            contact: contact(value)?,
            dragging: value["dragging"].as_bool()?,
            key: surface_key(value)?,
        })
    }
}

/// A click into a window. `owner` is the captured window and `window` the one in it that was hit.
struct WindowClick {
    owner: u32,
    window: u32,
    button: u8,
    contact: Contact,
}
impl WindowClick {
    fn parse(value: &Value) -> Option<Self> {
        Some(Self {
            owner: integer(&value["ownerId"])?,
            window: integer(&value["windowId"])?,
            button: integer(&value["button"]).filter(|button| matches!(button, 1..=3))?,
            contact: contact(value)?,
        })
    }
}

fn integer<T: TryFrom<u64>>(value: &Value) -> Option<T> {
    T::try_from(value.as_u64()?).ok()
}
fn contact(value: &Value) -> Option<Contact> {
    Some(Contact {
        monitor: integer(&value["monitor"])?,
        x: value["u"].as_f64()? as f32,
        y: value["v"].as_f64()? as f32,
        sequence: integer(&value["sequence"])?,
    })
}
fn surface_key(value: &Value) -> Option<&str> {
    value["key"].as_str().filter(|key| key.len() <= MAX_KEY_LEN)
}
/// Request IDs start at 1. Zero marks an unsolicited status.
fn request_id(value: &Value) -> Option<u32> {
    integer(&value["requestId"]).filter(|id| *id > 0)
}

impl Session<'_> {
    /// Every message needs the connected client. Unknown types are ignored, including
    /// `aimHover` from older clients: hover must never change the XInput device hierarchy.
    pub(super) fn handle_message(&mut self, json: &str, from: SocketAddr) -> Result<()> {
        if !self.shared.is_client(from) {
            return Ok(());
        }
        let Ok(value) = serde_json::from_str::<Value>(json) else {
            return Ok(());
        };
        match value["type"].as_str() {
            Some("renderState") => self.set_rendering(&value, from),
            Some("handPointer") => self.move_hand_pointer(&value, from),
            Some("cursorSpace") => self.claim_cursor(&value, from),
            Some("cursorMap") => self.update_cursor_map(&value, from),
            Some("windowClick") => self.click_window(&value, from),
            Some("windowAction") => self.run_window_action(&value, from),
            Some("encoderSettings") => self.update_encoder(&value, from),
            Some("typingState") => self.send_typing_state(from),
            Some("gazeFocus") => self.focus_gaze_window(&value, from),
            Some("focus") => self.focus_target(&value, from),
            Some("command") => {
                if let Some(command) = DisplayCommand::parse(&value, &self.sources) {
                    return self.handle_display_command(command, from);
                }
            }
            _ => {}
        }
        Ok(())
    }

    /// Answer a retry from the cache. Returns whether the request already ran.
    pub(super) fn replay(&self, from: SocketAddr, request_id: u32) -> bool {
        let reply = self.history.replies.find(from, request_id);
        if let Some(reply) = reply {
            send_bytes(&self.socket, reply, from);
        }
        reply.is_some()
    }
    pub(super) fn reply(&mut self, from: SocketAddr, request_id: u32, packet: &ControlPacket) {
        let bytes = packet.encode();
        send_bytes(&self.socket, &bytes, from);
        self.history.replies.remember(from, request_id, bytes);
    }
    fn reply_outcome(&mut self, from: SocketAddr, id: u32, kind: &str, result: Result<()>) {
        let message = result.as_ref().err().map(Error::to_string);
        let outcome = json!({
            "type": kind,
            "requestId": id,
            "ok": result.is_ok(),
            "message": message.unwrap_or_default(),
        });
        self.reply(from, id, &json_packet(&outcome));
    }

    fn set_rendering(&mut self, value: &Value, from: SocketAddr) {
        if let Some(active) = value["active"].as_bool() {
            *lock(&self.shared.rendering) = Rendering {
                peer: Some(from),
                active,
                max_fps: value["maxFps"].as_u64().map(|fps| fps.clamp(5, 120) as u32),
            };
        }
    }

    /// Move the X11 pointer for Hand Mouse and make its surface the owner of the pointer.
    fn move_hand_pointer(&mut self, value: &Value, from: SocketAddr) {
        let Some(hand) = HandPointer::parse(value) else {
            return;
        };
        let position = pointer_position(
            &mut write(&self.shared.client),
            &self.monitors,
            from,
            hand.contact,
        );
        let Some((x, y)) = position else {
            return;
        };
        let mut driving = lock(&self.shared.cursor_hand_at);
        *driving = Some(Instant::now());
        match self.pointer.move_pointer(x, y, hand.dragging) {
            Ok(()) => self
                .shared
                .claim_cursor(hand.key, [f64::from(x), f64::from(y)]),
            Err(error) => tracing::warn!(%error,"hand pointer move failed"),
        }
    }

    fn claim_cursor(&mut self, value: &Value, from: SocketAddr) {
        let sequence = value["sequence"].as_u64().unwrap_or(0);
        if self.history.cursor_claim.is_stale(from, sequence) {
            return;
        }
        let (Some(key), Some(x), Some(y)) = (
            surface_key(value),
            value["x"].as_f64().filter(|x| x.is_finite()),
            value["y"].as_f64().filter(|y| y.is_finite()),
        ) else {
            return;
        };
        self.shared.claim_cursor(key, [x, y]);
        self.history.cursor_claim.accept(from, sequence);
    }

    /// Accept a newer cursor map from the client. An invalid one is ignored as a whole.
    fn update_cursor_map(&mut self, value: &Value, from: SocketAddr) {
        let sequence = value["sequence"].as_u64().unwrap_or(0);
        if self.history.cursor_map.is_stale(from, sequence) {
            return;
        }
        let (Ok(surfaces), Ok(scale)) = (
            serde_json::from_value::<Vec<Surface>>(value["surfaces"].clone()),
            serde_json::from_value::<[f64; 2]>(value["scale"].clone()),
        ) else {
            return;
        };
        if !surfaces.iter().all(Surface::valid) || !scale.iter().all(|s| s.is_finite() && *s > 0.0)
        {
            return;
        }
        let shape = CursorMapShape::new(from, scale, &surfaces);
        if self.history.cursor_map_shape.as_ref() != Some(&shape) {
            tracing::info!(
                %from,
                sequence,
                scale = ?scale,
                surfaces = shape.surfaces.len(),
                topology = ?shape.surfaces,
                "Accepted physical cursor map topology"
            );
            self.history.cursor_map_shape = Some(shape);
        }
        *lock(&self.shared.cursor_map) = CursorMap {
            surfaces,
            scale,
            received: Instant::now(),
        };
        self.history.cursor_map.accept(from, sequence);
    }

    /// Raise a companion window that a magnifier shows, then click it. The click sequence is
    /// consumed only after the raise succeeds, so the client may retry a rejected one.
    fn click_window(&mut self, value: &Value, from: SocketAddr) {
        let Some(WindowClick {
            owner,
            window,
            button,
            contact,
        }) = WindowClick::parse(value)
        else {
            return;
        };
        let last = read(&self.shared.client)
            .as_ref()
            .and_then(|client| client.click_sequence);
        if !is_newer(contact.sequence, last) {
            return;
        }
        let Some((root_x, root_y)) = contact.root_position(&self.monitors) else {
            return;
        };
        tracing::info!(
            owner,
            window,
            button,
            sequence = contact.sequence,
            monitor = contact.monitor,
            u = contact.x,
            v = contact.y,
            root_x,
            root_y,
            "Magnified companion click requested"
        );
        if let Err(error) = windows::raise_owned_popup(owner, window, root_x, root_y) {
            tracing::warn!(%error,owner,window,"Rejected magnified companion click");
            return;
        }
        let mut client = write(&self.shared.client);
        let Some((x, y)) = click_position(&mut client, &self.monitors, from, contact) else {
            return;
        };
        if let Err(error) = self.pointer.click(x, y, button) {
            tracing::warn!(%error,owner,window,"Magnified companion click failed");
        } else {
            tracing::info!(
                owner,
                window,
                button,
                "Raised and clicked magnified companion"
            );
        }
    }

    /// Move, close or otherwise change a window. Of several requests for one window only the newest
    /// runs.
    fn run_window_action(&mut self, value: &Value, from: SocketAddr) {
        let Some(id) = integer::<u32>(&value["requestId"]) else {
            return;
        };
        if self.replay(from, id) {
            return;
        }
        let window = integer(&value["windowId"]).unwrap_or(0);
        let newest = &mut self.history.window_actions;
        newest.retain(|(peer, _), _| *peer == from);
        let result = if newest.get(&(from, window)).is_some_and(|old| id < *old) {
            Err(Error::Msg("Superseded window action".into()))
        } else {
            newest.insert((from, window), id);
            windows::window_action(value)
        };
        self.reply_outcome(from, id, "windowActionResult", result);
    }

    fn update_encoder(&mut self, value: &Value, from: SocketAddr) {
        let quality = value["quality"].as_u64().unwrap_or(0).min(2) as u32;
        let bitrate = value["bitrateMbps"]
            .as_f64()
            .filter(|mbps| mbps.is_finite() && *mbps > 0.0)
            .map_or(self.opts.bitrate_bps, |mbps| {
                (mbps.clamp(1.0, 200.0) * 1_000_000.0) as u32
            });
        if self.shared.encoder.update(quality, bitrate) {
            self.shared.request_all_keyframes();
        }
        let ack = json!({"type": "encoderAck", "quality": quality, "bitrate": bitrate});
        send_json(&self.socket, &ack, from);
    }

    fn send_typing_state(&mut self, from: SocketAddr) {
        let age = typing::age_ms().min(60_000);
        let window = typing::window_id();
        let state = json!({
            "type": "typingState",
            "windowId": window,
            "ageMs": age,
            "keyLabel": typing::key_label(window),
            "available": typing::start(),
        });
        send_json(&self.socket, &state, from);
    }

    /// Focus the window that the wearer looks at, without raising it. Refused for a while after
    /// typing, so that a glance cannot redirect the keyboard.
    fn focus_gaze_window(&mut self, value: &Value, from: SocketAddr) {
        let Some(id) = request_id(value) else {
            return;
        };
        if self.replay(from, id) {
            return;
        }
        let stale = self.history.gaze_focus.is_stale(from, id);
        if !stale {
            self.history.gaze_focus.accept(from, id);
        }
        let quiet = value["quietMs"].as_u64().unwrap_or(1000).min(10_000);
        let result = if typing::age_ms() < quiet {
            Err(Error::Msg("Typing: gaze focus paused".into()))
        } else if stale {
            Err(Error::Msg("Superseded gaze focus".into()))
        } else {
            integer(&value["windowId"])
                .ok_or_else(|| Error::Msg("Missing gaze window".into()))
                .and_then(windows::focus_without_raise)
        };
        self.reply_outcome(from, id, "gazeFocusResult", result);
    }

    /// Focus a window, or pick a screen, and answer with the rectangle to show.
    fn focus_target(&mut self, value: &Value, from: SocketAddr) {
        let Some(id) = request_id(value) else {
            return;
        };
        if self.replay(from, id) {
            return;
        }
        match focus_desktop_target(value, &self.sources, &mut self.pointer) {
            Ok(focus) => {
                self.shared.claim_cursor("desktop", focus.cursor);
                let reply =
                    json!({"type":"focusResult","requestId":id,"ok":true,"rect":focus.rect});
                self.reply(from, id, &json_packet(&reply));
            }
            Err(error) => self.reply_outcome(from, id, "focusResult", Err(error)),
        }
    }
}

/// Result of a focus request.
struct DesktopFocus {
    /// Left, top, right and bottom of the visible target, normalized to the desktop.
    rect: [f32; 4],
    /// Where the pointer was placed, in root pixels.
    cursor: [f64; 2],
}

/// Activate the requested window, or pick the named screen, and move the pointer onto it.
fn focus_desktop_target(
    value: &Value,
    sources: &[Source],
    pointer: &mut InputDevices,
) -> Result<DesktopFocus> {
    let bounds = desktop_rect(sources)?;
    let (x, y, width, height) = if let Some(id) = integer(&value["windowId"]) {
        let (_, windows) = windows::catalogue()?;
        let window = windows
            .iter()
            .find(|w| w.id == id)
            .ok_or_else(|| Error::Msg("Selected window is no longer visible".into()))?;
        windows::activate(id)?;
        (window.x, window.y, window.width, window.height)
    } else {
        let name = value["screen"]
            .as_str()
            .ok_or_else(|| Error::Msg("No screen selected".into()))?;
        let (_, rect) = sources
            .iter()
            .find(|(n, _)| n == name)
            .ok_or_else(|| Error::Msg("Selected screen is no longer available".into()))?;
        (rect.x, rect.y, rect.width, rect.height)
    };
    let left = x.max(bounds.x);
    let top = y.max(bounds.y);
    let right =
        (i64::from(x) + i64::from(width)).min(i64::from(bounds.x) + i64::from(bounds.width)) as i32;
    let bottom = (i64::from(y) + i64::from(height))
        .min(i64::from(bounds.y) + i64::from(bounds.height)) as i32;
    if right <= left || bottom <= top {
        return Err(Error::Msg(
            "Selected target is outside the captured desktop".into(),
        ));
    }
    pointer.release();
    // Preserve the contact captured at pinch-down; framing still uses the full target.
    let contact = value["contactU"]
        .as_f64()
        .zip(value["contactV"].as_f64())
        .filter(|(u, v)| (0.0..=1.0).contains(u) && (0.0..=1.0).contains(v));
    let (cursor_x, cursor_y) = contact
        .map(|(u, v)| {
            (
                (bounds.x as f64 + u * bounds.width as f64).round() as i32,
                (bounds.y as f64 + v * bounds.height as f64).round() as i32,
            )
        })
        .unwrap_or((left + (right - left) / 2, top + (bottom - top) / 2));
    let cursor_x = cursor_x.clamp(left, right - 1);
    let cursor_y = cursor_y.clamp(top, bottom - 1);
    pointer.move_pointer(cursor_x, cursor_y, false)?;
    Ok(DesktopFocus {
        rect: [
            (left - bounds.x) as f32 / bounds.width as f32,
            (top - bounds.y) as f32 / bounds.height as f32,
            (right - bounds.x) as f32 / bounds.width as f32,
            (bottom - bounds.y) as f32 / bounds.height as f32,
        ],
        cursor: [f64::from(cursor_x), f64::from(cursor_y)],
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn peer(port: u16) -> SocketAddr {
        SocketAddr::from(([127, 0, 0, 1], port))
    }

    #[test]
    fn replies_are_matched_by_peer_and_evicted_oldest_first() {
        let mut replies = ReplyCache::default();
        for id in 1..=33 {
            replies.remember(peer(1), id, vec![id as u8]);
        }
        assert_eq!(replies.find(peer(1), 1), None);
        assert_eq!(replies.find(peer(1), 2), Some(&[2][..]));
        assert_eq!(replies.find(peer(1), 33), Some(&[33][..]));
        assert_eq!(replies.find(peer(2), 33), None);
    }

    #[test]
    fn only_an_older_sequence_from_the_same_peer_is_stale() {
        let mut newest = Newest::default();
        assert!(!newest.is_stale(peer(1), 0u64));
        newest.accept(peer(1), 5);
        assert!(newest.is_stale(peer(1), 4));
        assert!(!newest.is_stale(peer(1), 5));
        assert!(!newest.is_stale(peer(2), 1));
    }

    #[test]
    fn window_clicks_need_every_field_in_range() {
        let valid =
            json!({"ownerId":7,"windowId":8,"monitor":0,"button":3,"sequence":1,"u":0.5,"v":1});
        assert!(WindowClick::parse(&valid).is_some());
        for (field, bad) in [
            ("ownerId", json!(-1)),
            ("windowId", json!(u64::from(u32::MAX) + 1)),
            ("monitor", json!(256)),
            ("button", json!(4)),
            ("sequence", json!("1")),
            ("u", Value::Null),
        ] {
            let mut value = valid.clone();
            value[field] = bad;
            assert!(WindowClick::parse(&value).is_none(), "{field}");
        }
    }

    #[test]
    fn hand_pointer_rejects_an_oversized_surface_key() {
        let mut value = json!({"monitor":0,"u":0.5,"v":0.5,"sequence":1,"dragging":false,"key":"k".repeat(256)});
        assert!(HandPointer::parse(&value).is_some());
        value["key"] = "k".repeat(257).into();
        assert!(HandPointer::parse(&value).is_none());
    }
}
