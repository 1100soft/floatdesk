//! The bytes on the wire and the rules for peers of another version.

mod roundtrip {
    use crate::control::*;

    #[test]
    fn workspace_json_roundtrip_and_utf8_validation() {
        let packet = ControlPacket::Workspace {
            json: "{\"type\":\"status\"}".into(),
        };
        assert!(
            matches!(decode_packet(&packet.encode()).unwrap(),ControlPacket::Workspace{json} if json.contains("status"))
        );
        let mut invalid = ControlPacket::Workspace { json: "x".into() }.encode();
        *invalid.last_mut().unwrap() = 255;
        assert!(decode_packet(&invalid).is_err());
    }
    #[test]
    fn client_hello_roundtrip_and_magic() {
        let packet = ControlPacket::ClientHello {
            name: "xr".into(),
            video_port: 48000,
            audio_port: Some(48010),
        };
        let bytes = packet.encode();
        assert_eq!(&bytes[0..4], b"FDC1");
        assert_eq!(bytes[4], VERSION);
        assert_eq!(bytes[5], KIND_CLIENT_HELLO);
        assert!(bytes.len() <= MAX_DATAGRAM);
        assert_eq!(decode_packet(&bytes).unwrap(), packet);
    }

    #[test]
    fn host_hello_and_keyframe_roundtrip() {
        let packet = ControlPacket::HostHello {
            session_id: 0x1122_3344_5566_7788,
            monitors: vec![MonitorHello {
                index: 0,
                width: 1920,
                height: 1080,
                port: 48000,
                ssrc: 0xA1B2_C3D4,
                name: "Floatdesk-1".into(),
            }],
        };
        assert_eq!(decode_packet(&packet.encode()).unwrap(), packet);
        let key = ControlPacket::KeyframeRequest {
            monitor_index: 0xff,
        };
        assert_eq!(decode_packet(&key.encode()).unwrap(), key);
        assert_eq!(
            decode_packet(&ControlPacket::Goodbye.encode()).unwrap(),
            ControlPacket::Goodbye
        );
        let beacon = ControlPacket::Beacon {
            listen_port: 47000,
            name: "desk".into(),
        };
        assert_eq!(decode_packet(&beacon.encode()).unwrap(), beacon);
    }

    #[test]
    fn cursor_fragments_reassemble() {
        let pixels: Vec<u8> = (0..30 * 28 * 4).map(|i| i as u8).collect();
        let state = CursorState {
            monitor_index: 1,
            visible: true,
            hotspot_x: 3,
            hotspot_y: 4,
            norm_x: 0.25,
            norm_y: 0.5,
            shape_id: 99,
            timestamp_ns: 1234,
            bitmap_w: 30,
            bitmap_h: 28,
            frag_index: 0,
            frag_count: 0,
            pixels,
        };
        let packets = cursor_packets(&state).unwrap();
        assert!(packets.len() > 1);
        let mut asm = CursorAssembler::default();
        let mut full = None;
        for (i, packet) in packets.iter().enumerate() {
            let ControlPacket::Cursor(c) = packet else {
                panic!("cursor");
            };
            let got = asm.push(c.clone()).unwrap();
            if i + 1 == packets.len() {
                full = Some(got);
            } else {
                assert!(got.pixels.is_empty());
            }
        }
        let full = full.unwrap();
        assert_eq!(full.pixels, state.pixels);
        assert_eq!(full.norm_x, state.norm_x);
        assert!(full.visible);
    }

    #[test]
    fn rejects_bad_magic_and_length() {
        assert_eq!(
            decode_packet(b"nope").unwrap_err(),
            ProtocolError::Truncated
        );
        let mut bytes = ControlPacket::Goodbye.encode();
        bytes[0] = b'X';
        assert_eq!(decode_packet(&bytes).unwrap_err(), ProtocolError::Magic);
        bytes = ControlPacket::Goodbye.encode();
        bytes.push(0);
        assert_eq!(decode_packet(&bytes).unwrap_err(), ProtocolError::Length);
    }
}

mod pointer {
    use crate::control::*;
    #[test]
    fn pointer_move_roundtrip_and_validation() {
        let packet = ControlPacket::PointerMove {
            monitor_index: 2,
            norm_x: 0.25,
            norm_y: 1.0,
            sequence: u32::MAX,
            left_down: false,
        };
        let bytes = packet.encode();
        assert_eq!(bytes.len(), HEADER_LEN + 14);
        assert_eq!(bytes[5], KIND_POINTER_MOVE);
        assert_eq!(
            &bytes[HEADER_LEN..],
            &[2, 0, 0, 128, 62, 0, 0, 128, 63, 255, 255, 255, 255, 0]
        );
        assert_eq!(decode_packet(&bytes), Ok(packet));
        for x in [f32::NAN, f32::INFINITY, -0.01, 1.01] {
            let invalid = ControlPacket::PointerMove {
                monitor_index: 0,
                norm_x: x,
                norm_y: 0.0,
                sequence: 0,
                left_down: false,
            }
            .encode();
            assert_eq!(
                decode_packet(&invalid),
                Err(ProtocolError::Payload(KIND_POINTER_MOVE))
            );
        }
    }
    #[test]
    fn touchpad_wire_validation() {
        for fingers in [0, 2] {
            let packet = ControlPacket::TouchpadState {
                fingers,
                x: 0.25,
                y: 1.0,
                sequence: u32::MAX,
            };
            let bytes = packet.encode();
            assert_eq!(bytes.len(), HEADER_LEN + 13);
            assert_eq!(bytes[5], KIND_TOUCHPAD_STATE);
            assert_eq!(decode_packet(&bytes), Ok(packet));
        }
        for (fingers, x, y) in [
            (1, 0.5, 0.5),
            (5, 0.5, 0.5),
            (2, f32::NAN, 0.5),
            (3, 0.5, f32::INFINITY),
            (4, -0.01, 0.5),
            (2, 0.5, 1.01),
        ] {
            let packet = ControlPacket::TouchpadState {
                fingers,
                x,
                y,
                sequence: 0,
            };
            assert_eq!(
                decode_packet(&packet.encode()),
                Err(ProtocolError::Payload(KIND_TOUCHPAD_STATE))
            );
        }
    }
    #[test]
    fn repair_and_reload_roundtrip() {
        for packet in [
            ControlPacket::VideoNack {
                monitor_index: 0,
                ssrc: u32::MAX,
                sequence: u16::MAX,
            },
            ControlPacket::StreamState { reloading: true },
            ControlPacket::StreamState { reloading: false },
        ] {
            assert_eq!(decode_packet(&packet.encode()), Ok(packet));
        }
        assert!(decode_packet(
            &ControlPacket::VideoNack {
                monitor_index: 6,
                ssrc: 1,
                sequence: 0
            }
            .encode()
        )
        .is_err());
    }
    #[test]
    fn monitor_management_roundtrip_and_validation() {
        for action in 0..=3 {
            let packet = ControlPacket::MonitorCommand {
                request_id: u32::MAX,
                action,
                index: 1,
                width: 1920,
                height: 1080,
            };
            assert_eq!(decode_packet(&packet.encode()), Ok(packet));
        }
        for (action, index, width, height) in [
            (5, 0, 1920, 1080),
            (3, 6, 1920, 1080),
            (1, 0, 319, 1080),
            (3, 0, 1921, 1080),
            (1, 0, 1920, 2162),
        ] {
            let p = ControlPacket::MonitorCommand {
                request_id: 1,
                action,
                index,
                width,
                height,
            };
            assert!(decode_packet(&p.encode()).is_err());
        }
        let packet = ControlPacket::MonitorStatus {
            request_id: 7,
            ok: false,
            available: 4,
            owned: 6,
            screens: vec![(1920, 1080), (2560, 1600)],
            positions: vec![(0, 0), (1920, 0)],
            names: vec!["eDP-1".into(), "Virtual-1-1".into()],
            roles: vec![3, 1],
            primary: 2,
            message: "Mode unavailable".into(),
        };
        assert_eq!(decode_packet(&packet.encode()), Ok(packet));
    }
    #[test]
    fn click_and_drag_wire_validation() {
        for button in [1, 2, 3] {
            let packet = ControlPacket::PointerClick {
                monitor_index: 0,
                norm_x: 0.5,
                norm_y: 0.25,
                button,
                sequence: 7,
            };
            assert_eq!(decode_packet(&packet.encode()), Ok(packet));
        }
        let bad = ControlPacket::PointerClick {
            monitor_index: 0,
            norm_x: 0.5,
            norm_y: 0.5,
            button: 8,
            sequence: 1,
        };
        assert!(decode_packet(&bad.encode()).is_err());
        let packet = ControlPacket::PointerMove {
            monitor_index: 0,
            norm_x: 0.5,
            norm_y: 0.5,
            sequence: 9,
            left_down: true,
        };
        let mut bytes = packet.encode();
        assert_eq!(decode_packet(&bytes), Ok(packet));
        bytes[HEADER_LEN + 13] = 2;
        assert!(decode_packet(&bytes).is_err());
    }
}

mod compatibility {
    use crate::control::*;

    fn with_tail(packet: &ControlPacket, tail: &[u8]) -> Vec<u8> {
        let mut bytes = packet.encode();
        bytes.extend_from_slice(tail);
        let len = (bytes.len() - HEADER_LEN) as u32;
        bytes[8..12].copy_from_slice(&len.to_le_bytes());
        bytes
    }

    fn raw(kind: u8, payload: &[u8]) -> Vec<u8> {
        let mut bytes = MAGIC.to_vec();
        bytes.extend_from_slice(&[VERSION, kind, 0, 0]);
        bytes.extend_from_slice(&(payload.len() as u32).to_le_bytes());
        bytes.extend_from_slice(&[0; 4]);
        bytes.extend_from_slice(payload);
        bytes
    }

    fn status(names: bool) -> ControlPacket {
        ControlPacket::MonitorStatus {
            request_id: 3,
            ok: true,
            available: 2,
            owned: 1,
            screens: vec![(1920, 1080), (1280, 800)],
            positions: vec![(0, 0), (1920, 0)],
            names: if names {
                vec!["eDP-1".into(), "Virtual-1-1".into()]
            } else {
                Vec::new()
            },
            roles: if names { vec![3, 1] } else { Vec::new() },
            primary: if names { 1 } else { 0 },
            message: "ok".into(),
        }
    }

    #[test]
    fn newer_peers_may_append_fields_to_every_fixed_packet() {
        let tail = [0xEE, 0x01, 0x02, 0x03];
        for packet in [
            ControlPacket::ClientHello {
                name: "xr".into(),
                video_port: 48000,
                audio_port: Some(48010),
            },
            ControlPacket::HostHello {
                session_id: 9,
                monitors: vec![MonitorHello {
                    index: 0,
                    width: 1920,
                    height: 1080,
                    port: 48000,
                    ssrc: 7,
                    name: "Floatdesk-1".into(),
                }],
            },
            ControlPacket::PointerMove {
                monitor_index: 0,
                norm_x: 0.5,
                norm_y: 0.5,
                sequence: 4,
                left_down: true,
            },
            ControlPacket::PointerClick {
                monitor_index: 0,
                norm_x: 0.5,
                norm_y: 0.25,
                button: 1,
                sequence: 5,
            },
            ControlPacket::TouchpadState {
                fingers: 2,
                x: 0.5,
                y: 0.5,
                sequence: 6,
            },
            ControlPacket::MonitorCommand {
                request_id: 1,
                action: 1,
                index: 0,
                width: 1920,
                height: 1080,
            },
            ControlPacket::VideoNack {
                monitor_index: 1,
                ssrc: 2,
                sequence: 3,
            },
            ControlPacket::StreamState { reloading: true },
            ControlPacket::KeyframeRequest { monitor_index: 0 },
            ControlPacket::Goodbye,
            ControlPacket::Beacon {
                listen_port: 47000,
                name: "desk".into(),
            },
            status(true),
        ] {
            assert_eq!(decode_packet(&with_tail(&packet, &tail)), Ok(packet));
        }
    }

    #[test]
    fn a_hello_without_an_audio_port_asks_for_no_sound() {
        let silent = ControlPacket::ClientHello {
            name: "xr".into(),
            video_port: 48000,
            audio_port: None,
        };
        // `checks/pointer_protocol.py` has the same bytes, with an audio port.
        let older = raw(KIND_CLIENT_HELLO, b"\x02xr\x80\xBB");
        assert_eq!(decode_packet(&older), Ok(silent.clone()));
        assert_eq!(decode_packet(&silent.encode()), Ok(silent));
    }

    #[test]
    fn monitor_status_skips_unknown_extensions_but_validates_known_ones() {
        assert_eq!(
            decode_packet(&with_tail(&status(false), &[2, 9, 9])),
            Ok(status(false))
        );
        let mut bad_primary = status(true).encode();
        let primary = bad_primary
            .windows(2)
            .rposition(|w| w == [1, 1])
            .expect("extension header")
            + 1;
        bad_primary[primary] = 0b100;
        assert!(decode_packet(&bad_primary).is_err());
        let mut truncated = status(true).encode();
        truncated.truncate(truncated.len() - 3);
        let len = (truncated.len() - HEADER_LEN) as u32;
        truncated[8..12].copy_from_slice(&len.to_le_bytes());
        assert!(decode_packet(&truncated).is_err());
    }

    #[test]
    fn known_fields_are_still_validated_when_a_tail_is_present() {
        let bad_button = with_tail(
            &ControlPacket::PointerClick {
                monitor_index: 0,
                norm_x: 0.5,
                norm_y: 0.5,
                button: 8,
                sequence: 1,
            },
            &[0],
        );
        assert!(decode_packet(&bad_button).is_err());
        let mut bad_drag = with_tail(
            &ControlPacket::PointerMove {
                monitor_index: 0,
                norm_x: 0.5,
                norm_y: 0.5,
                sequence: 1,
                left_down: false,
            },
            &[0],
        );
        bad_drag[HEADER_LEN + 13] = 2;
        assert!(decode_packet(&bad_drag).is_err());
        assert!(decode_packet(&raw(KIND_STREAM_STATE, &[2, 0])).is_err());
        assert!(decode_packet(&raw(KIND_STREAM_STATE, &[])).is_err());
    }

    #[test]
    fn short_layout_entries_are_rejected_without_panicking() {
        let mut entry = vec![1, 0];
        entry.extend_from_slice(&10i32.to_le_bytes());
        entry.extend_from_slice(&20i32.to_le_bytes());
        entry.extend_from_slice(&1920u16.to_le_bytes());
        entry.extend_from_slice(&1080u16.to_le_bytes());
        let expected = ControlPacket::Layout {
            monitors: vec![LayoutEntry {
                index: 0,
                x: 10,
                y: 20,
                width: 1920,
                height: 1080,
            }],
        };
        assert_eq!(
            decode_packet(&raw(KIND_LAYOUT, &entry)),
            Ok(expected.clone())
        );
        let mut extended = entry.clone();
        extended.push(0xEE);
        assert_eq!(decode_packet(&raw(KIND_LAYOUT, &extended)), Ok(expected));
        for cut in 1..=2 {
            assert_eq!(
                decode_packet(&raw(KIND_LAYOUT, &entry[..entry.len() - cut])),
                Err(ProtocolError::Payload(KIND_LAYOUT))
            );
        }
    }
}
