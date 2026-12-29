//! Which changes make a capture deliver a frame, with the DAMAGE extension and without it.

use super::*;
use x11rb::protocol::xproto::ConnectionExt as _;

fn shared_mappings() -> usize {
    std::fs::read_to_string("/proc/self/maps")
        .unwrap()
        .lines()
        .filter(|line| line.contains("/SYSV"))
        .count()
}

#[test]
#[ignore = "requires a private Xvfb started with -extension DAMAGE"]
fn capture_and_doctor_work_without_damage() {
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    let rect = MonitorRect {
        index: 0,
        x: 0,
        y: 0,
        width: 320,
        height: 200,
    };
    let before = shared_mappings();
    let opened = X11Capture::open(rect).map(|mut capture| {
        assert!(capture.damage.is_none(), "the server has DAMAGE");
        // Without notices every due poll delivers a frame.
        for _ in 0..3 {
            assert!(capture.poll(Duration::ZERO, false).unwrap().is_some());
        }
    });
    let leaked = shared_mappings() - before;
    let report = crate::platform::x11::doctor_report().map(|r| (r.lines, r.ok));
    eprintln!("opened={opened:?} leaked={leaked} report={report:?}");
    assert_eq!(leaked, 0);
    opened.unwrap();
    let (lines, ok) = report.unwrap();
    assert!(!ok);
    assert!(lines.iter().any(|l| l.starts_with("XDamage: unavailable")));
    assert!(lines.iter().any(|l| l.starts_with("Transport:")));
}

/// The server reports the whole root window as damaged, whatever changed. A capture of one part
/// therefore wakes for changes elsewhere too, and must keep noticing its own afterwards.
#[test]
#[ignore = "requires a private Xvfb and FLOATDESK_SYNTHETIC_DISPLAY=1"]
fn changes_outside_do_not_hide_later_changes_inside() {
    use x11rb::protocol::xproto::{ChangeGCAux, CreateGCAux, Rectangle};
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    let link = X11Link::open().unwrap();
    let gc = link.conn.generate_id().unwrap();
    let new = CreateGCAux::new();
    link.conn.create_gc(gc, link.root, &new).unwrap();
    let paint = |x, y, color| {
        let color = ChangeGCAux::new().foreground(color);
        link.conn.change_gc(gc, &color).unwrap();
        let area = Rectangle {
            x,
            y,
            width: 10,
            height: 10,
        };
        link.conn
            .poly_fill_rectangle(link.root, gc, &[area])
            .unwrap()
            .check()
            .unwrap();
    };
    let mut capture = X11Capture::open(MonitorRect {
        index: 0,
        x: 400,
        y: 200,
        width: 128,
        height: 96,
    })
    .unwrap();
    let mut next = || {
        let deadline = Instant::now() + Duration::from_secs(2);
        while Instant::now() < deadline {
            if let Some(frame) = capture.poll(Duration::ZERO, false).unwrap() {
                return Some(frame);
            }
            std::thread::sleep(Duration::from_millis(5));
        }
        None
    };
    next().expect("the first frame");
    for (step, color) in [(1u8, 0x11_u32), (2, 0x22), (3, 0x33)] {
        // Outside twice, once read by a poll and once not.
        paint(0, 0, u32::from(step));
        next().expect("a change elsewhere clears the damage");
        paint(20, 0, u32::from(step));
        paint(400, 200, color);
        let mut frame = next().expect("a change inside");
        if u32::from(frame.bgra[0]) != color {
            frame = next().expect("a change inside");
        }
        assert_eq!(u32::from(frame.bgra[0]), color);
    }
}
