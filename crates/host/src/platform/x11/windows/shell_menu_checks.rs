//! Checks on a private X server that a shell popup is captured with its submenus and nothing else.

use super::*;
use crate::platform::x11::X11Link;
use std::time::{Duration, Instant};
use x11rb::connection::Connection as _;
use x11rb::protocol::xproto::{
    AtomEnum, ConnectionExt as _, CreateWindowAux, PropMode, WindowClass,
};
use x11rb::wrapper::ConnectionExt as _;

fn shell_window(link: &X11Link, x: i16, parent: Option<u32>, kind: Option<&[u8]>) -> u32 {
    let screen = &link.conn.setup().roots[link.screen];
    let id = link.conn.generate_id().unwrap();
    link.conn
        .create_window(
            screen.root_depth,
            id,
            screen.root,
            x,
            100,
            200,
            120,
            0,
            WindowClass::INPUT_OUTPUT,
            screen.root_visual,
            &CreateWindowAux::new().override_redirect(1),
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
            b"plasmashell\0plasmashell\0",
        )
        .unwrap();
    if let Some(parent) = parent {
        link.conn
            .change_property32(
                PropMode::REPLACE,
                id,
                AtomEnum::WM_TRANSIENT_FOR,
                AtomEnum::WINDOW,
                &[parent],
            )
            .unwrap();
    }
    if let Some(kind) = kind {
        link.conn
            .change_property32(
                PropMode::REPLACE,
                id,
                link.atom(b"_NET_WM_WINDOW_TYPE").unwrap(),
                AtomEnum::ATOM,
                &[link.atom(kind).unwrap()],
            )
            .unwrap();
    }
    link.conn.map_window(id).unwrap().check().unwrap();
    id
}

#[test]
#[ignore = "requires a private synthetic X display"]
fn shell_popup_contains_its_submenus() {
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    const MENU: &[u8] = b"_NET_WM_WINDOW_TYPE_POPUP_MENU";
    let link = X11Link::open().unwrap();
    let first = shell_window(&link, 100, None, Some(MENU));
    let second = shell_window(&link, 300, Some(first), Some(MENU));
    let third = shell_window(&link, 500, Some(second), Some(MENU));
    // Another surface of the shell, such as a calendar, keeps a capture of its own.
    let calendar = shell_window(&link, 700, Some(first), None);

    let deadline = Instant::now() + Duration::from_secs(5);
    let listed = loop {
        let listed = observed_system_catalogue();
        if [first, second, third, calendar]
            .iter()
            .all(|id| listed.iter().any(|row| row.id == *id))
        {
            break listed;
        }
        assert!(Instant::now() < deadline, "{listed:?}");
        std::thread::sleep(Duration::from_millis(20));
    };
    let parent = |id| {
        listed
            .iter()
            .find(|row| row.id == id)
            .and_then(|row| row.transient_for)
    };
    assert_eq!((parent(second), parent(third)), (Some(first), Some(second)));

    let rows = window_popups(&link, first).unwrap();
    assert_eq!(
        rows.iter()
            .map(|row| (row.id, row.transient_for))
            .collect::<Vec<_>>(),
        vec![(second, Some(first)), (third, Some(second))]
    );
}
