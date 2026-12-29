//! Button behavior through XTEST. `scripts/check-mouse-x11.py` runs it by this path.

use super::{X11Link, X11Mouse};
use x11rb::connection::Connection as _;
use x11rb::protocol::xproto::ConnectionExt as _;

#[test]
#[ignore = "requires an isolated Xvfb display; run scripts/check-mouse-x11.py"]
fn buttons_drag_timeout_and_drop_release() {
    assert_eq!(
        std::env::var("FLOATDESK_INPUT_TEST_DISPLAY").as_deref(),
        Ok("1")
    );
    let watcher = X11Link::open().unwrap();
    watcher
        .conn
        .change_window_attributes(
            watcher.root,
            &x11rb::protocol::xproto::ChangeWindowAttributesAux::new().event_mask(
                x11rb::protocol::xproto::EventMask::BUTTON_PRESS
                    | x11rb::protocol::xproto::EventMask::BUTTON_RELEASE,
            ),
        )
        .unwrap()
        .check()
        .unwrap();
    let held = || {
        watcher
            .conn
            .query_pointer(watcher.root)
            .unwrap()
            .reply()
            .unwrap()
            .mask
            .contains(x11rb::protocol::xproto::KeyButMask::BUTTON1)
    };
    let mut mouse = X11Mouse::open().unwrap();
    mouse.click(120, 160, 1).unwrap();
    mouse.click(120, 160, 2).unwrap();
    // A reply means that the server has handled everything sent before.
    watcher.geometry().unwrap();
    let mut edges = Vec::new();
    while let Some(event) = watcher.conn.poll_for_event().unwrap() {
        match event {
            x11rb::protocol::Event::ButtonPress(event) => edges.push((event.detail, true)),
            x11rb::protocol::Event::ButtonRelease(event) => edges.push((event.detail, false)),
            _ => {}
        }
    }
    assert_eq!(edges, vec![(1, true), (1, false), (2, true), (2, false)]);
    mouse.move_pointer(200, 200, true).unwrap();
    assert!(held());
    mouse.move_pointer(240, 220, true).unwrap();
    assert!(held());
    mouse.move_pointer(240, 220, false).unwrap();
    assert!(!held());
    mouse.click(250, 230, 3).unwrap();
    let pointer = watcher
        .conn
        .query_pointer(watcher.root)
        .unwrap()
        .reply()
        .unwrap();
    assert_eq!((pointer.root_x, pointer.root_y), (250, 230));
    assert!(!pointer
        .mask
        .contains(x11rb::protocol::xproto::KeyButMask::BUTTON3));
    mouse.move_pointer(300, 240, true).unwrap();
    mouse.last_input = std::time::Instant::now() - std::time::Duration::from_millis(301);
    mouse.expire();
    assert!(!held());
    {
        let mut temporary = X11Mouse::open().unwrap();
        temporary.move_pointer(320, 260, true).unwrap();
        assert!(held());
    }
    assert!(!held());
}
