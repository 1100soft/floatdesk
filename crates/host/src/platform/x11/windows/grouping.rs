//! Rules for applications whose secondary windows do not name their owner.
//!
//! X11 has WM_TRANSIENT_FOR for this, and an explicit owner always wins. Each rule here covers one
//! application that does not set it. A rule links a window only if exactly one owner is possible:
//! a wrong link would pull an independent window into another one.

use super::FocusWindow;
use crate::error::Result;
use crate::platform::x11::X11Link;
use x11rb::protocol::xproto::AtomEnum;

/// Read lengths in units of four bytes.
const CLASS_WORDS: u32 = 64;
const ROLE_WORDS: u32 = 32;
const TITLE_WORDS: u32 = 256;

/// Whether `outer` is larger than `inner` in both directions and contains it.
fn encloses(outer: &FocusWindow, inner: &FocusWindow) -> bool {
    outer.width > inner.width
        && outer.height > inner.height
        && outer.x <= inner.x
        && outer.y <= inner.y
        && right(outer) >= right(inner)
        && bottom(outer) >= bottom(inner)
}

fn right(window: &FocusWindow) -> i64 {
    i64::from(window.x) + i64::from(window.width)
}

fn bottom(window: &FocusWindow) -> i64 {
    i64::from(window.y) + i64::from(window.height)
}

/// The only item, or `None` if there are none or several.
fn only<T>(mut items: impl Iterator<Item = T>) -> Option<T> {
    let item = items.next()?;
    items.next().is_none().then_some(item)
}

/// Whether a WM_CLASS value belongs to VRoid Studio, which runs under Wine.
pub(super) fn vroid_class(value: &[u8]) -> bool {
    value
        .split(|b| *b == 0)
        .any(|part| part == b"steam_app_1486350")
}

/// The dialog of VRoid's location dropdown, which has neither an owner nor a menu type.
pub(super) fn vroid_dropdown_parent(
    popup: &FocusWindow,
    candidates: &[FocusWindow],
) -> Option<u32> {
    only(candidates.iter().filter(|parent| encloses(parent, popup))).map(|parent| parent.id)
}

/// Thunderbird names its compose window by role and shares a client leader with the main window.
/// Rows are window, client leader and WM_WINDOW_ROLE; links are child and owner.
pub(super) fn thunderbird_compose_links(roles: &[(u32, u32, Vec<u8>)]) -> Vec<(u32, u32)> {
    roles
        .iter()
        .filter(|(_, _, role)| role == b"Msgcompose")
        .filter_map(|(id, leader, _)| {
            let mains = roles
                .iter()
                .filter(|(_, group, role)| group == leader && role == b"3pane");
            only(mains).map(|main| (*id, main.0))
        })
        .collect()
}

/// What a window of the Brave browser is. Popups of extensions are windows of their own there.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum BraveWindowRole {
    Browser,
    ExtensionPopup,
    BitwardenPopup,
}

/// Classify a Brave window by the first WM_CLASS field and its role.
pub(super) fn brave_window_role(instance: &[u8], role: &[u8]) -> Option<BraveWindowRole> {
    match role {
        b"browser" => Some(BraveWindowRole::Browser),
        b"pop-up" if instance == b"crx_nngceckbapebfimnlniiiahkandclblb" => {
            Some(BraveWindowRole::BitwardenPopup)
        }
        b"pop-up" if instance.starts_with(b"crx_") => Some(BraveWindowRole::ExtensionPopup),
        _ => None,
    }
}

/// Link extension popups to the browser window of the same process that contains them. Chromium
/// gives independent app windows the same role, so position has to decide. Rows are window,
/// process and role; links are child and owner.
pub(super) fn brave_extension_links(
    windows: &[(FocusWindow, u32, BraveWindowRole)],
) -> Vec<(u32, u32)> {
    windows
        .iter()
        .filter_map(|(popup, pid, role)| {
            if *role == BraveWindowRole::Browser || popup.transient_for.is_some() {
                return None;
            }
            let browsers = || {
                windows.iter().filter_map(|(owner, owner_pid, role)| {
                    (*role == BraveWindowRole::Browser && owner_pid == pid).then_some(owner)
                })
            };
            let mut containing = browsers().filter(|owner| encloses(owner, popup));
            if let Some(owner) = containing.next() {
                return containing.next().is_none().then_some((popup.id, owner.id));
            }
            if *role != BraveWindowRole::BitwardenPopup {
                return None;
            }
            // Bitwarden places an extension popout 15 px inside the sender's right
            // edge and 90 px below its top. A short browser can leave it overhanging
            // below. Allow for the window manager's frame in the anchor comparison.
            let anchored = browsers().filter(|owner| {
                owner.width > popup.width
                    && popup.x >= owner.x
                    && i64::from(popup.y) < bottom(owner)
                    && bottom(popup) > bottom(owner)
                    && (right(owner) - right(popup) - 15).abs() <= 32
                    && (i64::from(popup.y) - i64::from(owner.y) - 90).abs() <= 32
            });
            only(anchored).map(|owner| (popup.id, owner.id))
        })
        .collect()
}

/// Whether a title is that of Blender's main window, `... Blender <major>.<minor>`.
pub(super) fn blender_main_title(title: &[u8]) -> bool {
    let title = String::from_utf8_lossy(title);
    title.rsplit_once("Blender ").is_some_and(|(_, version)| {
        let mut parts = version.trim().split('.');
        let mut number = || {
            parts
                .next()
                .is_some_and(|part| !part.is_empty() && part.bytes().all(|b| b.is_ascii_digit()))
        };
        number() && number()
    })
}

/// Link Blender's Preferences and other secondary windows to the main window of the same process.
/// Rows are window, process and whether it is a main window; links are child and owner.
pub(super) fn blender_secondary_links(windows: &[(u32, u32, bool)]) -> Vec<(u32, u32)> {
    windows
        .iter()
        .filter(|(_, _, main)| !main)
        .filter_map(|(id, pid, _)| {
            let mains = windows
                .iter()
                .filter(|(_, owner_pid, main)| *main && owner_pid == pid);
            only(mains).map(|main| (*id, main.0))
        })
        .collect()
}

/// What the rules need to know about the windows of one catalogue.
#[derive(Default)]
pub(super) struct WindowGroupingSnapshot {
    pub(super) thunderbird_roles: Vec<(u32, u32, Vec<u8>)>,
    pub(super) brave_roles: Vec<(FocusWindow, u32, BraveWindowRole)>,
    pub(super) blender_windows: Vec<(u32, u32, bool)>,
}

impl WindowGroupingSnapshot {
    /// Set the owner of every window that a rule links and that names none itself.
    pub(super) fn apply(&self, windows: &mut [FocusWindow]) {
        for (child, owner) in thunderbird_compose_links(&self.thunderbird_roles)
            .into_iter()
            .chain(brave_extension_links(&self.brave_roles))
            .chain(blender_secondary_links(&self.blender_windows))
        {
            if let Some(row) = windows.iter_mut().find(|row| row.id == child) {
                row.transient_for.get_or_insert(owner);
            }
        }
    }

    /// Read what the rules need about one window. A property that cannot be read leaves the window
    /// out of its rule.
    pub(super) fn read(&mut self, link: &X11Link, atoms: &GroupingAtoms, window: &FocusWindow) {
        let id = window.id;
        let class = AtomEnum::WM_CLASS;
        let Ok(class) = link.text(id, class, AtomEnum::STRING, CLASS_WORDS) else {
            return;
        };
        // A missing process or leader is reported as 0 or not at all.
        let number = |property, kind| {
            let value = link.first_value(id, property, kind).ok().flatten();
            value.filter(|value| *value != 0)
        };
        let role = || link.text(id, atoms.role, AtomEnum::STRING, ROLE_WORDS).ok();
        let mut fields = class.split(|byte| *byte == 0);
        if fields.clone().any(|field| {
            field.eq_ignore_ascii_case(b"thunderbird")
                || field.eq_ignore_ascii_case(b"thunderbird_thunderbird")
        }) {
            if let (Some(group), Some(role)) = (number(atoms.leader, AtomEnum::WINDOW), role()) {
                self.thunderbird_roles.push((id, group, role));
            }
        }
        let instance = fields.next().unwrap_or_default();
        let class = fields.next().unwrap_or_default();
        let pid = || number(atoms.pid, AtomEnum::CARDINAL);
        if class.eq_ignore_ascii_case(b"brave-browser") {
            let role = role().and_then(|role| brave_window_role(instance, &role));
            if let Some((role, pid)) = role.and_then(|role| Some((role, pid()?))) {
                self.brave_roles.push((window.clone(), pid, role));
            }
        }
        if class == b"Blender" && window.transient_for.is_none() {
            if let Some(pid) = pid() {
                let title = link
                    .text(id, AtomEnum::WM_NAME, AtomEnum::ANY, TITLE_WORDS)
                    .unwrap_or_default();
                self.blender_windows
                    .push((id, pid, blender_main_title(&title)));
            }
        }
    }
}

/// The properties [`WindowGroupingSnapshot::read`] uses.
pub(super) struct GroupingAtoms {
    role: u32,
    leader: u32,
    pid: u32,
}

impl GroupingAtoms {
    pub(super) fn read(link: &X11Link) -> Result<Self> {
        Ok(Self {
            role: link.atom(b"WM_WINDOW_ROLE")?,
            leader: link.atom(b"WM_CLIENT_LEADER")?,
            pid: link.atom(b"_NET_WM_PID")?,
        })
    }
}
