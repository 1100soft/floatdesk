//! Layout notices on a private display.

use super::{notify_layout_clients, X11Link};
use x11rb::connection::Connection as _;
use x11rb::protocol::xproto::ConnectionExt as _;

#[test]
#[ignore = "requires a private Xvfb and FLOATDESK_SYNTHETIC_DISPLAY=1"]
fn unchanged_framebuffer_still_notifies_layout_consumers() {
    use x11rb::protocol::{
        xproto::{ChangeWindowAttributesAux, EventMask},
        Event,
    };
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    let listener = X11Link::open().unwrap();
    listener
        .conn
        .change_window_attributes(
            listener.root,
            &ChangeWindowAttributesAux::new().event_mask(EventMask::STRUCTURE_NOTIFY),
        )
        .unwrap()
        .check()
        .unwrap();
    let before = listener
        .conn
        .get_geometry(listener.root)
        .unwrap()
        .reply()
        .unwrap();
    notify_layout_clients().unwrap();
    let Event::ConfigureNotify(event) = listener.conn.wait_for_event().unwrap() else {
        panic!("Missing final layout notification")
    };
    assert_eq!(event.event, listener.root);
    assert_eq!(event.window, listener.root);
    assert_eq!((event.width, event.height), (before.width, before.height));
    assert_ne!(event.response_type & 0x80, 0); // It is a final-state notification, not a modeset.
    let after = listener
        .conn
        .get_geometry(listener.root)
        .unwrap()
        .reply()
        .unwrap();
    assert_eq!((before.width, before.height), (after.width, after.height));
}
