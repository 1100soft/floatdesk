//! The application windows that are visible on the current virtual desktop.

use super::bounds::{own_bounds, window_frame_bounds};
use super::grouping::{GroupingAtoms, WindowGroupingSnapshot};
use super::shell::observed_system_catalogue;
use super::FocusWindow;
use crate::error::Result;
use crate::platform::x11::X11Link;
use std::sync::{OnceLock, PoisonError, RwLock};
use std::time::Duration;
use x11rb::protocol::xproto::{AtomEnum, ConnectionExt as _, MapState};

/// How often [`observed_catalogue`] is refreshed.
const REFRESH: Duration = Duration::from_millis(500);
/// How many windows [`observed_catalogue`] lists at most, from the top of the stack.
const MAX_WINDOWS: usize = 256;
/// `_NET_WM_DESKTOP` of a window shown on all virtual desktops.
const ALL_DESKTOPS: u32 = u32::MAX;

struct Atoms {
    dock: u32,
    desktop: u32,
    kind: u32,
    virtual_desktop: u32,
    state: u32,
    hidden: u32,
    modal: u32,
    transient: u32,
}

impl Atoms {
    fn read(link: &X11Link) -> Result<Self> {
        Ok(Self {
            dock: link.atom(b"_NET_WM_WINDOW_TYPE_DOCK")?,
            desktop: link.atom(b"_NET_WM_WINDOW_TYPE_DESKTOP")?,
            kind: link.atom(b"_NET_WM_WINDOW_TYPE")?,
            virtual_desktop: link.atom(b"_NET_WM_DESKTOP")?,
            state: link.atom(b"_NET_WM_STATE")?,
            hidden: link.atom(b"_NET_WM_STATE_HIDDEN")?,
            modal: link.atom(b"_NET_WM_STATE_MODAL")?,
            transient: link.atom(b"WM_TRANSIENT_FOR")?,
        })
    }
}

/// Read the visible managed windows, topmost first. The flag is false if the window manager does
/// not support the properties this needs; the list is then empty.
pub fn catalogue() -> Result<(bool, Vec<FocusWindow>)> {
    let link = X11Link::open()?;
    let supported = link.atom(b"_NET_SUPPORTED")?;
    let supported = link.values(link.root, supported, AtomEnum::ATOM)?;
    let stacking = link.atom(b"_NET_CLIENT_LIST_STACKING")?;
    let active = link.atom(b"_NET_ACTIVE_WINDOW")?;
    if !supported.contains(&stacking) || !supported.contains(&active) {
        return Ok((false, Vec::new()));
    }
    let atoms = Atoms::read(&link)?;
    let grouping_atoms = GroupingAtoms::read(&link)?;
    let current = link.atom(b"_NET_CURRENT_DESKTOP")?;
    let current = link.first_value(link.root, current, AtomEnum::CARDINAL)?;
    let mut grouping = WindowGroupingSnapshot::default();
    let mut windows = Vec::new();
    for id in link
        .values(link.root, stacking, AtomEnum::WINDOW)?
        .into_iter()
        .rev()
    {
        // Windows can disappear between catalogue queries.
        if let Ok(Some(window)) = visible_window(&link, &atoms, current, id) {
            grouping.read(&link, &grouping_atoms, &window);
            windows.push(window);
        }
    }
    grouping.apply(&mut windows);
    Ok((true, windows))
}

/// Read one managed window, or `None` if it is hidden, on another virtual desktop, or a part of
/// the desktop shell.
fn visible_window(
    link: &X11Link,
    atoms: &Atoms,
    current_desktop: Option<u32>,
    id: u32,
) -> Result<Option<FocusWindow>> {
    let attrs = link.conn.get_window_attributes(id)?.reply()?;
    if attrs.map_state != MapState::VIEWABLE || attrs.override_redirect {
        return Ok(None);
    }
    if let Some(current) = current_desktop {
        let desktop = link.first_value(id, atoms.virtual_desktop, AtomEnum::CARDINAL)?;
        if desktop.is_some_and(|desktop| desktop != current && desktop != ALL_DESKTOPS) {
            return Ok(None);
        }
    }
    let states = link.values(id, atoms.state, AtomEnum::ATOM)?;
    let kinds = link.values(id, atoms.kind, AtomEnum::ATOM)?;
    if states.contains(&atoms.hidden)
        || kinds.contains(&atoms.dock)
        || kinds.contains(&atoms.desktop)
    {
        return Ok(None);
    }
    let client = own_bounds(link, id)?;
    let transient_for = link
        .first_value(id, atoms.transient, AtomEnum::WINDOW)?
        .filter(|parent| *parent != id && *parent != link.root);
    // Capture and presented bounds use the visible frame. Catalogue size
    // must match that frame or the magnifier restarts on every first frame.
    let bounds = window_frame_bounds(link, id).unwrap_or(client);
    let window = FocusWindow {
        modal: states.contains(&atoms.modal),
        transient_for,
        ..FocusWindow::new(id, bounds)
    };
    Ok((window.width > 0 && window.height > 0).then_some(window))
}

/// The window that has the focus according to the window manager, or `None` if there is none. It
/// can be one that the catalogue leaves out, such as a panel or the desktop.
fn active_window() -> Result<Option<u32>> {
    let link = X11Link::open()?;
    let active = link.atom(b"_NET_ACTIVE_WINDOW")?;
    let active = link.first_value(link.root, active, AtomEnum::WINDOW)?;
    Ok(active.filter(|id| *id != 0))
}

/// What the sampling thread of this file saw last.
struct Observed {
    supported: bool,
    windows: Vec<FocusWindow>,
    active: Option<u32>,
}

/// The catalogue as sampled in the last half second, without the windows of the desktop shell.
///
/// It never waits for X, so the control and input loops can call it. A listed window may already
/// be gone: anything that acts on one has to check it again.
pub fn observed_catalogue() -> (bool, Vec<FocusWindow>) {
    observed(|seen| (seen.supported, seen.windows.clone()))
}

/// The focused window, from the same sample as [`observed_catalogue`].
pub fn observed_active_window() -> Option<u32> {
    observed(|seen| seen.active)
}

/// Read the last sample. The first call starts the thread that takes them.
fn observed<T>(read: impl FnOnce(&Observed) -> T) -> T {
    static SNAPSHOT: RwLock<Observed> = RwLock::new(Observed {
        supported: false,
        windows: Vec::new(),
        active: None,
    });
    static WATCH: OnceLock<()> = OnceLock::new();
    WATCH.get_or_init(|| {
        std::thread::spawn(|| loop {
            // Read first, so that a window that has just opened with the focus is listed too.
            let active = active_window().unwrap_or_default();
            let (supported, mut windows) = catalogue().unwrap_or_default();
            let system = observed_system_catalogue();
            windows.retain(|w| !system.iter().any(|s| s.id == w.id));
            windows.truncate(MAX_WINDOWS);
            *SNAPSHOT.write().unwrap_or_else(PoisonError::into_inner) = Observed {
                supported,
                windows,
                active,
            };
            std::thread::sleep(REFRESH);
        });
    });
    read(&SNAPSHOT.read().unwrap_or_else(PoisonError::into_inner))
}
