//! Rules as unit tests, and window handling on private displays.

use super::bounds::client_geometry_from_presented;
use super::companions::{attach_submenus, order_by_stack};
use super::grouping::*;
use super::shell::dock_content_bounds;
use super::*;
use crate::platform::x11::X11Link;
use x11rb::connection::Connection as _;
use x11rb::protocol::xproto::{
    AtomEnum, ClientMessageEvent, ConnectionExt as _, EventMask, MapState,
};

#[test]
fn unbelievable_frame_extents_do_not_overflow() {
    // Any client can write this property, so the values are not trustworthy.
    assert_eq!(
        client_geometry_from_presented(10, 20, 300, 200, &[u32::MAX, 1, 0, 0]),
        (i32::MAX, 20, 1, 200)
    );
    assert_eq!(
        client_geometry_from_presented(10, 20, 300, 200, &[2, 3, u32::MAX, u32::MAX]),
        (12, i32::MAX, 295, 1)
    );
}

#[test]
fn presented_frame_geometry_round_trips_to_client_moveresize() {
    assert_eq!(
        client_geometry_from_presented(100, 172, 1280, 828, &[0, 0, 28, 0]),
        (100, 200, 1280, 800)
    );
    assert_eq!(
        client_geometry_from_presented(40, 50, 200, 160, &[]),
        (40, 50, 200, 160)
    );
    assert_eq!(
        client_geometry_from_presented(40, 50, 200, 160, &[0, 0, 0, 0]),
        (40, 50, 200, 160)
    );
    assert_eq!(
        client_geometry_from_presented(10, 20, 4, 4, &[8, 8, 8, 8]),
        (18, 28, 1, 1)
    );
}

#[test]
fn vroid_dropdown_requires_unique_containing_dialog() {
    assert!(vroid_class(b"steam_app_1486350\0steam_app_1486350\0"));
    assert!(!vroid_class(b"steam_app_14863500\0other\0"));
    let row = |id, x, y, width, height| FocusWindow {
        id,
        x,
        y,
        width,
        height,
        panel: false,
        transient_for: None,
        modal: false,
        detached: false,
    };
    let dropdown = row(3, 3864, 2423, 198, 162);
    let dialog = row(2, 3790, 2396, 420, 239);
    assert_eq!(
        vroid_dropdown_parent(&dropdown, std::slice::from_ref(&dialog)),
        Some(2)
    );
    assert_eq!(
        vroid_dropdown_parent(&dropdown, &[dialog.clone(), dialog.clone()]),
        None
    );
    assert_eq!(
        vroid_dropdown_parent(&dropdown, &[dialog.clone(), row(4, 0, 0, 100, 100)]),
        Some(2)
    );
    assert_eq!(
        vroid_dropdown_parent(&dropdown, &[dialog.clone(), row(4, 3800, 2400, 400, 220)]),
        None
    );
    assert_eq!(
        vroid_dropdown_parent(&dropdown, &[row(4, 0, 0, 100, 100)]),
        None
    );
}

/// A VRoid window with a dialog, a dropdown over the dialog that names no owner, and one more
/// window for the test to destroy. Returns their ids once the catalogue lists them.
fn vroid_windows(link: &X11Link) -> [u32; 4] {
    use x11rb::protocol::xproto::{CreateWindowAux, PropMode, WindowClass};
    use x11rb::wrapper::ConnectionExt as _;
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    let screen = &link.conn.setup().roots[link.screen];
    let owner = link.conn.generate_id().unwrap();
    let dialog = link.conn.generate_id().unwrap();
    let popup = link.conn.generate_id().unwrap();
    let vanishing = link.conn.generate_id().unwrap();
    for (id, x, y, w, h, redirect) in [
        (owner, 0, 0, 800, 600, 0),
        (dialog, 100, 100, 420, 239, 0),
        (popup, 174, 127, 198, 162, 1),
        (vanishing, 900, 700, 50, 50, 0),
    ] {
        link.conn
            .create_window(
                screen.root_depth,
                id,
                screen.root,
                x,
                y,
                w,
                h,
                0,
                WindowClass::INPUT_OUTPUT,
                screen.root_visual,
                &CreateWindowAux::new().override_redirect(redirect),
            )
            .unwrap()
            .check()
            .unwrap();
        link.conn
            .change_property8(
                PropMode::REPLACE,
                id,
                AtomEnum::WM_CLASS,
                AtomEnum::STRING,
                b"steam_app_1486350\0steam_app_1486350\0",
            )
            .unwrap()
            .check()
            .unwrap();
        link.conn
            .change_property32(
                PropMode::REPLACE,
                id,
                link.atom(b"_NET_WM_PID").unwrap(),
                AtomEnum::CARDINAL,
                &[42],
            )
            .unwrap()
            .check()
            .unwrap();
        link.conn.map_window(id).unwrap().check().unwrap();
    }
    let stacking = link.atom(b"_NET_CLIENT_LIST_STACKING").unwrap();
    let active = link.atom(b"_NET_ACTIVE_WINDOW").unwrap();
    link.conn
        .change_property32(
            PropMode::REPLACE,
            link.root,
            link.atom(b"_NET_SUPPORTED").unwrap(),
            AtomEnum::ATOM,
            &[stacking, active],
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn
        .change_property32(
            PropMode::REPLACE,
            link.root,
            stacking,
            AtomEnum::WINDOW,
            &[owner, dialog, vanishing],
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn
        .change_property32(
            PropMode::REPLACE,
            dialog,
            AtomEnum::WM_TRANSIENT_FOR,
            AtomEnum::WINDOW,
            &[owner],
        )
        .unwrap()
        .check()
        .unwrap();
    for (id, kind) in [
        (dialog, b"_NET_WM_WINDOW_TYPE_DIALOG".as_slice()),
        (popup, b"_NET_WM_WINDOW_TYPE_NORMAL".as_slice()),
    ] {
        link.conn
            .change_property32(
                PropMode::REPLACE,
                id,
                link.atom(b"_NET_WM_WINDOW_TYPE").unwrap(),
                AtomEnum::ATOM,
                &[link.atom(kind).unwrap()],
            )
            .unwrap()
            .check()
            .unwrap();
    }
    link.conn
        .change_property32(
            PropMode::REPLACE,
            link.root,
            active,
            AtomEnum::WINDOW,
            &[dialog],
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn.flush().unwrap();
    for _ in 0..30 {
        if observed_catalogue().1.iter().any(|w| w.id == vanishing)
            && observed_active_window() == Some(dialog)
        {
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(50));
    }
    [owner, dialog, popup, vanishing]
}

#[test]
#[ignore = "requires a private synthetic X display"]
fn vroid_dropdown_is_discovered_under_its_dialog() {
    use x11rb::protocol::xproto::PropMode;
    use x11rb::wrapper::ConnectionExt as _;
    let link = X11Link::open().unwrap();
    let [owner, dialog, popup, _] = vroid_windows(&link);
    assert_eq!(observed_active_window(), Some(dialog));
    let rows = window_popups(&link, owner).unwrap();
    assert_eq!(
        rows.iter()
            .find(|w| w.id == popup)
            .and_then(|w| w.transient_for),
        Some(dialog)
    );
    link.conn
        .change_property32(
            PropMode::REPLACE,
            popup,
            link.atom(b"_NET_WM_PID").unwrap(),
            AtomEnum::CARDINAL,
            &[43],
        )
        .unwrap()
        .check()
        .unwrap();
    assert!(window_popups(&link, owner)
        .unwrap()
        .iter()
        .all(|w| w.id != popup));
}

/// The catalogue is sampled, so it can still list a window that is already gone. That must not
/// hide the dropdown of another window.
#[test]
#[ignore = "requires a private synthetic X display"]
fn vanished_window_does_not_hide_the_vroid_dropdown() {
    let link = X11Link::open().unwrap();
    let [owner, dialog, popup, vanishing] = vroid_windows(&link);
    link.conn
        .destroy_window(vanishing)
        .unwrap()
        .check()
        .unwrap();
    let rows = window_popups(&link, owner).unwrap();
    assert!(
        observed_catalogue().1.iter().any(|w| w.id == vanishing),
        "the catalogue was sampled again, so this run proves nothing"
    );
    assert_eq!(
        rows.iter()
            .find(|w| w.id == popup)
            .and_then(|w| w.transient_for),
        Some(dialog)
    );
}

#[test]
#[ignore = "requires a private synthetic X display"]
fn companion_windows_follow_x11_bottom_to_top_order() {
    use x11rb::protocol::xproto::{CreateWindowAux, PropMode, WindowClass};
    use x11rb::wrapper::ConnectionExt as _;
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    let link = X11Link::open().unwrap();
    let screen = &link.conn.setup().roots[link.screen];
    let owner = link.conn.generate_id().unwrap();
    let lower = link.conn.generate_id().unwrap();
    let upper = link.conn.generate_id().unwrap();
    let menu = link.atom(b"_NET_WM_WINDOW_TYPE_POPUP_MENU").unwrap();
    for (id, x, y) in [(owner, 100, 100), (lower, 100, 100), (upper, 140, 120)] {
        link.conn
            .create_window(
                screen.root_depth,
                id,
                screen.root,
                x,
                y,
                200,
                120,
                0,
                WindowClass::INPUT_OUTPUT,
                screen.root_visual,
                &CreateWindowAux::new().override_redirect(u32::from(id != owner)),
            )
            .unwrap()
            .check()
            .unwrap();
        link.conn.map_window(id).unwrap().check().unwrap();
    }
    let stacking = link.atom(b"_NET_CLIENT_LIST_STACKING").unwrap();
    let active = link.atom(b"_NET_ACTIVE_WINDOW").unwrap();
    link.conn
        .change_property32(
            PropMode::REPLACE,
            link.root,
            link.atom(b"_NET_SUPPORTED").unwrap(),
            AtomEnum::ATOM,
            &[stacking, active],
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn
        .change_property32(
            PropMode::REPLACE,
            link.root,
            stacking,
            AtomEnum::WINDOW,
            &[owner],
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn
        .change_property32(
            PropMode::REPLACE,
            link.root,
            active,
            AtomEnum::WINDOW,
            &[owner],
        )
        .unwrap()
        .check()
        .unwrap();
    for id in [lower, upper] {
        link.conn
            .change_property32(
                PropMode::REPLACE,
                id,
                AtomEnum::WM_TRANSIENT_FOR,
                AtomEnum::WINDOW,
                &[owner],
            )
            .unwrap()
            .check()
            .unwrap();
        link.conn
            .change_property32(
                PropMode::REPLACE,
                id,
                link.atom(b"_NET_WM_WINDOW_TYPE").unwrap(),
                AtomEnum::ATOM,
                &[menu],
            )
            .unwrap()
            .check()
            .unwrap();
    }
    link.conn.flush().unwrap();
    let rows = window_popups(&link, owner).unwrap();
    assert_eq!(
        rows.iter().map(|row| row.id).collect::<Vec<_>>(),
        vec![lower, upper]
    );
    let roots = link
        .conn
        .query_tree(link.root)
        .unwrap()
        .reply()
        .unwrap()
        .children;
    assert_eq!(
        order_by_stack(&link, [upper, lower], &roots, &[]),
        vec![lower, upper]
    );
    raise_owned_popup(owner, lower, 150, 150).unwrap();
    assert_eq!(
        window_popups(&link, owner)
            .unwrap()
            .iter()
            .map(|row| row.id)
            .collect::<Vec<_>>(),
        vec![upper, lower]
    );
}

#[test]
#[ignore = "requires a private synthetic X display"]
fn uncatalogued_popup_requires_live_explicit_owner() {
    use x11rb::protocol::xproto::{CreateWindowAux, PropMode, WindowClass};
    use x11rb::wrapper::ConnectionExt as _;
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    let link = X11Link::open().unwrap();
    let screen = &link.conn.setup().roots[link.screen];
    let owner = link.conn.generate_id().unwrap();
    let child = link.conn.generate_id().unwrap();
    let nested = link.conn.generate_id().unwrap();
    let unrelated = link.conn.generate_id().unwrap();
    for id in [owner, child, nested, unrelated] {
        link.conn
            .create_window(
                screen.root_depth,
                id,
                screen.root,
                0,
                0,
                80,
                60,
                0,
                WindowClass::INPUT_OUTPUT,
                screen.root_visual,
                &CreateWindowAux::new().override_redirect(1),
            )
            .unwrap()
            .check()
            .unwrap();
        link.conn.map_window(id).unwrap().check().unwrap();
    }
    link.conn
        .change_property32(
            PropMode::REPLACE,
            child,
            AtomEnum::WM_TRANSIENT_FOR,
            AtomEnum::WINDOW,
            &[owner],
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn
        .change_property32(
            PropMode::REPLACE,
            nested,
            AtomEnum::WM_TRANSIENT_FOR,
            AtomEnum::WINDOW,
            &[child],
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn.flush().unwrap();
    let roots = vec![FocusWindow {
        id: owner,
        x: 0,
        y: 0,
        width: 80,
        height: 60,
        panel: false,
        transient_for: None,
        modal: false,
        detached: false,
    }];
    assert_eq!(
        owned_popup(&link, child, &roots, None)
            .unwrap()
            .1
            .transient_for,
        Some(owner)
    );
    assert_eq!(
        owned_popup(&link, nested, &roots, Some(owner))
            .unwrap()
            .1
            .transient_for,
        Some(child)
    );
    assert!(owned_popup(&link, unrelated, &roots, None).is_none());
    assert!(owned_popup(&link, child, &[], None).is_none());
    link.conn.unmap_window(child).unwrap().check().unwrap();
    assert!(owned_popup(&link, child, &roots, Some(owner)).is_none());
}

#[test]
fn blender_secondary_windows_join_the_only_main_window() {
    assert!(blender_main_title(
        "(Unsaved) \u{2014} Blender 5.3.0".as_bytes()
    ));
    assert!(!blender_main_title(b"Preferences"));
    assert!(!blender_main_title(b"Blender Render"));
    let windows = [(1, 10, true), (2, 10, false), (3, 11, false)];
    assert_eq!(blender_secondary_links(&windows), vec![(2, 1)]);
    let two_mains = [(1, 10, true), (4, 10, true), (2, 10, false)];
    assert!(blender_secondary_links(&two_mains).is_empty());
}

#[test]
fn far_children_leave_the_owner_atlas_with_their_descendants() {
    let child = |id, x, y, width, height, parent| FocusWindow {
        id,
        x,
        y,
        width,
        height,
        panel: false,
        transient_for: Some(parent),
        modal: false,
        detached: false,
    };
    let owner = (4236, 586, 838, 492);
    let mut popups = vec![
        child(5, 4300, 700, 200, 120, 4),
        child(4, 89, 36, 640, 480, 1),
        child(2, 4500, 600, 300, 400, 1),
        child(3, 4790, 650, 200, 200, 2),
        child(6, 4236, 1140, 200, 100, 1),
        child(7, 4236, 1060, 200, 100, 1),
    ];
    detach_far_popups(1, owner, &mut popups);
    let flags: Vec<_> = popups.iter().map(|p| (p.id, p.detached)).collect();
    assert_eq!(
        flags,
        vec![(4, true), (2, false), (6, true), (7, false), (3, false)]
    );
    let mut cycle = vec![child(8, 0, 0, 10, 10, 9), child(9, 0, 0, 10, 10, 8)];
    detach_far_popups(1, owner, &mut cycle);
    assert!(cycle.is_empty());
}

#[test]
fn far_submenu_belongs_to_the_menu_it_opened_from() {
    let popup = |id, x, y, width, height, parent| FocusWindow {
        id,
        x,
        y,
        width,
        height,
        panel: false,
        transient_for: Some(parent),
        modal: false,
        detached: false,
    };
    // Recorded from Brave, which names the browser (1) for the menu and its submenu.
    let owner = (2560, 1078, 838, 522);
    let menu = popup(2, 3314, 808, 447, 541, 1);
    let submenu = popup(3, 3761, 1132, 243, 136, 1);
    let deeper = popup(4, 4004, 1200, 200, 100, 1);
    let parents = |rows: &[FocusWindow], menus: &[bool]| -> Vec<_> {
        let mut rows = rows.to_vec();
        attach_submenus(&mut rows, menus, owner);
        rows.iter().map(|row| row.transient_for.unwrap()).collect()
    };
    let chain = [menu.clone(), submenu.clone(), deeper.clone()];
    assert_eq!(parents(&chain, &[true; 3]), [1, 2, 3]);
    let mut attached = chain.to_vec();
    attach_submenus(&mut attached, &[true; 3], owner);
    detach_far_popups(1, owner, &mut attached);
    assert_eq!(attached.len(), 3);
    assert!(attached.iter().all(|row| !row.detached));
    // Dialogs, and a menu that is near no other one, stay with the window they name.
    assert_eq!(parents(&chain, &[true, false, false]), [1, 1, 1]);
    assert_eq!(parents(&[menu.clone(), deeper], &[true; 2]), [1, 1]);
    // A menu near its window stays there, and one with another parent is not taken over.
    let near = popup(5, 3300, 1300, 200, 100, 1);
    assert_eq!(parents(&[menu.clone(), near], &[true; 2]), [1, 1]);
    let other = popup(3, 3761, 1132, 243, 136, 9);
    assert_eq!(parents(&[menu, other], &[true; 2]), [1, 9]);
}

#[test]
fn brave_popup_requires_an_unambiguous_containing_window() {
    let row = |id, x, y, width, height| FocusWindow {
        id,
        x,
        y,
        width,
        height,
        panel: false,
        transient_for: None,
        modal: false,
        detached: false,
    };
    let mut windows = vec![
        (row(1, 0, 0, 854, 533), 5, BraveWindowRole::Browser),
        (row(2, 1706, 2133, 854, 533), 5, BraveWindowRole::Browser),
        (
            row(3, 4236, 1078, 838, 522),
            5,
            BraveWindowRole::ExtensionPopup,
        ),
        (
            row(4, 1800, 2200, 400, 400),
            5,
            BraveWindowRole::ExtensionPopup,
        ),
    ];
    assert_eq!(brave_extension_links(&windows), vec![(4, 2)]);
    windows.push((row(5, 1710, 2140, 854, 533), 5, BraveWindowRole::Browser));
    assert!(brave_extension_links(&windows).is_empty());

    let mut anchored = vec![
        (row(10, 100, 100, 800, 500), 5, BraveWindowRole::Browser),
        (
            row(11, 585, 190, 300, 570),
            5,
            BraveWindowRole::BitwardenPopup,
        ),
        (
            row(12, 585, 190, 300, 570),
            5,
            BraveWindowRole::ExtensionPopup,
        ),
        (
            row(13, 585, 190, 300, 570),
            6,
            BraveWindowRole::BitwardenPopup,
        ),
    ];
    assert_eq!(brave_extension_links(&anchored), vec![(11, 10)]);
    anchored[1].0.transient_for = Some(99);
    assert!(brave_extension_links(&anchored).is_empty());
    anchored[1].0.transient_for = None;
    anchored.push((row(14, 101, 101, 800, 500), 5, BraveWindowRole::Browser));
    assert!(brave_extension_links(&anchored).is_empty());
    assert!(brave_window_role(b"bitwarden", b"browser-window").is_none());
}

#[test]
fn compose_requires_a_unique_matching_thunderbird_leader() {
    let mut roles = vec![
        (1, 10, b"3pane".to_vec()),
        (2, 10, b"Msgcompose".to_vec()),
        (3, 11, b"Msgcompose".to_vec()),
        (4, 10, b"MessageWindow".to_vec()),
    ];
    assert_eq!(thunderbird_compose_links(&roles), vec![(2, 1)]);
    roles.push((5, 10, b"3pane".to_vec()));
    assert!(thunderbird_compose_links(&roles).is_empty());
}
#[test]
fn ordered_grouping_preserves_explicit_and_standalone_ownership() {
    let row = |id, x, y, width, height, transient_for| FocusWindow {
        id,
        x,
        y,
        width,
        height,
        panel: false,
        transient_for,
        modal: false,
        detached: false,
    };
    let mut windows = vec![
        row(1, 0, 0, 800, 600, None),
        row(2, 100, 100, 400, 300, None),
        row(3, 100, 100, 400, 300, Some(99)),
        row(4, 0, 0, 800, 600, None),
        row(5, 100, 100, 300, 250, None),
        row(6, 1500, 100, 600, 400, None),
        row(7, 100, 100, 300, 250, None),
        row(8, 0, 0, 800, 600, None),
        row(9, 100, 100, 300, 250, None),
    ];
    let grouping = WindowGroupingSnapshot {
        thunderbird_roles: vec![
            (1, 10, b"3pane".to_vec()),
            (2, 10, b"Msgcompose".to_vec()),
            (3, 10, b"Msgcompose".to_vec()),
        ],
        brave_roles: vec![
            (windows[3].clone(), 20, BraveWindowRole::Browser),
            (windows[4].clone(), 20, BraveWindowRole::ExtensionPopup),
            // A detached ChatGPT top-level window uses the same popup role.
            (windows[5].clone(), 20, BraveWindowRole::ExtensionPopup),
        ],
        blender_windows: vec![(8, 30, true), (9, 30, false)],
    };
    // The standalone password manager is not a recognized extension popup.
    assert!(brave_window_role(b"bitwarden", b"browser-window").is_none());
    grouping.apply(&mut windows);
    assert_eq!(
        windows
            .iter()
            .map(|row| row.transient_for)
            .collect::<Vec<_>>(),
        vec![
            None,
            Some(1),
            Some(99),
            None,
            Some(4),
            None,
            None,
            None,
            Some(8)
        ]
    );
}

use x11rb::protocol::xproto::{CreateWindowAux, PropMode, WindowClass};
use x11rb::wrapper::ConnectionExt as _;
#[test]
#[ignore = "private Xvfb/KWin only"]
fn taskbar_preview_private_kwin() {
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    let link = X11Link::open().unwrap();
    let create_tooltip = |class: &[u8], width, height| {
        let id = link.conn.generate_id().unwrap();
        link.conn
            .create_window(
                x11rb::COPY_DEPTH_FROM_PARENT,
                id,
                link.root,
                40,
                40,
                width,
                height,
                0,
                WindowClass::INPUT_OUTPUT,
                0,
                &CreateWindowAux::new().override_redirect(1),
            )
            .unwrap()
            .check()
            .unwrap();
        link.conn
            .change_property8(
                PropMode::REPLACE,
                id,
                link.atom(b"WM_CLASS").unwrap(),
                AtomEnum::STRING,
                class,
            )
            .unwrap()
            .check()
            .unwrap();
        link.conn
            .change_property32(
                PropMode::REPLACE,
                id,
                link.atom(b"_NET_WM_WINDOW_TYPE").unwrap(),
                AtomEnum::ATOM,
                &[link.atom(b"_NET_WM_WINDOW_TYPE_TOOLTIP").unwrap()],
            )
            .unwrap()
            .check()
            .unwrap();
        link.conn.map_window(id).unwrap().check().unwrap();
        id
    };
    let preview = create_tooltip(b"plasmashell\0plasmashell\0", 280, 160);
    let text = create_tooltip(b"plasmashell\0plasmashell\0", 120, 28);
    let unrelated = create_tooltip(b"unrelated\0unrelated\0", 280, 160);
    let catalogue = system_catalogue().unwrap();
    assert!(catalogue
        .iter()
        .any(|w| w.id == preview && !w.panel && w.width == 280 && w.height == 160));
    assert!(!catalogue.iter().any(|w| w.id == text || w.id == unrelated));
    // A submenu names the menu it opened from. A parent that is not listed is left out.
    let submenu = create_tooltip(b"plasmashell\0plasmashell\0", 200, 120);
    let set_parent = |id: u32, parent: u32| {
        link.conn
            .change_property32(
                PropMode::REPLACE,
                id,
                link.atom(b"WM_TRANSIENT_FOR").unwrap(),
                AtomEnum::WINDOW,
                &[parent],
            )
            .unwrap()
            .check()
            .unwrap();
    };
    let parent_of = |id: u32| {
        let rows = system_catalogue().unwrap();
        rows.iter().find(|w| w.id == id).unwrap().transient_for
    };
    set_parent(submenu, preview);
    assert_eq!(parent_of(submenu), Some(preview));
    assert_eq!(parent_of(preview), None);
    set_parent(submenu, unrelated);
    assert_eq!(parent_of(submenu), None);
}

#[test]
#[ignore = "private Xvfb/KWin only"]
fn window_actions_private_kwin() {
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    let link = X11Link::open().unwrap();
    // Real XI2 input must survive a root-edge clamp, while our own warps
    // must not feed back as another physical mouse movement.
    use crate::core::CursorBackend;
    use x11rb::protocol::xtest::ConnectionExt as _;
    let mut cursor = {
        use crate::platform::x11::{X11Cursor, X11Pointer};
        X11Cursor::open(X11Pointer::open().unwrap()).unwrap()
    };
    cursor.move_to(1279, 799).unwrap();
    let _ = cursor.poll().unwrap();
    cursor.take_motion();
    link.conn
        .xtest_fake_input(
            x11rb::protocol::xproto::MOTION_NOTIFY_EVENT,
            1,
            0,
            link.root,
            13,
            7,
            0,
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn.flush().unwrap();
    let mut motion = [0.0, 0.0];
    for _ in 0..100 {
        let _ = cursor.poll().unwrap();
        let delta = cursor.take_motion();
        motion[0] += delta[0];
        motion[1] += delta[1];
        if motion[0] > 0.0 && motion[1] > 0.0 {
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(5));
    }
    assert!(
        motion[0] > 0.0 && motion[1] > 0.0,
        "Raw edge movement was lost: {motion:?}"
    );
    cursor.move_to(50, 50).unwrap();
    let _ = cursor.poll().unwrap();
    assert_eq!(
        cursor.take_motion(),
        [0.0, 0.0],
        "Warp fed back into relative motion"
    );

    let id = link.conn.generate_id().unwrap();
    let screen = &link.conn.setup().roots[link.screen];
    link.conn
        .create_window(
            screen.root_depth,
            id,
            link.root,
            40,
            40,
            200,
            160,
            0,
            WindowClass::INPUT_OUTPUT,
            0,
            &CreateWindowAux::new().background_pixel(0x404040),
        )
        .unwrap()
        .check()
        .unwrap();
    let protocols = link.atom(b"WM_PROTOCOLS").unwrap();
    let delete = link.atom(b"WM_DELETE_WINDOW").unwrap();
    link.conn
        .change_property32(PropMode::REPLACE, id, protocols, AtomEnum::ATOM, &[delete])
        .unwrap()
        .check()
        .unwrap();
    link.conn.map_window(id).unwrap().check().unwrap();
    link.conn.flush().unwrap();
    let wait = |test: &dyn Fn() -> bool| {
        let until = std::time::Instant::now() + std::time::Duration::from_secs(5);
        while !test() {
            assert!(
                std::time::Instant::now() < until,
                "Window action did not converge"
            );
            std::thread::sleep(std::time::Duration::from_millis(10));
        }
    };
    wait(&|| catalogue().unwrap().1.iter().any(|w| w.id == id));
    let presented = |x: i32, y: i32, width: u32, height: u32| {
        let bounds = window_frame_bounds(&link, id).unwrap();
        let client = link
            .conn
            .translate_coordinates(id, link.root, 0, 0)
            .unwrap()
            .reply()
            .unwrap();
        let geometry = link.conn.get_geometry(id).unwrap().reply().unwrap();
        (
            x + bounds.x - i32::from(client.dst_x),
            y + bounds.y - i32::from(client.dst_y),
            width + bounds.width.saturating_sub(u32::from(geometry.width)),
            height + bounds.height.saturating_sub(u32::from(geometry.height)),
        )
    };
    let fullscreen = link.atom(b"_NET_WM_STATE_FULLSCREEN").unwrap();
    let state = link.atom(b"_NET_WM_STATE").unwrap();
    link.conn
        .send_event(
            false,
            link.root,
            EventMask::SUBSTRUCTURE_REDIRECT | EventMask::SUBSTRUCTURE_NOTIFY,
            ClientMessageEvent::new(32, id, state, [1, fullscreen, 0, 2, 0]),
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn.flush().unwrap();
    wait(&|| {
        link.values(id, state, AtomEnum::ATOM)
            .unwrap()
            .contains(&fullscreen)
    });
    let (x, y, width, height) = presented(190, 140, 300, 220);
    window_action(&serde_json::json!({"windowId":id,"action":"geometry","x":x,"y":y,"width":width,"height":height})).unwrap();
    wait(&|| {
        let g = link.conn.get_geometry(id).unwrap().reply().unwrap();
        g.width == 300 && g.height == 220
    });
    let p = link
        .conn
        .translate_coordinates(id, link.root, 0, 0)
        .unwrap()
        .reply()
        .unwrap();
    assert!(
        (i32::from(p.dst_x) - 190).abs() <= 3 && (i32::from(p.dst_y) - 140).abs() <= 3,
        "{p:?}"
    );
    kwin::run_script(&format!(
        "workspace.activeWindow = workspace.getClient({id}); workspace.slotWindowQuickTileLeft();"
    ))
    .unwrap();
    wait(&|| link.conn.get_geometry(id).unwrap().reply().unwrap().width > 500);
    let (x, y, width, height) = presented(270, 170, 330, 240);
    window_action(&serde_json::json!({"windowId":id,"action":"geometry","x":x,"y":y,"width":width,"height":height})).unwrap();
    wait(&|| {
        let g = link.conn.get_geometry(id).unwrap().reply().unwrap();
        g.width == 330 && g.height == 240
    });
    kwin::run_script("workspace.slotWindowQuickTileRight();").unwrap();
    wait(&|| link.conn.get_geometry(id).unwrap().reply().unwrap().width > 500);
    let (x, y, _, _) = presented(160, 120, 1, 1);
    window_action(&serde_json::json!({"windowId":id,"action":"move","x":x,"y":y})).unwrap();
    wait(&|| {
        let p = link
            .conn
            .translate_coordinates(id, link.root, 0, 0)
            .unwrap()
            .reply()
            .unwrap();
        (i32::from(p.dst_x) - 160).abs() <= 3 && (i32::from(p.dst_y) - 120).abs() <= 3
    });
    window_action(&serde_json::json!({"windowId":id,"action":"maximize"})).unwrap();
    let maximized = link.atom(b"_NET_WM_STATE_MAXIMIZED_HORZ").unwrap();
    let state = link.atom(b"_NET_WM_STATE").unwrap();
    wait(&|| {
        link.values(id, state, AtomEnum::ATOM)
            .unwrap()
            .contains(&maximized)
    });
    window_action(&serde_json::json!({"windowId":id,"action":"minimize"})).unwrap();
    wait(&|| {
        link.conn
            .get_window_attributes(id)
            .unwrap()
            .reply()
            .unwrap()
            .map_state
            != MapState::VIEWABLE
    });
    link.conn.map_window(id).unwrap().check().unwrap();
    link.conn.flush().unwrap();
    wait(&|| catalogue().unwrap().1.iter().any(|w| w.id == id));
    window_action(&serde_json::json!({"windowId":id,"action":"close"})).unwrap();
    wait(&|| {
        while let Some(event) = link.conn.poll_for_event().unwrap() {
            if let x11rb::protocol::Event::ClientMessage(message) = event {
                if message.type_ == protocols && message.data.as_data32()[0] == delete {
                    return true;
                }
            }
        }
        false
    });
    assert!(window_action(&serde_json::json!({"windowId":id,"action":"invalid"})).is_err());
    link.conn.destroy_window(id).unwrap().check().unwrap();
}
#[test]
fn dock_strips_trim_both_orientations_consistently() {
    let mut strut = vec![0; 12];
    strut[1] = 46;
    strut[6] = 0;
    strut[7] = 1599;
    assert_eq!(
        dock_content_bounds([5058, 0, 62, 1600], (5120, 3200), &strut),
        [5074, 0, 46, 1600]
    );
    strut.fill(0);
    strut[2] = 36;
    strut[8] = 4529;
    strut[9] = 5119;
    assert_eq!(
        dock_content_bounds([4529, 0, 591, 36], (5120, 3200), &strut),
        [4529, 0, 591, 36]
    );
    assert_eq!(
        dock_content_bounds([5058, 0, 62, 1600], (5120, 3200), &[]),
        [5058, 0, 62, 1600]
    );
}
#[test]
#[ignore = "requires private Xvfb with KWin and FLOATDESK_SYNTHETIC_DISPLAY=1"]
fn focus_without_raise_private_kwin() {
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    let link = X11Link::open().unwrap();
    let active = link.atom(b"_NET_ACTIVE_WINDOW").unwrap();
    let stacking = link.atom(b"_NET_CLIENT_LIST_STACKING").unwrap();
    let ids = [
        link.conn.generate_id().unwrap(),
        link.conn.generate_id().unwrap(),
    ];
    for (i, &id) in ids.iter().enumerate() {
        link.conn
            .create_window(
                0,
                id,
                link.root,
                100 + i as i16 * 200,
                100,
                400,
                300,
                0,
                WindowClass::INPUT_OUTPUT,
                0,
                &CreateWindowAux::new().background_pixel(0x808080),
            )
            .unwrap()
            .check()
            .unwrap();
        link.conn.map_window(id).unwrap().check().unwrap();
    }
    let wait = |test: &dyn Fn() -> bool| {
        let until = std::time::Instant::now() + std::time::Duration::from_secs(5);
        while !test() {
            assert!(
                std::time::Instant::now() < until,
                "KWin state did not converge: input={:?} active={:?} stack={:?} catalogue={:?}",
                link.conn.get_input_focus().unwrap().reply().unwrap().focus,
                link.values(link.root, active, AtomEnum::WINDOW).unwrap(),
                link.values(link.root, stacking, AtomEnum::WINDOW).unwrap(),
                catalogue().unwrap()
            );
            std::thread::sleep(std::time::Duration::from_millis(10));
        }
    };
    wait(&|| {
        catalogue()
            .unwrap()
            .1
            .iter()
            .filter(|w| ids.contains(&w.id))
            .count()
            == 2
    });
    activate(ids[1]).unwrap();
    wait(&|| {
        link.values(link.root, active, AtomEnum::WINDOW)
            .unwrap()
            .first()
            == Some(&ids[1])
    });
    let before = link.values(link.root, stacking, AtomEnum::WINDOW).unwrap();
    let pointer = link.conn.query_pointer(link.root).unwrap().reply().unwrap();
    focus_without_raise(ids[0]).unwrap();
    wait(&|| {
        link.conn.get_input_focus().unwrap().reply().unwrap().focus == ids[0]
            && link
                .values(link.root, active, AtomEnum::WINDOW)
                .unwrap()
                .first()
                == Some(&ids[0])
    });
    std::thread::sleep(std::time::Duration::from_millis(200));
    assert_eq!(
        link.values(link.root, stacking, AtomEnum::WINDOW).unwrap(),
        before
    );
    let after = link.conn.query_pointer(link.root).unwrap().reply().unwrap();
    assert_eq!(
        (pointer.root_x, pointer.root_y),
        (after.root_x, after.root_y)
    );
    window_action(&serde_json::json!({"windowId":ids[0],"action":"raise"})).unwrap();
    wait(&|| {
        link.values(link.root, stacking, AtomEnum::WINDOW)
            .unwrap()
            .into_iter()
            .rfind(|id| ids.contains(id))
            == Some(ids[0])
    });
    let child = link.conn.generate_id().unwrap();
    link.conn
        .create_window(
            0,
            child,
            ids[0],
            5,
            5,
            20,
            20,
            0,
            WindowClass::INPUT_OUTPUT,
            0,
            &CreateWindowAux::new(),
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn.map_window(child).unwrap().check().unwrap();
    link.conn
        .set_input_focus(
            x11rb::protocol::xproto::InputFocus::PARENT,
            child,
            x11rb::CURRENT_TIME,
        )
        .unwrap()
        .check()
        .unwrap();
    focus_without_raise(ids[0]).unwrap();
    assert_eq!(
        link.conn.get_input_focus().unwrap().reply().unwrap().focus,
        child
    );
    assert!(super::super::typing::start());
    use x11rb::protocol::xtest::ConnectionExt as _;
    link.conn
        .xtest_fake_input(
            x11rb::protocol::xproto::KEY_PRESS_EVENT,
            36,
            0,
            link.root,
            0,
            0,
            0,
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn
        .xtest_fake_input(
            x11rb::protocol::xproto::KEY_RELEASE_EVENT,
            36,
            0,
            link.root,
            0,
            0,
            0,
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn.flush().unwrap();
    wait(&|| {
        super::super::typing::age_ms() < 1000
            && super::super::typing::window_id() == u64::from(ids[0])
    });
    for id in ids {
        link.conn.destroy_window(id).unwrap().check().unwrap();
    }
}
#[test]
#[ignore = "requires a private Xvfb and FLOATDESK_SYNTHETIC_DISPLAY=1"]
fn catalogue_and_activation_private_x11() {
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    let link = X11Link::open().unwrap();
    let stack = link.atom(b"_NET_CLIENT_LIST_STACKING").unwrap();
    let active = link.atom(b"_NET_ACTIVE_WINDOW").unwrap();
    let supported = link.atom(b"_NET_SUPPORTED").unwrap();
    link.conn
        .change_property32(
            PropMode::REPLACE,
            link.root,
            supported,
            AtomEnum::ATOM,
            &[stack, active],
        )
        .unwrap()
        .check()
        .unwrap();
    let mut ids = Vec::new();
    for (x, y) in [(40, 50), (100, 120), (0, 0)] {
        let id = link.conn.generate_id().unwrap();
        link.conn
            .create_window(
                x11rb::COPY_DEPTH_FROM_PARENT,
                id,
                link.root,
                x,
                y,
                300,
                200,
                0,
                WindowClass::INPUT_OUTPUT,
                0,
                &CreateWindowAux::new(),
            )
            .unwrap()
            .check()
            .unwrap();
        link.conn.map_window(id).unwrap().check().unwrap();
        ids.push(id);
    }
    let types = link.atom(b"_NET_WM_WINDOW_TYPE").unwrap();
    let dock = link.atom(b"_NET_WM_WINDOW_TYPE_DOCK").unwrap();
    link.conn
        .change_property32(PropMode::REPLACE, ids[2], types, AtomEnum::ATOM, &[dock])
        .unwrap()
        .check()
        .unwrap();
    link.conn
        .change_property32(PropMode::REPLACE, link.root, stack, AtomEnum::WINDOW, &ids)
        .unwrap()
        .check()
        .unwrap();
    let role = link.atom(b"WM_WINDOW_ROLE").unwrap();
    let leader = link.atom(b"WM_CLIENT_LEADER").unwrap();
    let protocols = link.atom(b"WM_PROTOCOLS").unwrap();
    let delete = link.atom(b"WM_DELETE_WINDOW").unwrap();
    for (id, window_role) in [(ids[0], b"3pane".as_slice()), (ids[1], b"Msgcompose")] {
        link.conn
            .change_property8(
                PropMode::REPLACE,
                id,
                AtomEnum::WM_CLASS,
                AtomEnum::STRING,
                b"Thunderbird\0thunderbird_thunderbird\0",
            )
            .unwrap()
            .check()
            .unwrap();
        link.conn
            .change_property8(PropMode::REPLACE, id, role, AtomEnum::STRING, window_role)
            .unwrap()
            .check()
            .unwrap();
        link.conn
            .change_property32(PropMode::REPLACE, id, leader, AtomEnum::WINDOW, &[ids[0]])
            .unwrap()
            .check()
            .unwrap();
    }
    link.conn
        .change_property32(
            PropMode::REPLACE,
            ids[1],
            protocols,
            AtomEnum::ATOM,
            &[delete],
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn
        .change_property32(
            PropMode::REPLACE,
            ids[1],
            link.atom(b"_NET_WM_STATE").unwrap(),
            AtomEnum::ATOM,
            &[link.atom(b"_NET_WM_STATE_MODAL").unwrap()],
        )
        .unwrap()
        .check()
        .unwrap();
    let (cap, rows) = catalogue().unwrap();
    assert!(cap);
    assert_eq!(rows.len(), 2);
    assert_eq!(rows[0].id, ids[1]);
    assert_eq!(rows[0].transient_for, Some(ids[0]));
    assert!(rows[0].modal);
    window_action(&serde_json::json!({"windowId":ids[1],"action":"close"})).unwrap();
    let event = link.conn.wait_for_event().unwrap();
    assert!(matches!(event, x11rb::protocol::Event::ClientMessage(event)
        if event.window == ids[1] && event.type_ == protocols && event.data.as_data32()[0] == delete));
    assert_eq!(
        (rows[0].x, rows[0].y, rows[0].width, rows[0].height),
        (100, 120, 300, 200)
    );
    link.conn
        .change_window_attributes(
            link.root,
            &x11rb::protocol::xproto::ChangeWindowAttributesAux::new()
                .event_mask(EventMask::SUBSTRUCTURE_NOTIFY),
        )
        .unwrap()
        .check()
        .unwrap();
    // Exercise the production LAN focus route against this private desktop.
    let probe = std::net::UdpSocket::bind("127.0.0.1:0").unwrap();
    let port = probe.local_addr().unwrap().port();
    drop(probe);
    let binary =
        std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../target/release/floatdesk");
    let mut host = std::process::Command::new(binary)
        .args([
            "serve",
            "--existing",
            "--listen",
            &format!("127.0.0.1:{port}"),
            "--encoder",
            "x264enc",
            "--fps",
            "1",
            "--duration",
            "8",
        ])
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null())
        .spawn()
        .unwrap();
    let socket = std::net::UdpSocket::bind("127.0.0.1:0").unwrap();
    socket
        .set_read_timeout(Some(std::time::Duration::from_millis(200)))
        .unwrap();
    let server = format!("127.0.0.1:{port}");
    let mut buffer = [0u8; 65535];
    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(4);
    loop {
        socket
            .send_to(
                &floatdesk_protocol::ControlPacket::ClientHello {
                    name: "focus-test".into(),
                    video_port: 49990,
                    audio_port: None,
                }
                .encode(),
                &server,
            )
            .unwrap();
        if let Ok((n, _)) = socket.recv_from(&mut buffer) {
            if matches!(
                floatdesk_protocol::decode_packet(&buffer[..n]),
                Ok(floatdesk_protocol::ControlPacket::HostHello { .. })
            ) {
                break;
            }
        }
        assert!(
            std::time::Instant::now() < deadline,
            "Private focus host did not start"
        );
    }
    let geometry = link.conn.get_geometry(link.root).unwrap().reply().unwrap();
    let request = floatdesk_protocol::ControlPacket::Workspace {
        json: serde_json::json!({"type":"focus","requestId":100,"windowId":ids[1],"contactU":140.0/f64::from(geometry.width),"contactV":150.0/f64::from(geometry.height)}).to_string(),
    }
    .encode();
    socket.send_to(&request, &server).unwrap();
    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(3);
    loop {
        if let Ok((n, _)) = socket.recv_from(&mut buffer) {
            if let Ok(floatdesk_protocol::ControlPacket::Workspace { json }) =
                floatdesk_protocol::decode_packet(&buffer[..n])
            {
                let value: serde_json::Value = serde_json::from_str(&json).unwrap();
                if value["type"] == "focusResult" && value["requestId"] == 100 {
                    assert_eq!(value["ok"], true);
                    break;
                }
            }
        }
        assert!(
            std::time::Instant::now() < deadline,
            "No production focus acknowledgement"
        );
    }
    let cursor = link.conn.query_pointer(link.root).unwrap().reply().unwrap();
    assert_eq!((cursor.root_x, cursor.root_y), (140, 150));
    link.warp_pointer(20, 30).unwrap();
    socket.send_to(&request, &server).unwrap();
    std::thread::sleep(std::time::Duration::from_millis(100));
    let cursor = link.conn.query_pointer(link.root).unwrap().reply().unwrap();
    assert_eq!((cursor.root_x, cursor.root_y), (20, 30)); // Retry returns cached acknowledgement without reapplying focus.
    unsafe {
        libc::kill(host.id() as i32, libc::SIGTERM);
    }
    assert!(host.wait().unwrap().success());
    // Drain the production focus messages before checking the direct EWMH request.
    while link.conn.poll_for_event().unwrap().is_some() {}
    activate(ids[1]).unwrap();
    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(2);
    let mut messages = Vec::new();
    while std::time::Instant::now() < deadline && messages.len() < 2 {
        if let Some(x11rb::protocol::Event::ClientMessage(e)) = link.conn.poll_for_event().unwrap()
        {
            messages.push(e);
        }
        std::thread::sleep(std::time::Duration::from_millis(2));
    }
    assert_eq!(messages.len(), 2);
    assert!(messages
        .iter()
        .any(|m| m.type_ == active && m.window == ids[1] && m.data.as_data32()[0] == 2));
    link.conn.unmap_window(ids[1]).unwrap().check().unwrap();
    assert!(activate(ids[1]).is_err());
    for id in ids {
        let _ = link.conn.destroy_window(id).unwrap().check();
    }
}
