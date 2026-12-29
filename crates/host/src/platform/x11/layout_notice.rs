//! Tells other X clients that the monitor layout changed.

use super::X11Link;
use crate::error::Result;
use x11rb::connection::Connection as _;
use x11rb::protocol::xproto::{
    ConfigureNotifyEvent, ConnectionExt as _, EventMask, CONFIGURE_NOTIFY_EVENT,
};

/// Send a synthetic `ConfigureNotify` for the root window with its real geometry.
///
/// Qt rescans the RandR 1.5 monitors when it receives this event, and moving outputs inside an
/// unchanged framebuffer does not generate one. Call it only after a layout change is complete,
/// so clients never read an intermediate layout with suspended CRTCs.
pub fn notify_layout_clients() -> Result<()> {
    let link = X11Link::open()?;
    let geometry = link.conn.get_geometry(link.root)?.reply()?;
    let event = ConfigureNotifyEvent {
        response_type: CONFIGURE_NOTIFY_EVENT,
        event: link.root,
        window: link.root,
        width: geometry.width,
        height: geometry.height,
        ..Default::default()
    };
    link.conn
        .send_event(false, link.root, EventMask::STRUCTURE_NOTIFY, event)?
        .check()?;
    Ok(link.conn.flush()?)
}
