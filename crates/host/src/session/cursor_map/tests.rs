use super::*;
fn pane(x: f64, depth: f64, source: [f64; 4]) -> Surface {
    Surface {
        key: format!("pane:{x}:{depth}"),
        points: [[x, 0.], [x + 1., 0.], [x + 1., 1.], [x, 1.]],
        source,
        depth,
    }
}
#[test]
fn front_occlusion_and_aligned_gap_crossing() {
    let surfaces = vec![
        pane(0., 2., [0., 0., 100., 100.]),
        pane(0.4, 1., [200., 0., 300., 100.]),
        pane(2., 0.5, [400., 0., 500., 100.]),
    ];
    let mut r = Router::default();
    assert_eq!(
        r.advance(&surfaces, [20., 50.], [30., 0.], [0.01, 0.01]),
        Some([210., 50.])
    );
    let p = r
        .advance(&surfaces, [210., 50.], [110., 0.], [0.01, 0.01])
        .unwrap();
    assert_eq!(p, [400., 50.]);
}
#[test]
fn reaching_a_panel_shadow_at_the_end_of_a_step_transfers_ownership() {
    let desktop = pane(0., 2., [0., 0., 100., 100.]);
    let panel = pane(0.5, 1., [50., 0., 60., 100.]);
    let mut router = Router::default();
    let surfaces = [desktop, panel];
    router
        .advance(&surfaces, [25., 50.], [0.25, 0.], [1., 1.])
        .unwrap();
    assert_eq!(router.location(&surfaces).unwrap().0, surfaces[1].key);
    router
        .advance(&surfaces, [50., 50.], [0., 0.], [1., 1.])
        .unwrap();
    assert_eq!(router.location(&surfaces).unwrap().0, surfaces[1].key);
}

#[test]
fn mirrored_root_warp_does_not_take_ownership_from_a_panel() {
    let mut desktop = pane(0., 2., [0., 0., 100., 100.]);
    desktop.key = "desktop".into();
    let panel = pane(0.5, 1., [10., 0., 20., 100.]);
    let surfaces = [desktop, panel];
    let mut router = Router::default();
    router
        .advance(&surfaces, [25., 50.], [0.5, 0.], [1., 1.])
        .unwrap();
    let point = router.virtual_position();
    router.observe_root_warp([10., 50.], None);
    router
        .advance(&surfaces, [10., 50.], [0., 0.], [1., 1.])
        .unwrap();
    assert_eq!(router.location(&surfaces).unwrap().0, surfaces[1].key);
    assert_eq!(router.virtual_position(), point);
    router
        .advance(&surfaces, [10., 50.], [-0.5, 0.], [1., 1.])
        .unwrap();
    assert_eq!(router.location(&surfaces).unwrap().0, "desktop");
}

#[test]
fn desktop_keeps_ownership_after_its_own_mirror_warp() {
    let mut desktop = pane(0., 2., [0., 0., 100., 100.]);
    desktop.key = "desktop".into();
    let surfaces = [desktop];
    let mut router = Router::default();
    assert!(router.claim_exact(&surfaces, "desktop", [25., 50.]));
    let point = router.virtual_position();
    router.observe_root_warp([25., 50.], Some([25., 50.]));
    assert_eq!(router.virtual_position(), point);
    assert_eq!(router.location(&surfaces).unwrap().0, "desktop");
    router.observe_root_warp([28., 50.], Some([25., 50.]));
    assert!(router.location(&surfaces).is_none());
}

#[test]
fn cursor_stays_in_owned_space_when_its_content_changes() {
    let mut surfaces = vec![
        pane(0., 2., [0., 0., 100., 100.]),
        pane(0.4, 1., [200., 0., 300., 100.]),
    ];
    let mut router = Router::default();
    assert_eq!(
        router.advance(&surfaces, [20., 50.], [30., 0.], [0.01, 0.01]),
        Some([210., 50.])
    );
    let (key, uv, _) = router.location(&surfaces).unwrap();
    surfaces[1].source = [500., 100., 700., 300.];
    let root = router
        .advance(&surfaces, [210., 50.], [0., 0.], [0.01, 0.01])
        .unwrap();
    assert!((root[0] - 520.).abs() < 0.00001 && (root[1] - 200.).abs() < 0.00001);
    let (next, local, _) = router.location(&surfaces).unwrap();
    assert_eq!(key, next);
    assert_eq!(uv, local);
}
#[test]
fn explicit_claim_disambiguates_mirrored_sources() {
    let a = pane(0., 2., [0., 0., 100., 100.]);
    let mut b = pane(2., 1., [0., 0., 100., 100.]);
    b.key = "magnifier".into();
    let surfaces = vec![a, b];
    let mut router = Router::default();
    assert!(router.claim(&surfaces, "magnifier", [25., 50.]));
    assert_eq!(router.location(&surfaces).unwrap().0, "magnifier");
    assert_eq!(
        router.advance(&surfaces, [25., 50.], [0., 0.], [0.01, 0.01]),
        Some([25., 50.])
    );
    assert!(!router.claim(&surfaces, "missing", [25., 50.]));
}
#[test]
fn hand_pointer_claim_retains_its_surface_in_overlapping_cursor_space() {
    let mut desktop = pane(0., 2., [0., 0., 100., 100.]);
    desktop.key = "desktop".into();
    let mut panel = pane(0., 1., [200., 0., 300., 100.]);
    panel.key = "panel".into();
    let mut router = Router::default();
    let surfaces = [desktop, panel];
    assert!(router.claim_exact(&surfaces, "desktop", [25., 50.]));
    assert_eq!(router.location(&surfaces).unwrap().0, "desktop");
    assert!(router.claim_exact(&surfaces, "panel", [250., 50.]));
    assert_eq!(router.location(&surfaces).unwrap().2, [250., 50.]);
}
#[test]
fn virtual_position_is_authoritative_and_clamps_inside_its_owner() {
    let desktop = Surface {
        key: "desktop".into(),
        points: [[0., 0.], [1000., 0.], [1000., 1000.], [0., 1000.]],
        source: [0., 0., 1000., 1000.],
        depth: 2.,
    };
    let magnifier = Surface {
        key: "magnifier".into(),
        points: [[0., 1000.], [1000., 1000.], [1000., 2000.], [0., 2000.]],
        source: [0., 0., 500., 500.],
        depth: 1.,
    };
    let mut surfaces = vec![desktop, magnifier];
    let mut router = Router::default();
    assert_eq!(
        router.advance(&surfaces, [500., 900.], [0., 600.], [1., 1.]),
        Some([250., 250.])
    );
    assert_eq!(router.virtual_position(), Some([500., 1500.]));
    surfaces[1].source = [100., 200., 1100., 1200.];
    assert_eq!(
        router.advance(&surfaces, [250., 250.], [0., 0.], [1., 1.]),
        Some([600., 700.])
    );
    assert_eq!(router.virtual_position(), Some([500., 1500.]));
    // A reload gap cannot reassign this cursor to a duplicated desktop image.
    assert_eq!(
        router.advance(&surfaces[..1], [600., 700.], [0., 0.], [1., 1.]),
        None
    );
    assert_eq!(router.virtual_position(), Some([500., 1500.]));
    surfaces[1].points = [[0., 1000.], [400., 1000.], [400., 1400.], [0., 1400.]];
    assert_eq!(
        router.advance(&surfaces, [600., 700.], [0., 0.], [1., 1.]),
        Some([1100., 1200.])
    );
    assert_eq!(router.virtual_position(), Some([400., 1400.]));
}
#[test]
fn first_motion_recovers_at_nearest_surface_after_the_owning_pane_closes() {
    let desktop = Surface {
        key: "desktop".into(),
        points: [[0., 0.], [100., 0.], [100., 100.], [0., 100.]],
        source: [0., 0., 100., 100.],
        depth: 2.,
    };
    let pane = Surface {
        key: "magnifier".into(),
        points: [[120., 0.], [220., 0.], [220., 100.], [120., 100.]],
        source: [0., 0., 100., 100.],
        depth: 1.,
    };
    let panel = Surface {
        key: "panel".into(),
        points: [[175., 0.], [275., 0.], [275., 100.], [175., 100.]],
        source: [0., 0., 100., 100.],
        depth: 1.,
    };
    let surfaces = [desktop, panel, pane];
    let mut router = Router::default();
    let root = [40., 50.];
    assert!(router.claim_exact(&surfaces, "magnifier", root));
    assert!(router
        .advance(&surfaces[..2], root, [0., 0.], [1., 1.])
        .is_none());
    assert_eq!(router.virtual_position(), Some([160., 50.]));

    let mut desktop_only = Router::default();
    assert!(desktop_only.claim_exact(&surfaces, "magnifier", root));
    assert_eq!(
        desktop_only.advance(&surfaces[..1], root, [-1., 0.], [1., 1.]),
        Some([99., 50.])
    );
    assert_eq!(
        router.advance(&surfaces[..2], root, [1., 0.], [1., 1.]),
        Some([1., 50.])
    );
    assert_eq!(router.virtual_position(), Some([176., 50.]));
    assert_eq!(router.location(&surfaces[..2]).unwrap().0, "panel");
}
#[test]
fn sleep_retains_virtual_cursor_until_physical_desktop_use() {
    let surfaces = vec![pane(0., 1., [0., 0., 100., 100.])];
    let mut router = Router::default();
    router.claim(&surfaces, &surfaces[0].key, [25., 50.]);
    router.inactive([0., 0.]);
    assert_eq!(router.virtual_position(), Some([0.25, 0.5]));
    router.inactive([1., 0.]);
    assert_eq!(router.virtual_position(), None);
}
#[test]
fn outward_motion_keeps_os_cursor_at_logical_edge() {
    let mut magnifier = pane(0., 1., [0., 0., 500., 500.]);
    magnifier.points = [[0., 1000.], [1000., 1000.], [1000., 2000.], [0., 2000.]];
    let surfaces = [magnifier];
    let mut router = Router::default();
    assert!(router.claim(&surfaces, &surfaces[0].key, [250., 250.]));
    for _ in 0..2 {
        assert_eq!(
            router.advance(&surfaces, [250., 550.], [0., 600.], [1., 1.]),
            Some([250., 500.])
        );
        assert_eq!(router.virtual_position(), Some([500., 2000.]));
    }
}
#[test]
fn protruding_magnifier_blocks_exposed_edges_and_hides_desktop() {
    let desktop = pane(0., 2., [0., 0., 100., 100.]);
    let mut pane = pane(0.25, 1., [200., 200., 300., 300.]);
    pane.points = [[0.25, 0.75], [0.75, 0.75], [0.75, 1.5], [0.25, 1.5]];
    let surfaces = [desktop, pane];
    let mut router = Router::default();
    assert!(router.claim(&surfaces, &surfaces[0].key, [50., 90.]));
    assert_eq!(router.location(&surfaces).unwrap().0, surfaces[1].key);
    router.advance(&surfaces, [0., 0.], [0., 0.5], [1., 1.]);
    router.advance(&surfaces, [0., 0.], [1., 0.], [1., 1.]);
    assert_eq!(router.virtual_position(), Some([0.75, 1.4]));
    router.advance(&surfaces, [0., 0.], [0., 1.], [1., 1.]);
    assert_eq!(router.virtual_position(), Some([0.75, 1.5]));
    router.advance(&surfaces, [0., 0.], [0., -1.], [1., 1.]);
    assert_eq!(router.location(&surfaces).unwrap().0, surfaces[0].key);
}
#[test]
fn diagonal_motion_cannot_detour_or_cross_a_corner() {
    let a = pane(0., 2., [0., 0., 100., 100.]);
    let mut b = pane(1., 1., [200., 200., 300., 300.]);
    b.points = [[1., 1.], [2., 1.], [2., 2.], [1., 2.]];
    let surfaces = [a, b];
    let mut r = Router::default();
    assert!(r.claim(&surfaces, &surfaces[0].key, [50., 50.]));
    for _ in 0..2 {
        assert_eq!(
            r.advance(&surfaces, [50., 50.], [1., 1.], [1., 1.]),
            Some([100., 100.])
        );
    }

    let right = pane(1., 1., [200., 0., 300., 100.]);
    let mut above = pane(1., 1., [400., 0., 500., 100.]);
    above.points = [[1., 1.], [2., 1.], [2., 2.], [1., 2.]];
    let surfaces = [surfaces[0].clone(), right, above];
    let mut corner = Router::default();
    assert!(corner.claim(&surfaces, &surfaces[0].key, [50., 50.]));
    assert_eq!(
        corner.advance(&surfaces, [50., 50.], [1., 1.], [1., 1.]),
        Some([100., 100.])
    );
    let mut r = Router::default();
    assert!(r.claim(&surfaces, &surfaces[0].key, [50., 90.]));
    r.advance(&surfaces, [50., 90.], [1., 1.], [1., 1.]);
    let point = r.virtual_position().unwrap();
    assert!((point[0] - 0.6).abs() < 1e-12);
    assert_eq!(point[1], 1.0);
}
#[test]
fn gap_crossing_preserves_the_coordinate_at_the_exit_face() {
    let a = pane(0., 2., [0., 0., 100., 100.]);
    let mut b = pane(0., 1., [200., 200., 300., 300.]);
    b.points = [[0., 2.], [1., 2.], [1., 3.], [0., 3.]];
    let surfaces = [a, b];
    let mut r = Router::default();
    assert!(r.claim(&surfaces, &surfaces[0].key, [25., 50.]));
    r.advance(&surfaces, [25., 50.], [0.5, 1.], [1., 1.])
        .unwrap();
    assert_eq!(r.virtual_position(), Some([0.5, 2.]));
}
#[test]
fn physical_motion_enters_and_leaves_a_contained_foreground_pane() {
    let desktop = Surface {
        key: "desktop".into(),
        points: [[0., 0.], [100., 0.], [100., 100.], [0., 100.]],
        source: [0., 0., 100., 100.],
        depth: 2.,
    };
    let magnifier = Surface {
        key: "magnifier".into(),
        points: [[30., 30.], [70., 30.], [70., 70.], [30., 70.]],
        source: [0., 0., 100., 100.],
        depth: 1.,
    };
    let surfaces = [desktop, magnifier];
    let mut router = Router::default();
    let root = [20., 50.];
    assert!(router.claim_exact(&surfaces, "desktop", root));
    router
        .advance(&surfaces, root, [20., 0.], [1., 1.])
        .unwrap();
    assert_eq!(router.location(&surfaces).unwrap().0, "magnifier");
    assert_eq!(router.virtual_position(), Some([40., 50.]));
    router
        .advance(&surfaces, root, [40., 0.], [1., 1.])
        .unwrap();
    assert_eq!(router.location(&surfaces).unwrap().0, "desktop");
    assert_eq!(router.virtual_position(), Some([80., 50.]));
}
#[test]
fn invalid_maps_rejected() {
    assert!(!pane(0., f64::NAN, [0., 0., 1., 1.]).valid());
}
