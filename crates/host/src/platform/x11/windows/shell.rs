//! The windows of the desktop shell: panels, and what Plasma opens from them, such as the launcher
//! and task previews. The application catalogue leaves them out.

use super::bounds::WindowCaptureBounds;
use super::FocusWindow;
use crate::error::Result;
use crate::platform::x11::X11Link;
use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{OnceLock, PoisonError, RwLock};
use std::time::{Duration, Instant};
use x11rb::connection::Connection;
use x11rb::protocol::xproto::{
    AtomEnum, ChangeWindowAttributesAux, ConnectionExt as _, EventMask, MapState, WindowClass,
};
use x11rb::protocol::Event;

/// How many shell windows are listed at most.
const MAX_WINDOWS: usize = 16;
/// Tooltips smaller than this in either direction are plain text hints.
const MIN_PREVIEW: u16 = 64;

/// Trim a dock's transparent/shadow canvas to its declared reserved strip.
/// The same intersection rule handles horizontal and vertical panels.
///
/// `window` is x, y, width and height. `strut` is `_NET_WM_STRUT_PARTIAL`: the reserved depth at
/// the left, right, top and bottom edge, then the first and last pixel along each of these edges.
pub(super) fn dock_content_bounds(window: [i32; 4], root: (u32, u32), strut: &[u32]) -> [i32; 4] {
    if strut.len() < 4 {
        return window;
    }
    let (rw, rh) = (i64::from(root.0), i64::from(root.1));
    let range = |start: usize, end: usize, extent: i64| {
        if strut.len() >= 12 {
            (
                i64::from(strut[start]),
                (i64::from(strut[end]) + 1).min(extent),
            )
        } else {
            (0, extent)
        }
    };
    let mut best = window;
    let mut area = 0;
    for side in 0..4 {
        if strut[side] == 0 {
            continue;
        }
        let (x0, y0, x1, y1) = match side {
            0 => {
                let (a, b) = range(4, 5, rh);
                (0, a, i64::from(strut[0]).min(rw), b)
            }
            1 => {
                let (a, b) = range(6, 7, rh);
                ((rw - i64::from(strut[1])).max(0), a, rw, b)
            }
            2 => {
                let (a, b) = range(8, 9, rw);
                (a, 0, b, i64::from(strut[2]).min(rh))
            }
            _ => {
                let (a, b) = range(10, 11, rw);
                (a, (rh - i64::from(strut[3])).max(0), b, rh)
            }
        };
        let left = x0.max(i64::from(window[0]));
        let top = y0.max(i64::from(window[1]));
        let width = x1.min(i64::from(window[0]) + i64::from(window[2])) - left;
        let height = y1.min(i64::from(window[1]) + i64::from(window[3])) - top;
        if width > 0 && height > 0 && width * height > area {
            area = width * height;
            best = [left as i32, top as i32, width as i32, height as i32];
        }
    }
    best
}

struct Atoms {
    kind: u32,
    dock: u32,
    desktop: u32,
    tooltip: u32,
    notification: u32,
    /// Plasma's volume and brightness display.
    osd: u32,
    strut: u32,
    transient: u32,
}

impl Atoms {
    fn read(link: &X11Link) -> Result<Self> {
        Ok(Self {
            kind: link.atom(b"_NET_WM_WINDOW_TYPE")?,
            dock: link.atom(b"_NET_WM_WINDOW_TYPE_DOCK")?,
            desktop: link.atom(b"_NET_WM_WINDOW_TYPE_DESKTOP")?,
            tooltip: link.atom(b"_NET_WM_WINDOW_TYPE_TOOLTIP")?,
            notification: link.atom(b"_NET_WM_WINDOW_TYPE_NOTIFICATION")?,
            osd: link.atom(b"_KDE_NET_WM_WINDOW_TYPE_ON_SCREEN_DISPLAY")?,
            strut: link.atom(b"_NET_WM_STRUT_PARTIAL")?,
            transient: link.atom(b"WM_TRANSIENT_FOR")?,
        })
    }
}

/// Read the visible shell windows, in the order of their ids. A popup names the panel or popup it
/// opened from, if that is listed too.
pub fn system_catalogue() -> Result<Vec<FocusWindow>> {
    let link = X11Link::open()?;
    let atoms = Atoms::read(&link)?;
    let stacking = link.atom(b"_NET_CLIENT_LIST_STACKING")?;
    let mut ids = link.values(link.root, stacking, AtomEnum::WINDOW)?;
    ids.extend(link.conn.query_tree(link.root)?.reply()?.children);
    ids.sort_unstable();
    ids.dedup();
    let mut windows: Vec<FocusWindow> = ids
        .into_iter()
        .filter_map(|id| shell_window(&link, &atoms, id).ok().flatten())
        .take(MAX_WINDOWS)
        .collect();
    let listed: Vec<u32> = windows.iter().map(|window| window.id).collect();
    for window in &mut windows {
        window.transient_for = window
            .transient_for
            .filter(|parent| *parent != window.id && listed.contains(parent));
    }
    Ok(windows)
}

/// Read one window if it is a panel or a surface of Plasma's shell.
fn shell_window(link: &X11Link, atoms: &Atoms, id: u32) -> Result<Option<FocusWindow>> {
    let attrs = link.conn.get_window_attributes(id)?.reply()?;
    if attrs.map_state != MapState::VIEWABLE || attrs.class != WindowClass::INPUT_OUTPUT {
        return Ok(None);
    }
    let kinds = link.values(id, atoms.kind, AtomEnum::ATOM)?;
    if kinds.contains(&atoms.desktop)
        || kinds.contains(&atoms.notification)
        || kinds.contains(&atoms.osd)
    {
        return Ok(None);
    }
    let dock = kinds.contains(&atoms.dock);
    let plasma = link
        .text(id, AtomEnum::WM_CLASS, AtomEnum::STRING, 128)?
        .split(|byte| *byte == 0)
        .any(|field| field.eq_ignore_ascii_case(b"plasmashell"));
    if !dock && !plasma {
        return Ok(None);
    }
    let geometry = link.conn.get_geometry(id)?.reply()?;
    // Plasma task thumbnails are tooltip windows. Leave small textual hints in
    // the desktop image and mirror the substantial previews next to their panel.
    if kinds.contains(&atoms.tooltip)
        && (!plasma || geometry.width < MIN_PREVIEW || geometry.height < MIN_PREVIEW)
    {
        return Ok(None);
    }
    let root = &link.conn.setup().roots[link.screen];
    let (root_width, root_height) = (root.width_in_pixels, root.height_in_pixels);
    if geometry.width <= 1
        || geometry.height <= 1
        || (geometry.width >= root_width && geometry.height >= root_height)
    {
        return Ok(None);
    }
    let position = link
        .conn
        .translate_coordinates(id, link.root, 0, 0)?
        .reply()?;
    let mut bounds = [
        position.dst_x.into(),
        position.dst_y.into(),
        geometry.width.into(),
        geometry.height.into(),
    ];
    if dock {
        let strut = link.values(id, atoms.strut, AtomEnum::CARDINAL)?;
        bounds = dock_content_bounds(bounds, (root_width.into(), root_height.into()), &strut);
    }
    let bounds = WindowCaptureBounds {
        capture_id: id,
        x: bounds[0],
        y: bounds[1],
        width: bounds[2] as u32,
        height: bounds[3] as u32,
    };
    let transient_for = link.first_value(id, atoms.transient, AtomEnum::WINDOW)?;
    Ok(Some(FocusWindow {
        panel: dock,
        transient_for,
        ..FocusWindow::new(id, bounds)
    }))
}

/// The shell windows found last.
static SNAPSHOT: RwLock<Vec<FocusWindow>> = RwLock::new(Vec::new());
/// Counts the changes of [`SNAPSHOT`].
static REVISION: AtomicU64 = AtomicU64::new(0);

/// Wait before connecting again after a failed attempt.
const RECONNECT: Duration = Duration::from_millis(250);
/// How often queued events are read.
const EVENT_INTERVAL: Duration = Duration::from_millis(10);
/// The shortest time between two reads of the catalogue.
const SAMPLE_INTERVAL: Duration = Duration::from_millis(40);
/// How long a newly shown window is watched for changes before it is known to be a shell window.
/// Plasma maps a surface first and sets its size afterwards.
const NEW_WINDOW: Duration = Duration::from_secs(1);

fn start_observer() {
    static WATCH: OnceLock<()> = OnceLock::new();
    WATCH.get_or_init(|| {
        std::thread::spawn(|| loop {
            match connect() {
                Ok(link) => observe(&link),
                Err(_) => std::thread::sleep(RECONNECT),
            }
        });
    });
}

/// Connect and subscribe to all changes of top-level windows.
fn connect() -> Result<X11Link> {
    let link = X11Link::open()?;
    let events = ChangeWindowAttributesAux::new().event_mask(EventMask::SUBSTRUCTURE_NOTIFY);
    link.conn
        .change_window_attributes(link.root, &events)?
        .check()?;
    Ok(link)
}

/// Keep [`SNAPSHOT`] current until the connection fails.
fn observe(link: &X11Link) {
    let mut dirty = true;
    let mut recent_maps = HashMap::new();
    let mut rows = Vec::<FocusWindow>::new();
    let mut sampled: Option<Instant> = None;
    loop {
        loop {
            match link.conn.poll_for_event() {
                Ok(Some(event)) => dirty |= concerns_shell(&event, &rows, &mut recent_maps),
                Ok(None) => break,
                Err(_) => return,
            }
        }
        recent_maps.retain(|_, at: &mut Instant| at.elapsed() < NEW_WINDOW);
        if dirty && sampled.is_none_or(|at| at.elapsed() >= SAMPLE_INTERVAL) {
            if let Ok(next) = system_catalogue() {
                if next != rows {
                    publish(link, &next);
                    rows = next;
                }
                dirty = false;
            }
            sampled = Some(Instant::now());
        }
        std::thread::sleep(EVENT_INTERVAL);
    }
}

/// Whether an event can change the shell catalogue. Remembers newly shown windows.
fn concerns_shell(
    event: &Event,
    rows: &[FocusWindow],
    recent_maps: &mut HashMap<u32, Instant>,
) -> bool {
    let known = |id| rows.iter().any(|row| row.id == id);
    match event {
        Event::MapNotify(e) => {
            recent_maps.insert(e.window, Instant::now());
            true
        }
        Event::UnmapNotify(_) | Event::DestroyNotify(_) | Event::ReparentNotify(_) => true,
        Event::ConfigureNotify(e) => known(e.window) || recent_maps.contains_key(&e.window),
        Event::PropertyNotify(e) => known(e.window),
        _ => false,
    }
}

/// Store new rows, count the change and subscribe to the windows in them.
fn publish(link: &X11Link, rows: &[FocusWindow]) {
    let events = ChangeWindowAttributesAux::new()
        .event_mask(EventMask::PROPERTY_CHANGE | EventMask::STRUCTURE_NOTIFY);
    for row in rows {
        let _ = link.conn.change_window_attributes(row.id, &events);
    }
    let _ = link.conn.flush();
    *SNAPSHOT.write().unwrap_or_else(PoisonError::into_inner) = rows.to_vec();
    REVISION.fetch_add(1, Ordering::Release);
}

/// A number that changes with every change of [`observed_system_catalogue`].
pub fn system_revision() -> u64 {
    start_observer();
    REVISION.load(Ordering::Acquire)
}

/// The shell windows as last seen. It never waits for X, so a window may already be gone.
pub fn observed_system_catalogue() -> Vec<FocusWindow> {
    start_observer();
    SNAPSHOT
        .read()
        .unwrap_or_else(PoisonError::into_inner)
        .clone()
}
