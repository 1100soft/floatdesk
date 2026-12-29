//! What the wearer can do with a window: activate, focus, raise, move, resize and close it.
//!
//! These functions ask the window manager with EWMH messages. The host never starts the window
//! manager's own interactive move or resize.

use super::bounds::client_geometry_from_presented;
use super::catalogue::{catalogue, observed_catalogue};
use super::companions::window_popups;
use super::shell::observed_system_catalogue;
use super::{kwin, FocusWindow};
use crate::error::{Error, Result};
use crate::platform::x11::X11Link;
use std::time::Duration;
use x11rb::connection::Connection;
use x11rb::protocol::xproto::{
    AtomEnum, ClientMessageEvent, ConfigureWindowAux, ConnectionExt as _, CreateWindowAux,
    EventMask, InputFocus, PropMode, StackMode, WindowClass,
};
use x11rb::protocol::Event;
use x11rb::wrapper::ConnectionExt as _;

/// EWMH source indication: a direct user action, as from a pager. Window managers do not apply
/// focus stealing prevention to it.
const USER_ACTION: u32 = 2;
/// `_NET_WM_STATE` operations.
const STATE_REMOVE: u32 = 0;
const STATE_TOGGLE: u32 = 2;
/// ICCCM IconicState.
const ICONIC: u32 = 3;
/// `_NET_MOVERESIZE_WINDOW` flags: static gravity, and which of the values are given.
const STATIC_GRAVITY: u32 = 10;
const HAS_POSITION: u32 = 1 << 8 | 1 << 9;
const HAS_SIZE: u32 = 1 << 10 | 1 << 11;
const SOURCE_SHIFT: u32 = 12;
/// How long to wait between two looks at whether the window manager has acted.
const RETRY: Duration = Duration::from_millis(5);

/// Send a client message about `window` to the window manager.
fn ask_manager(link: &X11Link, window: u32, message: &[u8], data: [u32; 5]) -> Result<()> {
    link.conn
        .send_event(
            false,
            link.root,
            EventMask::SUBSTRUCTURE_REDIRECT | EventMask::SUBSTRUCTURE_NOTIFY,
            ClientMessageEvent::new(32, window, link.atom(message)?, data),
        )?
        .check()?;
    Ok(link.conn.flush()?)
}

/// Send a WM_PROTOCOLS message to the window itself.
fn tell_window(link: &X11Link, window: u32, protocol: u32, time: u32) -> Result<()> {
    let message = link.atom(b"WM_PROTOCOLS")?;
    link.conn
        .send_event(
            false,
            window,
            EventMask::NO_EVENT,
            ClientMessageEvent::new(32, window, message, [protocol, time, 0, 0, 0]),
        )?
        .check()?;
    Ok(link.conn.flush()?)
}

fn supports_protocol(link: &X11Link, window: u32, protocol: u32) -> Result<bool> {
    let protocols = link.atom(b"WM_PROTOCOLS")?;
    Ok(link
        .values(window, protocols, AtomEnum::ATOM)?
        .contains(&protocol))
}

/// Fail with `message` unless the window is in the current catalogue.
fn require_visible(id: u32, message: &str) -> Result<()> {
    let (supported, windows) = catalogue()?;
    if supported && windows.iter().any(|window| window.id == id) {
        Ok(())
    } else {
        Err(Error::Msg(message.into()))
    }
}

/// Raise a visible window and make it the active one.
pub fn activate(id: u32) -> Result<()> {
    require_visible(id, "Selected window is no longer visible")?;
    let link = X11Link::open()?;
    ask_manager(&link, id, b"_NET_RESTACK_WINDOW", [USER_ACTION, 0, 0, 0, 0])?;
    ask_manager(
        &link,
        id,
        b"_NET_ACTIVE_WINDOW",
        [USER_ACTION, x11rb::CURRENT_TIME, 0, 0, 0],
    )
}

/// Focus a visible managed client without sending activation/restacking or moving the pointer.
pub fn focus_without_raise(id: u32) -> Result<()> {
    require_visible(id, "Gaze target is no longer visible")?;
    let link = X11Link::open()?;
    if owns_focus(&link, id)? {
        return Ok(());
    }
    let hints = link.values(id, link.atom(b"WM_HINTS")?, AtomEnum::ANY)?;
    // Bit 0 of the flags tells whether the second value, the input hint, is set.
    let accepts =
        hints.first().is_none_or(|flags| flags & 1 == 0) || hints.get(1).copied().unwrap_or(1) != 0;
    let take_focus = link.atom(b"WM_TAKE_FOCUS")?;
    let takes = supports_protocol(&link, id, take_focus)?;
    if !accepts && !takes {
        return Err(Error::Msg(
            "This window does not accept keyboard focus".into(),
        ));
    }
    let timestamp = server_time(&link)?;
    // This request represents an explicit user gaze action. Publish its server
    // time before FocusIn so KWin's focus-stealing check can recognize it.
    let user_time_window = link.atom(b"_NET_WM_USER_TIME_WINDOW")?;
    let user_time_window = link
        .first_value(id, user_time_window, AtomEnum::WINDOW)?
        .unwrap_or(id);
    link.conn
        .change_property32(
            PropMode::REPLACE,
            user_time_window,
            link.atom(b"_NET_WM_USER_TIME")?,
            AtomEnum::CARDINAL,
            &[timestamp],
        )?
        .check()?;
    if accepts {
        link.conn
            .set_input_focus(InputFocus::PARENT, id, timestamp)?
            .check()?;
    }
    if takes {
        tell_window(&link, id, take_focus, timestamp)?;
    }
    let active = link.atom(b"_NET_ACTIVE_WINDOW")?;
    for _ in 0..40 {
        if link.first_value(link.root, active, AtomEnum::WINDOW)? == Some(id) {
            return Ok(());
        }
        std::thread::sleep(RETRY);
    }
    Err(Error::Msg("Window manager declined gaze focus".into()))
}

/// Whether the window or a part of it has the focus. A text field that is already focused must
/// keep it.
fn owns_focus(link: &X11Link, id: u32) -> Result<bool> {
    let mut focused = link.conn.get_input_focus()?.reply()?.focus;
    for _ in 0..32 {
        if focused == id {
            return Ok(true);
        }
        // 0 and 1 mean no window and the window under the pointer.
        if focused <= 1 || focused == link.root {
            break;
        }
        focused = match link.conn.query_tree(focused)?.reply() {
            Ok(tree) => tree.parent,
            Err(_) => break,
        };
    }
    Ok(false)
}

/// Read the current server time. ICCCM WM_TAKE_FOCUS requires a real timestamp, never CurrentTime,
/// and only an event carries one, here that of a property change on a window of our own.
fn server_time(link: &X11Link) -> Result<u32> {
    let helper = link.conn.generate_id()?;
    link.conn
        .create_window(
            0,
            helper,
            link.root,
            0,
            0,
            1,
            1,
            0,
            WindowClass::INPUT_ONLY,
            0,
            &CreateWindowAux::new().event_mask(EventMask::PROPERTY_CHANGE),
        )?
        .check()?;
    link.conn
        .change_property32(
            PropMode::REPLACE,
            helper,
            link.atom(b"_FLOATDESK_FOCUS_TIME")?,
            AtomEnum::CARDINAL,
            &[0],
        )?
        .check()?;
    let time = loop {
        if let Event::PropertyNotify(event) = link.conn.wait_for_event()? {
            if event.window == helper {
                break event.time;
            }
        }
    };
    link.conn.destroy_window(helper)?.check()?;
    Ok(time)
}

/// Raise a visible companion only when it is a descendant of the requested capture owner, and wait
/// until it is the topmost companion at the clicked point.
pub fn raise_owned_popup(owner: u32, target: u32, x: i32, y: i32) -> Result<()> {
    let link = X11Link::open()?;
    let (_, windows) = catalogue()?;
    let system = observed_system_catalogue();
    let roots: Vec<_> = windows.iter().chain(&system).collect();
    // A detached companion has its own capture, so the owner can be a companion itself.
    let owner_known = roots.iter().any(|row| row.id == owner)
        || roots.iter().any(|row| {
            window_popups(&link, row.id)
                .is_ok_and(|children| children.iter().any(|child| child.id == owner))
        });
    if !owner_known {
        return Err(Error::Msg("Companion owner is no longer visible".into()));
    }
    let children = window_popups(&link, owner)?;
    if !children.iter().any(|child| child.id == target) {
        return Err(Error::Msg(
            "Click target is not owned by the magnified window".into(),
        ));
    }
    let attrs = link.conn.get_window_attributes(target)?.reply()?;
    if attrs.override_redirect {
        // The window manager does not manage this window.
        link.conn
            .configure_window(
                target,
                &ConfigureWindowAux::new().stack_mode(StackMode::ABOVE),
            )?
            .check()?;
    } else {
        window_action(&serde_json::json!({"windowId":target,"action":"raise"}))?;
    }
    for _ in 0..20 {
        let children = window_popups(&link, owner)?;
        let top = children.iter().rfind(|child| {
            x >= child.x
                && y >= child.y
                && i64::from(x) < i64::from(child.x) + i64::from(child.width)
                && i64::from(y) < i64::from(child.y) + i64::from(child.height)
        });
        if top.is_some_and(|child| child.id == target) {
            return Ok(());
        }
        std::thread::sleep(RETRY);
    }
    Err(Error::Msg(
        "Window manager did not raise the magnified click target".into(),
    ))
}

/// Apply a window action from the headset: `close`, `minimize`, `raise`, `maximize` (a toggle),
/// `move`, or `geometry`, which also resizes. The JSON has `windowId` and `action`, and for the
/// last two `x`, `y`, `width` and `height` of the window with its frame; a missing value keeps the
/// current one.
pub fn window_action(value: &serde_json::Value) -> Result<()> {
    let id = value["windowId"]
        .as_u64()
        .and_then(|v| u32::try_from(v).ok())
        .ok_or_else(|| Error::Msg("Missing window".into()))?;
    let (_, cached) = observed_catalogue();
    let rows = if cached.iter().any(|w| w.id == id) {
        cached
    } else {
        catalogue()?.1
    };
    let window = rows
        .iter()
        .find(|w| w.id == id)
        .ok_or_else(|| Error::Msg("Window is no longer available".into()))?;
    let link = X11Link::open()?;
    match value["action"].as_str().unwrap_or("") {
        "close" => {
            let delete = link.atom(b"WM_DELETE_WINDOW")?;
            if supports_protocol(&link, id, delete)? {
                return tell_window(&link, id, delete, x11rb::CURRENT_TIME);
            }
            ask_manager(
                &link,
                id,
                b"_NET_CLOSE_WINDOW",
                [x11rb::CURRENT_TIME, USER_ACTION, 0, 0, 0],
            )
        }
        "minimize" => ask_manager(&link, id, b"WM_CHANGE_STATE", [ICONIC, 0, 0, 0, 0]),
        "raise" => ask_manager(&link, id, b"_NET_RESTACK_WINDOW", [USER_ACTION, 0, 0, 0, 0]),
        "maximize" => change_maximized(&link, id, STATE_TOGGLE),
        "move" => place(&link, window, value, HAS_POSITION),
        "geometry" => place(&link, window, value, HAS_POSITION | HAS_SIZE),
        _ => Err(Error::Msg("Unsupported window action".into())),
    }
}

/// Change both maximized states of a window.
fn change_maximized(link: &X11Link, id: u32, operation: u32) -> Result<()> {
    let data = [
        operation,
        link.atom(b"_NET_WM_STATE_MAXIMIZED_HORZ")?,
        link.atom(b"_NET_WM_STATE_MAXIMIZED_VERT")?,
        USER_ACTION,
        0,
    ];
    ask_manager(link, id, b"_NET_WM_STATE", data)
}

/// Move or resize a window to the rectangle in `value`. `fields` tells which values to apply.
/// Fullscreen, maximization and tiling are removed first, because they would override it.
fn place(
    link: &X11Link,
    window: &FocusWindow,
    value: &serde_json::Value,
    fields: u32,
) -> Result<()> {
    let id = window.id;
    let integer = |key: &str, default: i64| value[key].as_i64().unwrap_or(default);
    let x = i32::try_from(integer("x", window.x.into()))
        .map_err(|_| Error::Msg("Invalid window x".into()))?;
    let y = i32::try_from(integer("y", window.y.into()))
        .map_err(|_| Error::Msg("Invalid window y".into()))?;
    let size = |key: &str, default: u32| {
        u32::try_from(integer(key, default.into()))
            .ok()
            .filter(|v| *v > 0 && *v <= u16::MAX.into())
            .ok_or_else(|| Error::Msg(format!("Invalid window {key}")))
    };
    let width = size("width", window.width)?;
    let height = size("height", window.height)?;
    let extents = link.atom(b"_NET_FRAME_EXTENTS")?;
    let extents = link.values(id, extents, AtomEnum::CARDINAL)?;
    let (x, y, width, height) = client_geometry_from_presented(x, y, width, height, &extents);
    let state = link.atom(b"_NET_WM_STATE")?;
    let fullscreen = link.atom(b"_NET_WM_STATE_FULLSCREEN")?;
    if link
        .values(id, state, AtomEnum::ATOM)?
        .contains(&fullscreen)
    {
        let data = [STATE_REMOVE, fullscreen, 0, USER_ACTION, 0];
        ask_manager(link, id, b"_NET_WM_STATE", data)?;
    }
    change_maximized(link, id, STATE_REMOVE)?;
    if kwin::is_running(link).unwrap_or(false) {
        if let Err(error) = kwin::clear_tile(id) {
            tracing::debug!(%error, "KWin tile reset unavailable; trying EWMH geometry");
        }
    }
    let flags = STATIC_GRAVITY | USER_ACTION << SOURCE_SHIFT | fields;
    ask_manager(
        link,
        id,
        b"_NET_MOVERESIZE_WINDOW",
        [flags, x as u32, y as u32, width, height],
    )
}
