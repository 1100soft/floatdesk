//! Control datagrams. One UDP message is one packet. Little-endian.
//!
//! ```text
//! offset  size  field
//! 0       4     magic "FDC1"
//! 4       1     version
//! 5       1     kind
//! 6       2     flags
//! 8       4     payload length
//! 12      4     reserved
//! 16      …     payload
//! ```
//!
//! The Android client implements the same packets in `net/Protocol.kt`. A newer peer may append
//! fields to a payload, and an older one leaves them out. Coordinates on a screen are normalized to
//! 0..=1 from its top left, and names are at most 64 bytes of UTF-8 after a length byte.

mod cursor;
mod decode;
#[cfg(test)]
mod tests;

pub use cursor::{cursor_packets, CursorAssembler};
pub use decode::decode_packet;

use thiserror::Error;

pub const MAGIC: &[u8; 4] = b"FDC1";
pub const VERSION: u8 = 1;
/// Size that fits one Ethernet frame. JSON messages may be larger.
pub const MAX_DATAGRAM: usize = 1400;
pub const HEADER_LEN: usize = 16;

pub const KIND_CLIENT_HELLO: u8 = 1;
pub const KIND_HOST_HELLO: u8 = 2;
pub const KIND_CURSOR: u8 = 3;
pub const KIND_KEYFRAME_REQUEST: u8 = 4;
pub const KIND_LAYOUT: u8 = 5;
pub const KIND_GOODBYE: u8 = 6;
pub const KIND_BEACON: u8 = 7;
pub const KIND_POINTER_MOVE: u8 = 8;
pub const KIND_POINTER_CLICK: u8 = 9;
pub const KIND_TOUCHPAD_STATE: u8 = 10;
pub const KIND_MONITOR_COMMAND: u8 = 11;
pub const KIND_MONITOR_STATUS: u8 = 12;
pub const KIND_STREAM_STATE: u8 = 13;
pub const KIND_VIDEO_NACK: u8 = 14;
pub const KIND_WORKSPACE: u8 = 15;
/// UDP port on which clients listen for [`ControlPacket::Beacon`].
pub const BEACON_PORT: u16 = 47001;

/// Bytes of a cursor payload before its pixels.
const CURSOR_FIXED: usize = 38;
/// Displays in one desktop.
const MAX_MONITORS: usize = 6;

#[derive(Debug, Error, PartialEq, Eq)]
pub enum ProtocolError {
    #[error("datagram is shorter than the control header")]
    Truncated,
    #[error("bad magic")]
    Magic,
    #[error("unsupported version {0}")]
    Version(u8),
    #[error("unknown kind {0}")]
    Kind(u8),
    #[error("payload length does not match the datagram")]
    Length,
    #[error("payload is incomplete for kind {0}")]
    Payload(u8),
    #[error("cursor fragment is inconsistent")]
    CursorFragment,
}

/// One video stream: its size in pixels, the destination port on the client and its RTP source.
#[derive(Debug, Clone, PartialEq)]
pub struct MonitorHello {
    pub index: u8,
    pub width: u16,
    pub height: u16,
    pub port: u16,
    pub ssrc: u32,
    pub name: String,
}

/// The host's pointer. The position belongs to its hotspot, which is given in bitmap pixels.
#[derive(Debug, Clone, PartialEq)]
pub struct CursorState {
    pub monitor_index: u8,
    pub visible: bool,
    pub hotspot_x: i16,
    pub hotspot_y: i16,
    pub norm_x: f32,
    pub norm_y: f32,
    /// Changes when the image does. Fragments of one image share it.
    pub shape_id: u64,
    pub timestamp_ns: u64,
    pub bitmap_w: u16,
    pub bitmap_h: u16,
    pub frag_index: u16,
    pub frag_count: u16,
    /// BGRA bytes for this fragment. Empty when `frag_count` is 0.
    pub pixels: Vec<u8>,
}

/// Where a stream lies on the desktop, in host pixels. The host has one stream and sends 0, 0.
#[derive(Debug, Clone, PartialEq)]
pub struct LayoutEntry {
    pub index: u8,
    pub x: i32,
    pub y: i32,
    pub width: u16,
    pub height: u16,
}

#[derive(Debug, Clone, PartialEq)]
pub enum ControlPacket {
    /// Starts or renews a session. Video goes to `video_port` plus the stream's index.
    ClientHello {
        name: String,
        video_port: u16,
        /// Where the client wants the desktop's sound. It can change from one hello to the next.
        /// Older clients do not send it.
        audio_port: Option<u16>,
    },
    /// Answers a hello and announces changed streams.
    HostHello {
        session_id: u64,
        monitors: Vec<MonitorHello>,
    },
    Cursor(CursorState),
    /// `sequence` lets the host drop late packets, here and below.
    PointerMove {
        monitor_index: u8,
        norm_x: f32,
        norm_y: f32,
        sequence: u32,
        left_down: bool,
    },
    /// `button` is the X11 number: 1 left, 2 middle, 3 right.
    PointerClick {
        monitor_index: u8,
        norm_x: f32,
        norm_y: f32,
        button: u8,
        sequence: u32,
    },
    /// `fingers` is 2 while the wearer scrolls and 0 at the end.
    TouchpadState {
        fingers: u8,
        x: f32,
        y: f32,
        sequence: u32,
    },
    /// Any newer request, reply or state as JSON, told apart by its `type`.
    Workspace {
        json: String,
    },
    /// A display request. `action`: 0 status, 1 add, 2 remove, 3 resize, 4 move, for which
    /// width and height hold the new x and y as i16. The JSON form `displayCommand` has more actions.
    MonitorCommand {
        request_id: u32,
        action: u8,
        index: u8,
        width: u16,
        height: u16,
    },
    /// Asks for one lost RTP packet again.
    VideoNack {
        monitor_index: u8,
        ssrc: u32,
        sequence: u16,
    },
    /// Whether the encoders are being restarted.
    StreamState {
        reloading: bool,
    },
    /// Answers the request with this ID, or with ID 0 reports a change. The lists have one entry per
    /// screen. `roles`: 0 unknown, 1 virtual, 2 physical, 3 built in. Bit n of `primary` is
    /// screen n.
    MonitorStatus {
        request_id: u32,
        ok: bool,
        available: u8,
        owned: u8,
        screens: Vec<(u16, u16)>,
        positions: Vec<(i16, i16)>,
        names: Vec<String>,
        roles: Vec<u8>,
        primary: u8,
        message: String,
    },
    /// Asks for a picture that decodes without earlier ones. Index 255 means every stream.
    KeyframeRequest {
        monitor_index: u8,
    },
    /// Where the streams lie on the desktop.
    Layout {
        monitors: Vec<LayoutEntry>,
    },
    /// Ends the session.
    Goodbye,
    /// Broadcast so a headset can learn the host address without typing it.
    Beacon {
        listen_port: u16,
        name: String,
    },
}

impl ControlPacket {
    /// The datagram for this packet. Values are not checked; the receiver does that.
    pub fn encode(&self) -> Vec<u8> {
        let payload = self.encode_payload();
        let mut out = Vec::with_capacity(HEADER_LEN + payload.len());
        out.extend_from_slice(MAGIC);
        out.push(VERSION);
        out.push(self.kind());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&(payload.len() as u32).to_le_bytes());
        out.extend_from_slice(&0u32.to_le_bytes());
        out.extend_from_slice(&payload);
        out
    }

    fn kind(&self) -> u8 {
        match self {
            Self::ClientHello { .. } => KIND_CLIENT_HELLO,
            Self::HostHello { .. } => KIND_HOST_HELLO,
            Self::Cursor(_) => KIND_CURSOR,
            Self::Workspace { .. } => KIND_WORKSPACE,
            Self::MonitorCommand { .. } => KIND_MONITOR_COMMAND,
            Self::MonitorStatus { .. } => KIND_MONITOR_STATUS,
            Self::StreamState { .. } => KIND_STREAM_STATE,
            Self::VideoNack { .. } => KIND_VIDEO_NACK,
            Self::PointerMove { .. } => KIND_POINTER_MOVE,
            Self::PointerClick { .. } => KIND_POINTER_CLICK,
            Self::TouchpadState { .. } => KIND_TOUCHPAD_STATE,
            Self::KeyframeRequest { .. } => KIND_KEYFRAME_REQUEST,
            Self::Layout { .. } => KIND_LAYOUT,
            Self::Goodbye => KIND_GOODBYE,
            Self::Beacon { .. } => KIND_BEACON,
        }
    }

    fn encode_payload(&self) -> Vec<u8> {
        let mut w = Vec::new();
        match self {
            Self::Workspace { json } => w.extend_from_slice(json.as_bytes()),
            Self::ClientHello {
                name,
                video_port,
                audio_port,
            } => {
                write_name(&mut w, name);
                w.extend_from_slice(&video_port.to_le_bytes());
                w.extend_from_slice(&audio_port.unwrap_or(0).to_le_bytes());
            }
            Self::HostHello {
                session_id,
                monitors,
            } => {
                w.extend_from_slice(&session_id.to_le_bytes());
                w.push(monitors.len() as u8);
                for m in monitors {
                    w.push(m.index);
                    w.extend_from_slice(&m.width.to_le_bytes());
                    w.extend_from_slice(&m.height.to_le_bytes());
                    w.extend_from_slice(&m.port.to_le_bytes());
                    w.extend_from_slice(&m.ssrc.to_le_bytes());
                    write_name(&mut w, &m.name);
                }
            }
            Self::Cursor(c) => {
                w.push(c.monitor_index);
                w.push(u8::from(c.visible));
                w.extend_from_slice(&c.hotspot_x.to_le_bytes());
                w.extend_from_slice(&c.hotspot_y.to_le_bytes());
                w.extend_from_slice(&c.norm_x.to_le_bytes());
                w.extend_from_slice(&c.norm_y.to_le_bytes());
                w.extend_from_slice(&c.shape_id.to_le_bytes());
                w.extend_from_slice(&c.timestamp_ns.to_le_bytes());
                w.extend_from_slice(&c.bitmap_w.to_le_bytes());
                w.extend_from_slice(&c.bitmap_h.to_le_bytes());
                w.extend_from_slice(&c.frag_index.to_le_bytes());
                w.extend_from_slice(&c.frag_count.to_le_bytes());
                w.extend_from_slice(&c.pixels);
            }
            Self::PointerMove {
                monitor_index,
                norm_x,
                norm_y,
                sequence,
                left_down,
            } => {
                w.push(*monitor_index);
                w.extend_from_slice(&norm_x.to_le_bytes());
                w.extend_from_slice(&norm_y.to_le_bytes());
                w.extend_from_slice(&sequence.to_le_bytes());
                w.push(u8::from(*left_down));
            }
            Self::PointerClick {
                monitor_index,
                norm_x,
                norm_y,
                button,
                sequence,
            } => {
                w.push(*monitor_index);
                w.extend_from_slice(&norm_x.to_le_bytes());
                w.extend_from_slice(&norm_y.to_le_bytes());
                w.push(*button);
                w.extend_from_slice(&sequence.to_le_bytes());
            }
            Self::TouchpadState {
                fingers,
                x,
                y,
                sequence,
            } => {
                w.push(*fingers);
                w.extend_from_slice(&x.to_le_bytes());
                w.extend_from_slice(&y.to_le_bytes());
                w.extend_from_slice(&sequence.to_le_bytes());
            }
            Self::MonitorCommand {
                request_id,
                action,
                index,
                width,
                height,
            } => {
                w.extend_from_slice(&request_id.to_le_bytes());
                w.extend_from_slice(&[*action, *index]);
                w.extend_from_slice(&width.to_le_bytes());
                w.extend_from_slice(&height.to_le_bytes());
            }
            Self::VideoNack {
                monitor_index,
                ssrc,
                sequence,
            } => {
                w.push(*monitor_index);
                w.extend_from_slice(&ssrc.to_le_bytes());
                w.extend_from_slice(&sequence.to_le_bytes());
            }
            Self::StreamState { reloading } => w.push(u8::from(*reloading)),
            Self::MonitorStatus {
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
            } => {
                let bytes = message.as_bytes();
                let count = bytes.len().min(240);
                w.extend_from_slice(&request_id.to_le_bytes());
                w.extend_from_slice(&[u8::from(*ok), *available, *owned, count as u8]);
                w.extend_from_slice(&bytes[..count]);
                w.push(screens.len().min(MAX_MONITORS) as u8);
                for (width, height) in screens.iter().take(MAX_MONITORS) {
                    w.extend_from_slice(&width.to_le_bytes());
                    w.extend_from_slice(&height.to_le_bytes());
                }
                for i in 0..screens.len().min(MAX_MONITORS) {
                    let (x, y) = positions.get(i).copied().unwrap_or((0, 0));
                    w.extend_from_slice(&x.to_le_bytes());
                    w.extend_from_slice(&y.to_le_bytes());
                }
                if names.len() == screens.len() && !names.is_empty() {
                    w.extend_from_slice(&[1, *primary]);
                    for (i, name) in names.iter().take(MAX_MONITORS).enumerate() {
                        w.push(*roles.get(i).unwrap_or(&0));
                        write_name(&mut w, name);
                    }
                }
            }
            Self::KeyframeRequest { monitor_index } => w.push(*monitor_index),
            Self::Layout { monitors } => {
                w.push(monitors.len() as u8);
                for m in monitors {
                    w.push(m.index);
                    w.extend_from_slice(&m.x.to_le_bytes());
                    w.extend_from_slice(&m.y.to_le_bytes());
                    w.extend_from_slice(&m.width.to_le_bytes());
                    w.extend_from_slice(&m.height.to_le_bytes());
                }
            }
            Self::Goodbye => {}
            Self::Beacon { listen_port, name } => {
                w.extend_from_slice(&listen_port.to_le_bytes());
                write_name(&mut w, name);
            }
        }
        w
    }
}

/// Write at most 64 bytes. A longer name may be cut within a character.
fn write_name(w: &mut Vec<u8>, name: &str) {
    let bytes = name.as_bytes();
    let len = bytes.len().min(64);
    w.push(len as u8);
    w.extend_from_slice(&bytes[..len]);
}
