//! Capture rate on a real display, run by hand.

use super::*;
use x11rb::connection::Connection as _;

/// Read-only benchmark. Keeps pixels in memory and never changes desktop input.
#[test]
#[ignore = "requires an explicitly selected live X11 display"]
fn capture_cadence_read_only() {
    assert_eq!(std::env::var("FLOATDESK_CAPTURE_BENCH").as_deref(), Ok("1"));
    let link = X11Link::open().unwrap();
    let screen = &link.conn.setup().roots[link.screen];
    let rect = MonitorRect {
        index: 0,
        x: 0,
        y: 0,
        width: u32::from(screen.width_in_pixels),
        height: u32::from(screen.height_in_pixels),
    };
    let mut capture = X11Capture::open(rect).unwrap();
    let began = Instant::now();
    let mut frames = 0;
    while began.elapsed() < Duration::from_secs(2) {
        capture.note_cursor();
        if capture
            .poll(Duration::from_secs_f64(1.0 / 60.0), false)
            .unwrap()
            .is_some()
        {
            frames += 1;
        } else {
            std::thread::sleep(Duration::from_millis(1));
        }
    }
    println!(
        "Read-only {}x{} capture: {:.1} fps at requested 60 fps",
        rect.width,
        rect.height,
        f64::from(frames) / began.elapsed().as_secs_f64()
    );
    assert!(frames > 0);
    // Close only this test's client socket, never the X server itself.
    unsafe {
        libc::shutdown(capture.connection_fd(), libc::SHUT_RDWR);
    }
    assert!(
        capture.poll(Duration::from_secs(60), false).is_err(),
        "a dead X connection must escape idle polling so the session can reconnect"
    );
}
