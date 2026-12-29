//! Decoding. Every field is checked here, so the host can trust the values of a decoded packet.
use super::*;

/// Largest JSON message. Larger UDP datagrams could not be sent.
const MAX_JSON: usize = 60_000;

/// Decode one datagram. The whole datagram must be one packet of [`VERSION`].
pub fn decode_packet(bytes: &[u8]) -> Result<ControlPacket, ProtocolError> {
    if bytes.len() < HEADER_LEN {
        return Err(ProtocolError::Truncated);
    }
    if &bytes[0..4] != MAGIC {
        return Err(ProtocolError::Magic);
    }
    if bytes[4] != VERSION {
        return Err(ProtocolError::Version(bytes[4]));
    }
    let kind = bytes[5];
    let payload_len = u32::from_le_bytes(bytes[8..12].try_into().unwrap()) as usize;
    if bytes.len() != HEADER_LEN + payload_len {
        return Err(ProtocolError::Length);
    }
    if !(KIND_CLIENT_HELLO..=KIND_WORKSPACE).contains(&kind) {
        return Err(ProtocolError::Kind(kind));
    }
    decode_payload(kind, &bytes[HEADER_LEN..]).ok_or(ProtocolError::Payload(kind))
}

/// Validate the fields this build knows and ignore any bytes after them, so a newer
/// peer can append fields. `Cursor` has no such tail because its pixels run to the end.
fn decode_payload(kind: u8, p: &[u8]) -> Option<ControlPacket> {
    match kind {
        KIND_CLIENT_HELLO => {
            let (name, rest) = read_name(p)?;
            Some(ControlPacket::ClientHello {
                name,
                video_port: read_u16(rest, 0)?,
                audio_port: read_u16(rest, 2).filter(|port| *port != 0),
            })
        }
        KIND_HOST_HELLO => decode_host_hello(p),
        KIND_CURSOR => decode_cursor(p),
        KIND_KEYFRAME_REQUEST => Some(ControlPacket::KeyframeRequest {
            monitor_index: *p.first()?,
        }),
        KIND_LAYOUT => decode_layout(p),
        KIND_GOODBYE => Some(ControlPacket::Goodbye),
        KIND_BEACON => Some(ControlPacket::Beacon {
            listen_port: read_u16(p, 0)?,
            name: read_name(&p[2..])?.0,
        }),
        KIND_POINTER_MOVE => decode_pointer_move(p),
        KIND_POINTER_CLICK => decode_pointer_click(p),
        KIND_TOUCHPAD_STATE => decode_touchpad(p),
        KIND_MONITOR_COMMAND => decode_monitor_command(p),
        KIND_MONITOR_STATUS => decode_monitor_status(p),
        KIND_STREAM_STATE => Some(ControlPacket::StreamState {
            reloading: read_flag(p, 0)?,
        }),
        KIND_VIDEO_NACK => Some(ControlPacket::VideoNack {
            monitor_index: p
                .first()
                .copied()
                .filter(|index| usize::from(*index) < MAX_MONITORS)?,
            ssrc: read_u32(p, 1)?,
            sequence: read_u16(p, 5)?,
        }),
        KIND_WORKSPACE if p.len() <= MAX_JSON => Some(ControlPacket::Workspace {
            json: std::str::from_utf8(p).ok()?.into(),
        }),
        _ => None,
    }
}

fn read_array<const N: usize>(p: &[u8], at: usize) -> Option<[u8; N]> {
    p.get(at..at + N)?.try_into().ok()
}
fn read_u16(p: &[u8], at: usize) -> Option<u16> {
    read_array(p, at).map(u16::from_le_bytes)
}
fn read_i16(p: &[u8], at: usize) -> Option<i16> {
    read_array(p, at).map(i16::from_le_bytes)
}
fn read_u32(p: &[u8], at: usize) -> Option<u32> {
    read_array(p, at).map(u32::from_le_bytes)
}
fn read_i32(p: &[u8], at: usize) -> Option<i32> {
    read_array(p, at).map(i32::from_le_bytes)
}
fn read_u64(p: &[u8], at: usize) -> Option<u64> {
    read_array(p, at).map(u64::from_le_bytes)
}
fn read_f32(p: &[u8], at: usize) -> Option<f32> {
    read_array(p, at).map(f32::from_le_bytes)
}
/// A coordinate normalized to 0..=1. NaN is outside the range.
fn read_unit(p: &[u8], at: usize) -> Option<f32> {
    read_f32(p, at).filter(|v| (0.0..=1.0).contains(v))
}
/// A boolean byte. Values other than 0 and 1 are invalid.
fn read_flag(p: &[u8], at: usize) -> Option<bool> {
    match p.get(at)? {
        0 => Some(false),
        1 => Some(true),
        _ => None,
    }
}

fn decode_pointer_move(p: &[u8]) -> Option<ControlPacket> {
    Some(ControlPacket::PointerMove {
        monitor_index: *p.first()?,
        norm_x: read_unit(p, 1)?,
        norm_y: read_unit(p, 5)?,
        sequence: read_u32(p, 9)?,
        // The first protocol revision had no drag flag.
        left_down: if p.len() > 13 {
            read_flag(p, 13)?
        } else {
            false
        },
    })
}

fn decode_pointer_click(p: &[u8]) -> Option<ControlPacket> {
    Some(ControlPacket::PointerClick {
        monitor_index: *p.first()?,
        norm_x: read_unit(p, 1)?,
        norm_y: read_unit(p, 5)?,
        button: p.get(9).copied().filter(|b| matches!(b, 1..=3))?,
        sequence: read_u32(p, 10)?,
    })
}

fn decode_touchpad(p: &[u8]) -> Option<ControlPacket> {
    Some(ControlPacket::TouchpadState {
        fingers: p.first().copied().filter(|n| matches!(n, 0 | 2))?,
        x: read_unit(p, 1)?,
        y: read_unit(p, 5)?,
        sequence: read_u32(p, 9)?,
    })
}

/// Sizes are checked for the actions that set a resolution.
fn decode_monitor_command(p: &[u8]) -> Option<ControlPacket> {
    let request_id = read_u32(p, 0)?;
    let [action, index] = read_array(p, 4)?;
    let width = read_u16(p, 6)?;
    let height = read_u16(p, 8)?;
    if action > 4 || (action != 1 && usize::from(index) >= MAX_MONITORS) {
        return None;
    }
    let size_valid = (320..=3840).contains(&width)
        && (200..=2160).contains(&height)
        && width % 2 == 0
        && height % 2 == 0;
    if matches!(action, 1 | 3) && !size_valid {
        return None;
    }
    Some(ControlPacket::MonitorCommand {
        request_id,
        action,
        index,
        width,
        height,
    })
}

/// Screens, positions and names were added one after the other. What an older host leaves out stays
/// empty.
fn decode_monitor_status(p: &[u8]) -> Option<ControlPacket> {
    let request_id = read_u32(p, 0)?;
    let ok = read_flag(p, 4)?;
    let [available, owned, message_len] = read_array(p, 5)?;
    let end = 8 + usize::from(message_len);
    let message = String::from_utf8_lossy(p.get(8..end)?).into_owned();
    let mut screens = Vec::new();
    let mut positions = Vec::new();
    let mut names = Vec::new();
    let mut roles = Vec::new();
    let mut primary = 0;
    if let Some(&count) = p.get(end) {
        let count = usize::from(count);
        if count > MAX_MONITORS {
            return None;
        }
        let sizes_at = end + 1;
        let positions_at = sizes_at + count * 4;
        let extension = positions_at + count * 4;
        for i in 0..count {
            let width = read_u16(p, sizes_at + i * 4)?;
            let height = read_u16(p, sizes_at + i * 4 + 2)?;
            if width < 160 || height < 160 {
                return None;
            }
            screens.push((width, height));
        }
        if p.len() >= extension {
            for i in 0..count {
                let at = positions_at + i * 4;
                positions.push((read_i16(p, at)?, read_i16(p, at + 2)?));
            }
        }
        // Extension 1 carries the primary mask, roles and names. Any other tag is newer.
        if p.get(extension) == Some(&1) {
            primary = *p.get(extension + 1)?;
            if primary & !((1u16 << count) - 1) as u8 != 0 {
                return None;
            }
            let mut rest = &p[extension + 2..];
            for _ in 0..count {
                roles.push(rest.first().copied().filter(|role| *role <= 3)?);
                let (name, next) = read_name(&rest[1..])?;
                names.push(name);
                rest = next;
            }
        }
    }
    Some(ControlPacket::MonitorStatus {
        request_id,
        ok,
        available,
        owned,
        screens,
        positions,
        names,
        roles,
        primary,
        message,
    })
}

fn decode_host_hello(p: &[u8]) -> Option<ControlPacket> {
    let session_id = read_u64(p, 0)?;
    let count = usize::from(*p.get(8)?);
    let mut rest = &p[9..];
    let mut monitors = Vec::with_capacity(count);
    for _ in 0..count {
        let (name, next) = read_name(rest.get(11..)?)?;
        monitors.push(MonitorHello {
            index: rest[0],
            width: read_u16(rest, 1)?,
            height: read_u16(rest, 3)?,
            port: read_u16(rest, 5)?,
            ssrc: read_u32(rest, 7)?,
            name,
        });
        rest = next;
    }
    Some(ControlPacket::HostHello {
        session_id,
        monitors,
    })
}

fn decode_cursor(p: &[u8]) -> Option<ControlPacket> {
    Some(ControlPacket::Cursor(CursorState {
        monitor_index: *p.first()?,
        visible: *p.get(1)? != 0,
        hotspot_x: read_i16(p, 2)?,
        hotspot_y: read_i16(p, 4)?,
        norm_x: read_f32(p, 6)?,
        norm_y: read_f32(p, 10)?,
        shape_id: read_u64(p, 14)?,
        timestamp_ns: read_u64(p, 22)?,
        bitmap_w: read_u16(p, 30)?,
        bitmap_h: read_u16(p, 32)?,
        frag_index: read_u16(p, 34)?,
        frag_count: read_u16(p, 36)?,
        pixels: p.get(CURSOR_FIXED..)?.to_vec(),
    }))
}

fn decode_layout(p: &[u8]) -> Option<ControlPacket> {
    const ENTRY: usize = 13;
    let count = usize::from(*p.first()?);
    let monitors = (0..count)
        .map(|i| {
            let entry = p.get(1 + i * ENTRY..1 + (i + 1) * ENTRY)?;
            Some(LayoutEntry {
                index: entry[0],
                x: read_i32(entry, 1)?,
                y: read_i32(entry, 5)?,
                width: read_u16(entry, 9)?,
                height: read_u16(entry, 11)?,
            })
        })
        .collect::<Option<_>>()?;
    Some(ControlPacket::Layout { monitors })
}

fn read_name(p: &[u8]) -> Option<(String, &[u8])> {
    let end = 1 + usize::from(*p.first()?);
    let name = String::from_utf8_lossy(p.get(1..end)?).into_owned();
    Some((name, &p[end..]))
}
