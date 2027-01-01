//! The menus, dialogs and tool windows that are shown together with a captured window.

use super::bounds::window_frame_bounds;
use super::catalogue::observed_catalogue;
use super::grouping::{vroid_class, vroid_dropdown_parent};
use super::shell::observed_system_catalogue;
use super::FocusWindow;
use crate::error::Result;
use crate::platform::x11::X11Link;
use std::collections::{HashMap, HashSet, VecDeque};
use x11rb::protocol::xproto::{AtomEnum, ConnectionExt as _, MapState, WindowClass};

/// How much of WM_CLASS is read, in units of four bytes.
const CLASS_WORDS: u32 = 128;

/// The rectangle that covers a window and its companions, as x, y, width and height. A companion
/// can extend beyond its owner; capture and input mapping both use this extent.
pub fn capture_bounds(base: (i32, i32, u32, u32), popups: &[FocusWindow]) -> (i32, i32, u32, u32) {
    let mut left = base.0;
    let mut top = base.1;
    let mut right = i64::from(base.0) + i64::from(base.2);
    let mut bottom = i64::from(base.1) + i64::from(base.3);
    for p in popups {
        left = left.min(p.x);
        top = top.min(p.y);
        right = right.max(i64::from(p.x) + i64::from(p.width));
        bottom = bottom.max(i64::from(p.y) + i64::from(p.height));
    }
    (
        left,
        top,
        (right - i64::from(left)) as u32,
        (bottom - i64::from(top)) as u32,
    )
}

/// A child separated from its parent by more than this share of the parent's extent is far.
/// The headset applies the same rule and must use the same value (`FarChildGap`).
const FAR_CHILD_GAP: f64 = 0.1;

/// Whether the gap between the windows exceeds [`FAR_CHILD_GAP`] of the size of the parent.
fn far_from(child: &FocusWindow, parent: (i32, i32, u32, u32)) -> bool {
    let (px, py, pw, ph) = (
        i64::from(parent.0),
        i64::from(parent.1),
        i64::from(parent.2),
        i64::from(parent.3),
    );
    let (cx, cy, cw, ch) = (
        i64::from(child.x),
        i64::from(child.y),
        i64::from(child.width),
        i64::from(child.height),
    );
    let gap_x = (px - cx - cw).max(cx - px - pw).max(0);
    let gap_y = (py - cy - ch).max(cy - py - ph).max(0);
    gap_x as f64 > pw as f64 * FAR_CHILD_GAP || gap_y as f64 > ph as f64 * FAR_CHILD_GAP
}

/// Put a submenu with the menu it opened from, if it names their common window instead.
///
/// Chromium does that for submenus at every level. One that lies beyond the edge of the window would
/// otherwise count as a separate far child. It keeps its named parent unless it is far from it, and
/// moves only to a menu below it in the stack that has the same parent and is near. `menus` tells
/// which of the `popups` are menus. Both are in stacking order, the lowest first.
pub(super) fn attach_submenus(
    popups: &mut [FocusWindow],
    menus: &[bool],
    owner: (i32, i32, u32, u32),
) {
    let bounds = |p: &FocusWindow| (p.x, p.y, p.width, p.height);
    let named: Vec<_> = popups.iter().map(|p| p.transient_for).collect();
    for i in 0..popups.len() {
        let parent = popups
            .iter()
            .find(|p| Some(p.id) == named[i])
            .map_or(owner, bounds);
        if !menus[i] || !far_from(&popups[i], parent) {
            continue;
        }
        let opened_from = (0..i).rev().find(|&j| {
            menus[j] && named[j] == named[i] && !far_from(&popups[i], bounds(&popups[j]))
        });
        if let Some(j) = opened_from {
            popups[i].transient_for = Some(popups[j].id);
        }
    }
}

/// Mark far children as detached and drop their descendants, which their own capture reports.
/// A distant child would otherwise stretch the owner's atlas and shrink both images.
pub fn detach_far_popups(owner: u32, bounds: (i32, i32, u32, u32), popups: &mut Vec<FocusWindow>) {
    let ids: HashSet<u32> = popups.iter().map(|p| p.id).collect();
    let parent_of = |p: &FocusWindow| {
        p.transient_for
            .filter(|id| *id != owner && ids.contains(id))
    };
    let mut result: Vec<FocusWindow> = Vec::new();
    // Windows whose children are still to be placed, from the owner (`None`) downwards.
    let mut parents = VecDeque::from([(None, bounds)]);
    while let Some((parent, rect)) = parents.pop_front() {
        for popup in popups.iter().filter(|p| parent_of(p) == parent) {
            if result.iter().any(|r| r.id == popup.id) {
                continue;
            }
            let mut child = popup.clone();
            child.detached = far_from(popup, rect);
            if !child.detached {
                parents.push_back((
                    Some(child.id),
                    (child.x, child.y, child.width, child.height),
                ));
            }
            result.push(child);
        }
    }
    *popups = result;
}

/// Sort windows from the bottom to the top of the screen. `root_children` is the stack of
/// top-level windows and `clients` the managed windows, both bottom first. A window under none of
/// the top-level windows is left out.
pub(super) fn order_by_stack(
    link: &X11Link,
    windows: impl IntoIterator<Item = u32>,
    root_children: &[u32],
    clients: &[u32],
) -> Vec<u32> {
    let rank = |ids: &[u32]| -> HashMap<u32, usize> {
        ids.iter().enumerate().map(|(i, id)| (*id, i)).collect()
    };
    let root_rank = rank(root_children);
    let client_rank = rank(clients);
    // The top-level window above every window visited so far.
    let mut ancestry = HashMap::<u32, u32>::new();
    let mut rows = Vec::new();
    for id in windows {
        let mut current = id;
        let mut path = Vec::new();
        let root = loop {
            if root_rank.contains_key(&current) {
                break Some(current);
            }
            if let Some(found) = ancestry.get(&current) {
                break Some(*found);
            }
            path.push(current);
            let parent = link
                .conn
                .query_tree(current)
                .ok()
                .and_then(|cookie| cookie.reply().ok())
                .map(|reply| reply.parent)
                .filter(|parent| *parent != current && *parent != 0 && *parent != link.root);
            match parent {
                Some(parent) => current = parent,
                None => break None,
            }
        };
        let Some(root) = root else { continue };
        for descendant in path {
            ancestry.insert(descendant, root);
        }
        let rank = client_rank.get(&id).copied().unwrap_or(root_rank[&root]);
        rows.push((root_rank[&root], rank, id));
    }
    rows.sort_by_key(|row| (row.0, row.1));
    rows.into_iter().map(|row| row.2).collect()
}

struct Atoms {
    pid: u32,
    transient: u32,
    kind: u32,
    normal: u32,
    dialog: u32,
    dock: u32,
    /// Window types of menus.
    menus: Vec<u32>,
    /// Window types that count as companions if they have an owner.
    companions: Vec<u32>,
    state: u32,
    hidden: u32,
}

impl Atoms {
    fn read(link: &X11Link) -> Result<Self> {
        let normal = link.atom(b"_NET_WM_WINDOW_TYPE_NORMAL")?;
        let dialog = link.atom(b"_NET_WM_WINDOW_TYPE_DIALOG")?;
        Ok(Self {
            pid: link.atom(b"_NET_WM_PID")?,
            transient: link.atom(b"WM_TRANSIENT_FOR")?,
            kind: link.atom(b"_NET_WM_WINDOW_TYPE")?,
            normal,
            dialog,
            dock: link.atom(b"_NET_WM_WINDOW_TYPE_DOCK")?,
            menus: vec![
                link.atom(b"_NET_WM_WINDOW_TYPE_POPUP_MENU")?,
                link.atom(b"_NET_WM_WINDOW_TYPE_DROPDOWN_MENU")?,
                link.atom(b"_NET_WM_WINDOW_TYPE_MENU")?,
                link.atom(b"_NET_WM_WINDOW_TYPE_COMBO")?,
            ],
            companions: vec![normal, dialog, link.atom(b"_NET_WM_WINDOW_TYPE_UTILITY")?],
            state: link.atom(b"_NET_WM_STATE")?,
            hidden: link.atom(b"_NET_WM_STATE_HIDDEN")?,
        })
    }
}

/// The search for the companions of one window, with what is the same for every candidate.
struct Search<'a> {
    link: &'a X11Link,
    atoms: Atoms,
    /// The captured window.
    client: u32,
    client_pid: Option<u32>,
    client_is_vroid: bool,
    /// A panel or popup of the desktop shell. Only menus are shown together with it.
    client_is_shell: bool,
    active: Option<u32>,
    /// Sampled up to half a second ago, so its windows may be gone. It knows the owners that
    /// `grouping` found.
    catalogue: Vec<FocusWindow>,
}

impl<'a> Search<'a> {
    fn new(link: &'a X11Link, client: u32) -> Result<Self> {
        let atoms = Atoms::read(link)?;
        let active = link.atom(b"_NET_ACTIVE_WINDOW")?;
        let kinds = link.values(client, atoms.kind, AtomEnum::ATOM)?;
        let mut search = Self {
            link,
            client,
            client_pid: None,
            client_is_vroid: false,
            client_is_shell: kinds.contains(&atoms.dock)
                || observed_system_catalogue()
                    .iter()
                    .any(|row| row.id == client),
            active: link.first_value(link.root, active, AtomEnum::WINDOW)?,
            catalogue: observed_catalogue().1,
            atoms,
        };
        search.client_pid = search.pid(client)?;
        search.client_is_vroid = search.is_vroid(client)?;
        Ok(search)
    }

    fn pid(&self, id: u32) -> Result<Option<u32>> {
        self.link
            .first_value(id, self.atoms.pid, AtomEnum::CARDINAL)
    }

    fn is_vroid(&self, id: u32) -> Result<bool> {
        let class = AtomEnum::WM_CLASS;
        let class = self.link.text(id, class, AtomEnum::STRING, CLASS_WORDS)?;
        Ok(vroid_class(&class))
    }

    /// The owner a window names, or else the one the catalogue found by a grouping rule.
    fn parent_of(&self, id: u32) -> Result<Option<u32>> {
        let named = self
            .link
            .first_value(id, self.atoms.transient, AtomEnum::WINDOW)?
            .filter(|parent| *parent != self.link.root && *parent != id);
        Ok(named.or_else(|| {
            self.catalogue
                .iter()
                .find(|row| row.id == id)
                .and_then(|row| row.transient_for)
        }))
    }

    /// Whether the chain of owners from `parent` upwards reaches the captured window. `id` is the
    /// window the chain started from; owners can form a loop.
    fn belongs_to_client(&self, id: u32, mut parent: Option<u32>) -> Result<bool> {
        let mut visited = HashSet::from([id]);
        while let Some(p) = parent {
            if p == self.client {
                return Ok(true);
            }
            if !visited.insert(p) {
                break;
            }
            parent = self.parent_of(p)?;
        }
        Ok(false)
    }

    /// Read a window if it is a companion of the captured one. Its `transient_for` is the window
    /// it is shown with.
    ///
    /// The flag tells whether it is a menu.
    fn companion(&self, id: u32) -> Result<Option<(FocusWindow, bool)>> {
        let (link, atoms) = (self.link, &self.atoms);
        let attrs = link.conn.get_window_attributes(id)?.reply()?;
        if attrs.map_state != MapState::VIEWABLE || attrs.class != WindowClass::INPUT_OUTPUT {
            return Ok(None);
        }
        let kinds = link.values(id, atoms.kind, AtomEnum::ATOM)?;
        let named_parent = self.parent_of(id)?;
        let owned = self.belongs_to_client(id, named_parent)?;
        let menu = kinds.iter().any(|kind| atoms.menus.contains(kind));
        if self.client_is_shell && !menu {
            return Ok(None);
        }
        let companion_kind =
            kinds.is_empty() || kinds.iter().any(|kind| atoms.companions.contains(kind));
        let managed_companion = !attrs.override_redirect
            && companion_kind
            && !link
                .values(id, atoms.state, AtomEnum::ATOM)?
                .contains(&atoms.hidden);
        let parent = if owned {
            named_parent.filter(|_| menu || attrs.override_redirect || managed_companion)
        } else if named_parent.is_some() {
            None
        } else if let Some(dialog) =
            self.vroid_dropdown_dialog(id, attrs.override_redirect, &kinds)?
        {
            Some(dialog)
        } else if menu {
            self.owner_of_nameless_menu(id)?
        } else {
            None
        };
        if parent.is_none() {
            return Ok(None);
        }
        let bounds = window_frame_bounds(link, id)?;
        Ok((bounds.width > 0 && bounds.height > 0).then(|| {
            let window = FocusWindow {
                transient_for: parent,
                ..FocusWindow::new(id, bounds)
            };
            (window, menu)
        }))
    }

    /// The dialog under a VRoid dropdown, or `None` if `id` is something else.
    fn vroid_dropdown_dialog(
        &self,
        id: u32,
        override_redirect: bool,
        kinds: &[u32],
    ) -> Result<Option<u32>> {
        if !self.client_is_vroid
            || !override_redirect
            || kinds != [self.atoms.normal]
            || self.client_pid.is_none()
            || !self.is_vroid(id)?
            || self.pid(id)? != self.client_pid
        {
            return Ok(None);
        }
        let popup = FocusWindow::new(id, window_frame_bounds(self.link, id)?);
        let is_dialog = |row: &FocusWindow| -> Result<bool> {
            Ok(self.belongs_to_client(id, Some(row.id))?
                && self
                    .link
                    .values(row.id, self.atoms.kind, AtomEnum::ATOM)?
                    .contains(&self.atoms.dialog)
                && self.pid(row.id)? == self.client_pid
                && self.is_vroid(row.id)?)
        };
        let dialogs: Vec<_> = self
            .catalogue
            .iter()
            // A window that is already gone is no candidate. It says nothing about the others.
            .filter(|row| is_dialog(row).unwrap_or(false))
            .cloned()
            .collect();
        Ok(vroid_dropdown_parent(&popup, &dialogs))
    }

    /// Some toolkits leave the owner of a context menu unset. It then belongs to the active window,
    /// if that is part of the captured group and of the same process.
    fn owner_of_nameless_menu(&self, id: u32) -> Result<Option<u32>> {
        let Some(active) = self.active else {
            return Ok(None);
        };
        if !self.belongs_to_client(id, Some(active))? {
            return Ok(None);
        }
        let active_pid = if active == self.client {
            self.client_pid
        } else {
            self.pid(active)?
        };
        let menu_pid = self.pid(id)?;
        Ok((active_pid.is_some() && active_pid == menu_pid).then_some(active))
    }
}

/// Find the visible companions of a window, bottom first. They are captured into the same image as
/// the window itself.
///
/// A companion has a chain of owners that leads to the window, or is covered by one of the two
/// exceptions in [`Search`]. The same process or application class alone never qualifies.
pub fn window_popups(link: &X11Link, client: u32) -> Result<Vec<FocusWindow>> {
    let search = Search::new(link, client)?;
    let stacking = link.atom(b"_NET_CLIENT_LIST_STACKING")?;
    let clients = link.values(link.root, stacking, AtomEnum::WINDOW)?;
    let tree = link.conn.query_tree(link.root)?.reply()?;
    let mut candidates: HashSet<u32> = tree
        .children
        .iter()
        .chain(clients.iter())
        .copied()
        .collect();
    candidates.remove(&link.root);
    candidates.remove(&client);
    let (mut popups, menus): (Vec<_>, Vec<_>) =
        order_by_stack(link, candidates, &tree.children, &clients)
            .into_iter()
            .filter_map(|id| search.companion(id).ok().flatten())
            .unzip();
    if menus.contains(&true) {
        let owner = window_frame_bounds(link, client)?;
        attach_submenus(
            &mut popups,
            &menus,
            (owner.x, owner.y, owner.width, owner.height),
        );
    }
    Ok(popups)
}

/// Find the owner of a companion that is not in the catalogue itself, together with the companion.
/// Only `owners` are considered, or only the `preferred` one of them.
pub fn owned_popup(
    link: &X11Link,
    id: u32,
    owners: &[FocusWindow],
    preferred: Option<u32>,
) -> Option<(u32, FocusWindow)> {
    owners
        .iter()
        .filter(|owner| preferred.is_none_or(|id| id == owner.id))
        .find_map(|owner| {
            window_popups(link, owner.id)
                .ok()?
                .into_iter()
                .find(|popup| popup.id == id)
                .map(|popup| (owner.id, popup))
        })
}
