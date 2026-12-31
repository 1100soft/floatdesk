//! Pixels of scaled, moved and composed captures on private displays.

use super::render_target::RenderTarget;
use super::*;
use x11rb::connection::Connection as _;
use x11rb::protocol::xproto::ConnectionExt as _;
use x11rb::protocol::xproto::{CreateGCAux, CreateWindowAux, Rectangle, WindowClass};

impl X11Capture {
    /// Capture another rectangle at the same output size.
    fn retarget(&mut self, rect: MonitorRect) -> Result<()> {
        if self.rect == rect {
            return Ok(());
        }
        let target = RenderTarget::create(&self.link, rect, self.width as u16, self.height as u16)?;
        if let Some(previous) = self.render.replace(target) {
            previous.free(&self.link)
        }
        self.rect = rect;
        self.note_cursor();
        Ok(())
    }
}

#[test]
#[ignore = "private Xvfb only; requires FLOATDESK_SYNTHETIC_DISPLAY=1"]
fn window_capture_private_kwin() {
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    let link = X11Link::open().unwrap();
    let screen = &link.conn.setup().roots[link.screen];
    let window = link.conn.generate_id().unwrap();
    let cover = link.conn.generate_id().unwrap();
    for (id, color) in [(window, 0xff0000), (cover, 0x0000ff)] {
        link.conn
            .create_window(
                screen.root_depth,
                id,
                screen.root,
                100,
                100,
                128,
                96,
                0,
                WindowClass::INPUT_OUTPUT,
                screen.root_visual,
                &CreateWindowAux::new()
                    .background_pixel(color)
                    .override_redirect(1),
            )
            .unwrap()
            .check()
            .unwrap();
        link.conn.map_window(id).unwrap().check().unwrap();
    }
    link.conn.flush().unwrap();
    let capture = X11Capture::window(window, 128, 96).unwrap();
    let gc = link.conn.generate_id().unwrap();
    link.conn
        .create_gc(gc, window, &CreateGCAux::new().foreground(0xff0000))
        .unwrap()
        .check()
        .unwrap();
    link.conn
        .poly_fill_rectangle(
            window,
            gc,
            &[Rectangle {
                x: 0,
                y: 0,
                width: 128,
                height: 96,
            }],
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn.flush().unwrap();
    let frame = capture
        .atlas_padded(
            &[(
                MonitorRect {
                    index: 0,
                    x: 0,
                    y: 0,
                    width: 128,
                    height: 96,
                },
                0,
                0,
                128,
                96,
            )],
            0,
        )
        .unwrap();
    let offset = 48 * frame.stride as usize + 64 * 4;
    assert_eq!(
        &frame.bgra[offset..offset + 3],
        &[0, 0, 255],
        "must capture window, not blue occluder"
    );
    let root_source = MonitorRect {
        index: 0,
        x: 100,
        y: 100,
        width: 128,
        height: 96,
    };
    let root_capture = X11Capture::workspace(root_source, 128, 96).unwrap();
    let visible = root_capture
        .atlas_padded(&[(root_source, 0, 0, 128, 96)], 0)
        .unwrap();
    let offset = 48 * visible.stride as usize + 64 * 4;
    assert_eq!(
        &visible.bgra[offset..offset + 3],
        &[255, 0, 0],
        "in-place capture must preserve the visible blue occluder/popups"
    );
    let masks = crate::platform::x11::windows::occluders(&link, window).unwrap();
    assert!(
        masks
            .iter()
            .any(|r| r[0] <= 164 && r[1] <= 148 && r[0] + r[2] > 164 && r[1] + r[3] > 148),
        "Root occluder must be excluded from the shared desktop patch"
    );
    // Popup ownership and named-pixmap composition, including outside the owner.
    use x11rb::protocol::xproto::{AtomEnum, ConfigureWindowAux, PropMode};
    use x11rb::wrapper::ConnectionExt as _;
    let atom = |name: &[u8]| {
        link.conn
            .intern_atom(false, name)
            .unwrap()
            .reply()
            .unwrap()
            .atom
    };
    link.conn
        .change_property32(
            PropMode::REPLACE,
            cover,
            atom(b"_NET_WM_WINDOW_TYPE"),
            AtomEnum::ATOM,
            &[atom(b"_NET_WM_WINDOW_TYPE_DOCK")],
        )
        .unwrap()
        .check()
        .unwrap();
    let started = std::time::Instant::now();
    while !crate::platform::x11::windows::observed_system_catalogue()
        .iter()
        .any(|p| p.id == cover)
    {
        assert!(
            started.elapsed() < std::time::Duration::from_millis(500),
            "Shell map observation waited for periodic catalogue refresh"
        );
        std::thread::sleep(std::time::Duration::from_millis(5));
    }
    // Qt may map a one-pixel helper before its first real menu geometry.
    link.conn.unmap_window(cover).unwrap().check().unwrap();
    link.conn
        .configure_window(cover, &ConfigureWindowAux::new().width(1).height(1))
        .unwrap()
        .check()
        .unwrap();
    link.conn.map_window(cover).unwrap().check().unwrap();
    std::thread::sleep(std::time::Duration::from_millis(70));
    link.conn
        .configure_window(cover, &ConfigureWindowAux::new().width(128).height(96))
        .unwrap()
        .check()
        .unwrap();
    let started = std::time::Instant::now();
    while !crate::platform::x11::windows::observed_system_catalogue()
        .iter()
        .any(|p| p.id == cover && p.width == 128)
    {
        assert!(
            started.elapsed() < std::time::Duration::from_millis(500),
            "Mapped helper's final menu geometry was missed"
        );
        std::thread::sleep(std::time::Duration::from_millis(5));
    }
    let panels = crate::platform::x11::windows::system_catalogue().unwrap();
    assert!(panels.iter().any(|p| p.id == cover));
    assert!(!panels.iter().any(|p| p.id == window));
    link.conn
        .change_property32(
            PropMode::REPLACE,
            cover,
            atom(b"_NET_WM_WINDOW_TYPE"),
            AtomEnum::ATOM,
            &[atom(b"_NET_WM_WINDOW_TYPE_DESKTOP")],
        )
        .unwrap()
        .check()
        .unwrap();
    assert!(!crate::platform::x11::windows::system_catalogue()
        .unwrap()
        .iter()
        .any(|p| p.id == cover));
    let started = std::time::Instant::now();
    while crate::platform::x11::windows::observed_system_catalogue()
        .iter()
        .any(|p| p.id == cover)
    {
        assert!(
            started.elapsed() < std::time::Duration::from_millis(500),
            "Shell property observation did not update immediately"
        );
        std::thread::sleep(std::time::Duration::from_millis(5));
    }

    assert!(crate::platform::x11::windows::window_popups(&link, window)
        .unwrap()
        .is_empty());
    link.conn
        .change_property32(
            PropMode::REPLACE,
            cover,
            atom(b"WM_TRANSIENT_FOR"),
            AtomEnum::WINDOW,
            &[window],
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn
        .change_property32(
            PropMode::REPLACE,
            cover,
            atom(b"_NET_WM_WINDOW_TYPE"),
            AtomEnum::ATOM,
            &[atom(b"_NET_WM_WINDOW_TYPE_POPUP_MENU")],
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn
        .configure_window(cover, &ConfigureWindowAux::new().x(180).y(120))
        .unwrap()
        .check()
        .unwrap();
    assert_eq!(
        crate::platform::x11::windows::window_popups(&link, window).unwrap()[0].id,
        cover
    );
    link.conn
        .change_window_attributes(
            cover,
            &x11rb::protocol::xproto::ChangeWindowAttributesAux::new().override_redirect(0),
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn
        .change_property32(
            PropMode::REPLACE,
            cover,
            atom(b"_NET_WM_WINDOW_TYPE"),
            AtomEnum::ATOM,
            &[atom(b"_NET_WM_WINDOW_TYPE_NORMAL")],
        )
        .unwrap()
        .check()
        .unwrap();
    let popups = crate::platform::x11::windows::window_popups(&link, window).unwrap();
    assert_eq!(popups.len(), 1);
    assert_eq!(popups[0].id, cover);
    assert_eq!(
        crate::platform::x11::windows::capture_bounds((100, 100, 128, 96), &popups),
        (100, 100, 208, 116)
    );
    let expanded = X11Capture::window(window, 208, 116).unwrap();
    let popup = X11Capture::window(cover, 32, 32).unwrap();
    let rect = MonitorRect {
        index: 0,
        x: 0,
        y: 0,
        width: 128,
        height: 96,
    };
    let combined = expanded
        .atlas_layers(
            &[
                (&expanded, rect, 0, 0, 128, 96),
                (&popup, rect, 80, 20, 128, 96),
            ],
            0,
        )
        .unwrap();
    for (x, y, rgb) in [(10, 10, [0, 0, 255]), (200, 100, [255, 0, 0])] {
        let i = y * combined.stride as usize + x * 4;
        assert_eq!(
            &combined.bgra[i..i + 3],
            &rgb,
            "Owner and out-of-bounds popup must share one capture"
        );
    }
    drop(popup);
    drop(expanded);
    drop(root_capture);
    drop(capture);
    link.conn.free_gc(gc).unwrap();
    link.conn.destroy_window(cover).unwrap();
    link.conn.destroy_window(window).unwrap();
    link.conn.flush().unwrap();
}
#[test]
#[ignore = "writes only private synthetic Xvfb pixels; requires FLOATDESK_SYNTHETIC_DISPLAY=1"]
fn server_capture_tracks_third_output_with_nonzero_desktop_origin() {
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    let link = X11Link::open().unwrap();
    let gc = link.conn.generate_id().unwrap();
    link.conn
        .create_gc(gc, link.root, &CreateGCAux::new())
        .unwrap()
        .check()
        .unwrap();
    for (x, y, color) in [
        (0, 1600, 0xFF0000u32),
        (2560, 1600, 0x00FF00),
        (0, 3200, 0x0000FF),
        (2560, 3200, 0xFFFF00),
    ] {
        link.conn
            .change_gc(
                gc,
                &x11rb::protocol::xproto::ChangeGCAux::new().foreground(color),
            )
            .unwrap()
            .check()
            .unwrap();
        link.conn
            .poly_fill_rectangle(
                link.root,
                gc,
                &[Rectangle {
                    x,
                    y,
                    width: 2560,
                    height: 1600,
                }],
            )
            .unwrap()
            .check()
            .unwrap();
    }
    let whole = MonitorRect {
        index: 0,
        x: 0,
        y: 1600,
        width: 5120,
        height: 3200,
    };
    let third = MonitorRect {
        index: 0,
        x: 0,
        y: 3200,
        width: 2560,
        height: 1600,
    };
    let mut capture = X11Capture::open_scaled(whole, 512, 320).unwrap();
    let frame = capture.poll(Duration::ZERO, true).unwrap().unwrap();
    for (x, y, bgr) in [
        (128, 80, [0, 0, 255]),
        (384, 80, [0, 255, 0]),
        (128, 240, [255, 0, 0]),
        (384, 240, [0, 255, 255]),
    ] {
        let offset = y * frame.stride as usize + x * 4;
        assert_eq!(frame.bgra[offset..offset + 3], bgr);
    }
    capture.retarget(third).unwrap();
    let frame = capture.poll(Duration::ZERO, true).unwrap().unwrap();
    let offset = 160 * frame.stride as usize + 256 * 4;
    assert_eq!(frame.bgra[offset..offset + 3], [255, 0, 0]);
    link.conn
        .change_gc(
            gc,
            &x11rb::protocol::xproto::ChangeGCAux::new().foreground(0xFFFFFFu32),
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn
        .poly_fill_rectangle(
            link.root,
            gc,
            &[Rectangle {
                x: 1200,
                y: 3900,
                width: 160,
                height: 200,
            }],
        )
        .unwrap()
        .check()
        .unwrap();
    let frame = capture.poll(Duration::ZERO, true).unwrap().unwrap();
    assert_eq!(frame.bgra[offset..offset + 3], [255, 255, 255]);
    capture
        .retarget(MonitorRect {
            x: 0,
            y: 1600,
            ..third
        })
        .unwrap();
    let frame = capture.poll(Duration::ZERO, true).unwrap().unwrap();
    assert_eq!(frame.bgra[offset..offset + 3], [0, 0, 255]);
    capture.retarget(third).unwrap();
    let frame = capture.poll(Duration::ZERO, true).unwrap().unwrap();
    assert_eq!(frame.bgra[offset..offset + 3], [255, 255, 255]);
    link.conn.free_gc(gc).unwrap().check().unwrap();
}

#[test]
#[ignore = "writes synthetic pixels; run only on a private Xvfb with FLOATDESK_SYNTHETIC_DISPLAY=1"]
fn server_downscale_keeps_crop_and_child_pixels() {
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    let link = X11Link::open().unwrap();
    let gc = link.conn.generate_id().unwrap();
    link.conn
        .create_gc(gc, link.root, &CreateGCAux::new())
        .unwrap()
        .check()
        .unwrap();
    for (x, y, color) in [
        (128, 64, 0xFF0000u32),
        (384, 64, 0x00FF00),
        (128, 256, 0x0000FF),
        (384, 256, 0xFFFFFF),
    ] {
        link.conn
            .change_gc(
                gc,
                &x11rb::protocol::xproto::ChangeGCAux::new().foreground(color),
            )
            .unwrap();
        link.conn
            .poly_fill_rectangle(
                link.root,
                gc,
                &[Rectangle {
                    x,
                    y,
                    width: 256,
                    height: 192,
                }],
            )
            .unwrap();
    }
    let child = link.conn.generate_id().unwrap();
    link.conn
        .create_window(
            0,
            child,
            link.root,
            160,
            96,
            64,
            64,
            0,
            WindowClass::INPUT_OUTPUT,
            0,
            &CreateWindowAux::new().background_pixel(0xFFFF00u32),
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn.map_window(child).unwrap().check().unwrap();
    link.conn.flush().unwrap();
    let mut capture = X11Capture::open_scaled(
        MonitorRect {
            index: 0,
            x: 128,
            y: 64,
            width: 512,
            height: 384,
        },
        256,
        192,
    )
    .unwrap();
    assert!(capture.render.is_some());
    let frame = capture.poll(Duration::ZERO, true).unwrap().unwrap();
    assert_eq!((frame.width, frame.height), (256, 192));
    for (x, y, bgr) in [
        (64, 48, [0, 0, 255]),
        (192, 48, [0, 255, 0]),
        (64, 144, [255, 0, 0]),
        (192, 144, [255, 255, 255]),
        (24, 24, [0, 255, 255]),
    ] {
        let offset = y * frame.stride as usize + x * 4;
        assert_eq!(frame.bgra[offset..offset + 3], bgr, "pixel {x},{y}");
    }
    link.conn.destroy_window(child).unwrap();
    link.conn.free_gc(gc).unwrap();
    link.conn.flush().unwrap();
}
#[test]
#[ignore = "writes synthetic pixels; run only on a private Xvfb with FLOATDESK_SYNTHETIC_DISPLAY=1"]
fn odd_sized_window_is_captured_pixel_for_pixel() {
    assert_eq!(
        std::env::var("FLOATDESK_SYNTHETIC_DISPLAY").as_deref(),
        Ok("1")
    );
    const WIDTH: u16 = 201;
    const HEIGHT: u16 = 101;
    let link = X11Link::open().unwrap();
    let window = link.conn.generate_id().unwrap();
    let screen = &link.conn.setup().roots[link.screen];
    let look = CreateWindowAux::new()
        .background_pixel(0)
        .override_redirect(1);
    link.conn
        .create_window(
            screen.root_depth,
            window,
            screen.root,
            700,
            500,
            WIDTH,
            HEIGHT,
            0,
            WindowClass::INPUT_OUTPUT,
            screen.root_visual,
            &look,
        )
        .unwrap()
        .check()
        .unwrap();
    link.conn.map_window(window).unwrap().check().unwrap();
    // The window sends frames of whole blocks, so the capture is larger than the window.
    let capture = X11Capture::window(window, 208, 128).unwrap();
    let gc = link.conn.generate_id().unwrap();
    let white = CreateGCAux::new().foreground(0xffffff);
    link.conn.create_gc(gc, window, &white).unwrap();
    let rows: Vec<_> = (0..HEIGHT as i16)
        .step_by(2)
        .map(|y| Rectangle {
            x: 0,
            y,
            width: WIDTH,
            height: 1,
        })
        .collect();
    link.conn
        .poly_fill_rectangle(window, gc, &rows)
        .unwrap()
        .check()
        .unwrap();
    let whole = MonitorRect {
        index: 0,
        x: 0,
        y: 0,
        width: WIDTH.into(),
        height: HEIGHT.into(),
    };
    let frame = capture
        .atlas_padded(&[(whole, 0, 0, WIDTH, HEIGHT)], 0)
        .unwrap();
    for y in 0..usize::from(HEIGHT) {
        for x in 0..usize::from(WIDTH) {
            let at = y * frame.stride as usize + x * 4;
            let expected = if y % 2 == 0 { [255; 3] } else { [0; 3] };
            assert_eq!(frame.bgra[at..at + 3], expected, "pixel {x},{y}");
        }
    }
    link.conn.destroy_window(window).unwrap().check().unwrap();
}

#[test]
#[ignore = "read-only timing on an explicitly selected live X11 display"]
fn benchmark_full_vs_scaled_readback() {
    let sources = crate::platform::x11::monitor_pool::MonitorPool::observer()
        .sources()
        .unwrap();
    let rect = crate::platform::x11::monitor_pool::desktop_rect(&sources).unwrap();
    let (w, h) = crate::platform::x11::monitor_pool::stream_size(rect);
    for scaled in [false, true] {
        let mut capture = if scaled {
            X11Capture::open_scaled(rect, w, h)
        } else {
            X11Capture::open(rect)
        }
        .unwrap();
        let started = Instant::now();
        for _ in 0..15 {
            let frame = capture.poll(Duration::ZERO, true).unwrap().unwrap();
            std::hint::black_box(frame);
        }
        eprintln!(
            "capture scaled={scaled} source={}x{} read={}x{} average_ms={:.2}",
            rect.width,
            rect.height,
            capture.width,
            capture.height,
            started.elapsed().as_secs_f64() * 1000.0 / 15.0
        );
    }
}
