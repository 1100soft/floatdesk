//! Pointer behavior. `scripts/check-mouse-x11.py` runs the XTEST test by its path on Xvfb. The
//! virtual mouse needs an X server with a graphics driver, so its tests run in a virtual machine.

use super::{X11Link, X11Mouse, X11Pointer};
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
    let pointer = X11Pointer::open().unwrap();
    let mut mouse = X11Mouse::new(pointer.clone());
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
    let state = watcher
        .conn
        .query_pointer(watcher.root)
        .unwrap()
        .reply()
        .unwrap();
    assert_eq!((state.root_x, state.root_y), (250, 230));
    assert!(!state
        .mask
        .contains(x11rb::protocol::xproto::KeyButMask::BUTTON3));
    mouse.move_pointer(300, 240, true).unwrap();
    mouse.last_input = std::time::Instant::now() - std::time::Duration::from_millis(301);
    mouse.expire();
    assert!(!held());
    {
        let mut temporary = X11Mouse::new(pointer);
        temporary.move_pointer(320, 260, true).unwrap();
        assert!(held());
    }
    assert!(!held());
}

/// Refuse to run where a wrong click or a crash would hit somebody's work.
fn assert_disposable_server() {
    assert_eq!(
        std::env::var("FLOATDESK_VIRTUAL_MOUSE_TEST").as_deref(),
        Ok("1"),
        "run this in a virtual machine only"
    );
}

/// An application with two windows that selects XI2 buttons, as browsers and toolkits do.
struct Application {
    link: X11Link,
    windows: [u32; 2],
    font: u32,
    /// The cursor of the second window.
    cursor: u32,
}

impl Application {
    fn open() -> Self {
        use x11rb::protocol::xinput::{ConnectionExt as _, EventMask, XIEventMask};
        use x11rb::protocol::xproto::{CreateWindowAux, WindowClass};
        let link = X11Link::open().unwrap();
        link.conn
            .xinput_xi_query_version(2, 2)
            .unwrap()
            .reply()
            .unwrap();
        let font = link.conn.generate_id().unwrap();
        link.conn.open_font(font, b"cursor").unwrap();
        let mut application = Self {
            windows: [
                link.conn.generate_id().unwrap(),
                link.conn.generate_id().unwrap(),
            ],
            link,
            font,
            cursor: 0,
        };
        let first = application.glyph_cursor(34);
        application.cursor = application.glyph_cursor(68);
        for (window, x, cursor) in [
            (application.windows[0], 100, first),
            (application.windows[1], 400, application.cursor),
        ] {
            let link = &application.link;
            link.conn
                .create_window(
                    link.root_depth,
                    window,
                    link.root,
                    x,
                    100,
                    200,
                    200,
                    0,
                    WindowClass::INPUT_OUTPUT,
                    0,
                    &CreateWindowAux::new().cursor(cursor),
                )
                .unwrap();
            let mask = XIEventMask::BUTTON_PRESS | XIEventMask::BUTTON_RELEASE;
            link.conn
                .xinput_xi_select_events(
                    window,
                    &[EventMask {
                        deviceid: 0,
                        mask: vec![mask],
                    }],
                )
                .unwrap()
                .check()
                .unwrap();
            link.conn.map_window(window).unwrap().check().unwrap();
        }
        application
    }

    fn glyph_cursor(&self, glyph: u16) -> u32 {
        let cursor = self.link.conn.generate_id().unwrap();
        self.link
            .conn
            .create_glyph_cursor(
                cursor,
                self.font,
                self.font,
                glyph,
                glyph + 1,
                0,
                0,
                0,
                65535,
                65535,
                65535,
            )
            .unwrap();
        cursor
    }

    /// Give the second window a new cursor. The server frees the old one.
    fn replace_cursor(&mut self) {
        let next = self.glyph_cursor(68);
        let values = x11rb::protocol::xproto::ChangeWindowAttributesAux::new().cursor(next);
        self.link
            .conn
            .change_window_attributes(self.windows[1], &values)
            .unwrap();
        self.link
            .conn
            .free_cursor(self.cursor)
            .unwrap()
            .check()
            .unwrap();
        self.cursor = next;
    }

    /// Buttons that the windows got: number, whether pressed, and the root position.
    fn buttons(&self) -> Vec<(u32, bool, (i32, i32))> {
        use x11rb::protocol::Event;
        self.link.geometry().unwrap();
        let mut found = Vec::new();
        while let Some(event) = self.link.conn.poll_for_event().unwrap() {
            let (event, down) = match event {
                Event::XinputButtonPress(event) => (event, true),
                Event::XinputButtonRelease(event) => (event, false),
                _ => continue,
            };
            // Each button also arrives from the slave device. Count the master.
            if event.deviceid == 2 {
                found.push((event.detail, down, (event.root_x >> 16, event.root_y >> 16)));
            }
        }
        found
    }
}

#[test]
#[ignore = "requires a disposable X server with a graphics driver and uinput"]
fn virtual_mouse_is_exact_and_ordered() {
    use crate::core::CursorBackend as _;
    use x11rb::protocol::xtest::ConnectionExt as _;
    assert_disposable_server();
    let pointer = X11Pointer::open().unwrap();
    assert!(pointer.has_buttons() && !pointer.is_source(4));
    let application = Application::open();
    let link = X11Link::open().unwrap();
    let root = link.geometry().unwrap();
    let position = || {
        let state = link.conn.query_pointer(link.root).unwrap().reply().unwrap();
        (i32::from(state.root_x), i32::from(state.root_y))
    };
    let mut cursor = super::X11Cursor::open(pointer.clone()).unwrap();
    let (width, height) = (i32::from(root.width), i32::from(root.height));
    let mut slowest = std::time::Duration::ZERO;
    for step in 0..600 {
        let target = match step {
            0 => (0, 0),
            1 => (width - 1, height - 1),
            _ => (step * 7919 % width, step * 6271 % height),
        };
        let started = std::time::Instant::now();
        pointer.move_to(target.0, target.1).unwrap();
        slowest = slowest.max(started.elapsed());
        assert_eq!(position(), target, "step {step}");
    }
    let time = |moves: &dyn Fn(i32)| {
        let started = std::time::Instant::now();
        (0..200).for_each(moves);
        started.elapsed() / 200
    };
    let virtual_mouse = time(&|step| pointer.move_to(300 + step, 300).unwrap());
    let warp = time(&|step| {
        link.warp_pointer(300 + step, 310).unwrap();
        position();
    });
    eprintln!("slowest move {slowest:?}, mean {virtual_mouse:?}, mean warp {warp:?}");
    // Another device moves the pointer away, and the same target has to work again.
    cursor.poll().unwrap();
    assert_eq!(
        cursor.take_motion(),
        [0.0, 0.0],
        "own moves count as motion"
    );
    pointer.move_to(300, 200).unwrap();
    for _ in 0..50 {
        let motion = x11rb::protocol::xproto::MOTION_NOTIFY_EVENT;
        link.conn
            .xtest_fake_input(motion, 1, 0, link.root, 9, 5, 0)
            .unwrap()
            .check()
            .unwrap();
        assert_ne!(position(), (300, 200));
        pointer.move_to(300, 200).unwrap();
        assert_eq!(position(), (300, 200));
    }
    cursor.poll().unwrap();
    assert_ne!(
        cursor.take_motion(),
        [0.0, 0.0],
        "motion of other devices is lost"
    );

    application.buttons();
    let mut expected = Vec::new();
    let mut slowest_click = std::time::Duration::ZERO;
    for step in 0..60 {
        let (button, at) = ([1u8, 1, 3, 2][step as usize % 4], (110 + step, 120 + step));
        let started = std::time::Instant::now();
        pointer.click(at.0, at.1, button).unwrap();
        slowest_click = slowest_click.max(started.elapsed());
        // The next move must not carry the release away.
        pointer.move_to(450, 150).unwrap();
        expected.push((u32::from(button), true, at));
        expected.push((u32::from(button), false, at));
    }
    assert_eq!(application.buttons(), expected);
    eprintln!("slowest click {slowest_click:?}");
}

/// Drags over an application that replaces its cursor, after XTEST has already left a freed cursor
/// in the driver. With FLOATDESK_WARP_INSTEAD=1 it warps at that point, which must crash the server.
#[test]
#[ignore = "requires a disposable X server with a graphics driver and uinput"]
fn virtual_mouse_survives_replaced_cursors() {
    assert_disposable_server();
    let mut application = Application::open();
    let pointer = X11Pointer::open().unwrap();
    let old = X11Link::open().unwrap();
    old.warp_pointer(200, 200).unwrap();
    old.xtest_button(1, true).unwrap();
    old.warp_pointer(500, 200).unwrap();
    old.xtest_button(1, false).unwrap();
    application.replace_cursor();
    if std::env::var("FLOATDESK_WARP_INSTEAD").as_deref() == Ok("1") {
        let died = (0..20).any(|step| old.warp_pointer(500 + step, 210).is_err());
        assert!(
            died,
            "this server is not faulty, so the test proves nothing"
        );
        return;
    }
    let mut mouse = X11Mouse::new(pointer.clone());
    for step in 0..300 {
        let offset = step % 9;
        mouse.move_pointer(200 + offset, 200, false).unwrap();
        mouse.move_pointer(200 + offset, 200, true).unwrap();
        mouse.move_pointer(500, 200 + offset, true).unwrap();
        mouse.move_pointer(500, 200 + offset, false).unwrap();
        application.replace_cursor();
        pointer.move_to(505, 210 + offset).unwrap();
        mouse.click(507, 220, 1).unwrap();
        application.replace_cursor();
    }
}
