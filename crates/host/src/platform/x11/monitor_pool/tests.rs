//! Parsing and arrangement rules, without a display.

use super::layout::{
    added_position, arrangement_draft, moved_positions, resize_layout, target_geometry,
    validate_connectivity,
};
use super::outputs::{ordered_sources, output_role, parse_geometry, parse_outputs};
use super::*;
#[test]
fn applies_whole_arrangement_without_invalid_intermediate_states() {
    let rows=parse_outputs("eDP-1 connected primary 100x100+0+0\nVirtual-1-1 connected 100x100+100+0\nVirtual-1-2 connected 100x100+200+0\n");
    let draft = serde_json::json!([
        {"name":"eDP-1","x":0,"y":0,"width":100,"height":100},
        {"name":"Virtual-1-1","x":-100,"y":0,"width":100,"height":100},
        {"name":"Virtual-1-2","x":-200,"y":0,"width":100,"height":100}]);
    let placed = arrangement_draft(&rows, &draft, (1000, 1000)).unwrap();
    assert_eq!(placed[0].geometry, Some((200, 0, 100, 100)));
    assert!(placed[0].primary);
    assert!(!placed[1].primary);
    for (field, value) in [("x", -201), ("x", -199), ("width", 99)] {
        let mut invalid = draft.clone();
        invalid[2][field] = value.into();
        assert!(arrangement_draft(&rows, &invalid, (1000, 1000)).is_err());
    }
    let mut duplicate = draft.clone();
    duplicate[2]["name"] = "eDP-1".into();
    assert!(arrangement_draft(&rows, &duplicate, (1000, 1000)).is_err());
    assert!(arrangement_draft(&rows, &draft, (299, 1000)).is_err());
}
#[test]
fn explicit_resume_only_adopts_active_virtual_outputs() {
    let rows=parse_outputs("eDP-1 connected primary 100x100+0+0\nVirtual-1-1 connected 100x100+100+0\nVirtual-1-2 connected\n");
    assert_eq!(
        resume_outputs("eDP-1,Virtual-1-1,Virtual-1-2,unknown", &rows),
        BTreeSet::from(["Virtual-1-1".into()])
    );
}
#[test]
fn rejects_orphans_corner_contacts_and_bridge_removal() {
    let rows=parse_outputs("eDP-1 connected primary 100x100+0+0\nVirtual-1-1 connected 100x100+100+0\nVirtual-1-2 connected 100x100+200+0\n");
    assert!(validate_connectivity(&rows, "Virtual-1-1", None).is_err());
    assert!(validate_connectivity(&rows, "Virtual-1-2", Some((201, 0, 100, 100))).is_err());
    assert!(validate_connectivity(&rows, "Virtual-1-2", Some((200, 100, 100, 100))).is_err());
    assert!(validate_connectivity(&rows, "Virtual-1-2", Some((0, 100, 100, 100))).is_ok());
    assert!(validate_connectivity(&rows, "Virtual-1-2", None).is_ok());
    assert!(validate_connectivity(&rows, "Virtual-1-1", Some((100, 0, 90, 100))).is_err());
    assert!(validate_connectivity(&rows, "Virtual-1-1", Some((90, 0, 120, 100))).is_err());
}
#[test]
fn add_attaches_to_actual_rightmost_screen_and_invalid_layout_can_be_repaired() {
    let rows = parse_outputs(
        "eDP-1 connected primary 100x100+0+0\nVirtual-1-1 connected 100x100+100+80\n",
    );
    assert_eq!(added_position(&rows), (200, 80));
    assert!(validate_connectivity(&rows, "Virtual-1-2", Some((200, 80, 100, 100))).is_ok());
    let invalid=parse_outputs("eDP-1 connected primary 100x100+0+0\nVirtual-1-1 connected 100x100+200+0\nVirtual-1-2 connected 100x100+400+0\n");
    assert!(validate_connectivity(&invalid, "Virtual-1-1", Some((100, 0, 100, 100))).is_ok());
    assert!(validate_connectivity(&invalid, "Virtual-1-1", Some((300, 100, 100, 100))).is_err());
}
#[test]
fn removes_an_overlapping_virtual_output_by_connector() {
    let rows = parse_outputs(
        "eDP-1 connected primary 100x100+100+0\nVirtual-1-1 connected 100x100+0+0\nVirtual-1-2 connected 100x100+100+100\nVirtual-1-3 connected 100x100+0+100\nVirtual-1-4 connected 100x100+0+0\n",
    );
    assert!(validate_connectivity(&rows, "Virtual-1-4", None).is_ok());
    assert!(validate_connectivity(&rows, "Virtual-1-2", None).is_err());
}
#[test]
fn rejects_overlap_and_translates_top_left_moves() {
    let rows =
        parse_outputs("eDP-1 connected primary 100x100+0+0\nVirtual-1-1 connected 100x100+100+0\n");
    assert!(validate_connectivity(&rows, "Virtual-1-1", Some((99, 0, 100, 100))).is_err());
    assert!(validate_connectivity(&rows, "Virtual-1-1", Some((0, 0, 100, 100))).is_err());
    assert!(validate_connectivity(&rows, "Virtual-1-1", Some((-100, 0, 100, 100))).is_ok());
    assert_eq!(
        moved_positions(&rows, "Virtual-1-1", -100, 0, (16384, 16384)).unwrap(),
        vec![("eDP-1".into(), 100, 0), ("Virtual-1-1".into(), 0, 0)]
    );
    assert_eq!(
        moved_positions(&rows, "Virtual-1-1", 0, -100, (16384, 16384)).unwrap(),
        vec![("eDP-1".into(), 0, 100), ("Virtual-1-1".into(), 0, 0)]
    );
    assert!(moved_positions(&rows, "Virtual-1-1", -16384, 0, (16384, 16384)).is_err());
}
#[test]
fn identities_and_order_do_not_follow_primary_or_position() {
    let mut rows = parse_outputs(
        "Virtual-1-1 connected primary 1920x1080+0+0\neDP-1 connected 2560x1600+1920+0\n",
    );
    let before = ordered_sources(rows.clone()).unwrap();
    rows[0].primary = false;
    rows[1].primary = true;
    assert_eq!(ordered_sources(rows).unwrap(), before);
    assert_eq!(before[0].0, "eDP-1");
    assert_eq!(before[1].0, "Virtual-1-1");
    assert_eq!(output_role("Virtual-1-1"), 1);
}
#[test]
fn resize_reflows_connected_chain_without_overlaps() {
    let rows=parse_outputs("eDP-1 connected primary 100x100+0+0\nVirtual-1-1 connected 100x100+100+0\nVirtual-1-2 connected 100x100+200+0\n");
    for (w, h) in [(50, 50), (200, 200), (150, 50)] {
        let planned = resize_layout(&rows, "Virtual-1-1", w, h, (16384, 16384)).unwrap();
        assert_eq!(
            target_geometry(&planned, "Virtual-1-1").map(|r| (r.2, r.3)),
            Some((w, h))
        );
        assert!(validate_connectivity(
            &planned,
            "Virtual-1-1",
            target_geometry(&planned, "Virtual-1-1")
        )
        .is_ok());
        assert!(planned[0].primary);
    }
}
#[test]
fn lowest_refresh_includes_sub_hz() {
    let output=parse_outputs("Virtual-1-1 connected\n   1920x1080_60 60.00\n   1920x1080_0.1 0.10\n   1920x1080_1 1.00\n   1280x720_0.1 0.10\n").remove(0);
    assert_eq!(output.lowest_mode(1920, 1080).unwrap().hz, 0.1);
    assert!(output.lowest_mode(2560, 1600).is_none());
    assert_eq!(output.lowest_mode(1280, 720).unwrap().hz, 0.1);
}
#[test]
fn combines_arrangement_and_bounds_stream_size() {
    let rect = |index, x, y, width, height| MonitorRect {
        index,
        x,
        y,
        width,
        height,
    };
    let side = vec![
        ("a".into(), rect(0, 0, 0, 1920, 1080)),
        ("b".into(), rect(1, 1920, 0, 1920, 1080)),
    ];
    assert_eq!(desktop_rect(&side).unwrap(), rect(0, 0, 0, 3840, 1080));
    assert_eq!(stream_size(desktop_rect(&side).unwrap()), (3840, 1080));
    let offset = vec![
        ("a".into(), rect(0, -1920, -1080, 1920, 1080)),
        ("b".into(), rect(1, 0, 0, 2560, 1600)),
    ];
    assert_eq!(
        desktop_rect(&offset).unwrap(),
        rect(0, -1920, -1080, 4480, 2680)
    );
    let (w, h) = stream_size(desktop_rect(&offset).unwrap());
    assert!(w <= 4096 && h <= 2160 && w % 2 == 0 && h % 2 == 0);
    assert!((f64::from(w) / f64::from(h) - 4480.0 / 2680.0).abs() < 0.003);
    let stacked = vec![
        ("a".into(), rect(0, 0, 0, 1920, 1080)),
        ("b".into(), rect(1, 0, 1080, 1920, 1080)),
    ];
    assert_eq!(desktop_rect(&stacked).unwrap(), rect(0, 0, 0, 1920, 2160));
}
#[test]
fn parses_signed_geometry() {
    assert_eq!(
        parse_geometry("1920x1080-1920+40"),
        Some((-1920, 40, 1920, 1080))
    );
    assert_eq!(
        parse_geometry("1280x720+2560-720"),
        Some((2560, -720, 1280, 720))
    );
    assert_eq!(parse_geometry("1920x1080"), None);
}
#[test]
fn parses_inactive_pool_and_active_geometry() {
    let o=parse_outputs("eDP-1 connected primary 2560x1600+0+0\n   2560x1600 60.00*+\nVirtual-1-1 connected\n   1920x1080_60 59.93\n");
    assert_eq!(o.len(), 2);
    assert_eq!(o[0].geometry, Some((0, 0, 2560, 1600)));
    assert!(o[1].geometry.is_none());
    assert_eq!(o[1].modes[0].width, 1920);
    assert!(virtual_name("Virtual-1-1"));
    assert!(!virtual_name("eDP-1"));
}
