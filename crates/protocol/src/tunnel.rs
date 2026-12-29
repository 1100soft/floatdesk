//! The headset's fixed ports, and how datagrams for them travel over a USB cable.
//!
//! `adb` carries only TCP. A relay on each side therefore puts the same datagrams that the local
//! network would carry into one connection, each as a frame:
//!
//! ```text
//! 0  length u16 of the datagram
//! 2  port u16 on the headset, or 0 for its control socket
//! 4  datagram
//! ```
//!
//! Numbers are little-endian. Every frame of the headset is a control packet and has port 0.
//! `net/UsbRelay.kt` implements the same frames.

use std::io::{self, Read};

/// Where the headset looks for the relay, and the port of the relay's address there. It does not
/// depend on the port that the host listens on.
pub const HEADSET_RELAY_PORT: u16 = 47000;
/// First of the headset's video ports, one per stream.
pub const HEADSET_VIDEO_PORT: u16 = 48000;
/// Where the headset receives desktop audio.
pub const HEADSET_AUDIO_PORT: u16 = 48010;
/// Stands for the headset's control socket, whose own port changes.
pub const CONTROL_FRAME: u16 = 0;

/// Append one frame to `out`. A datagram that is empty or cannot have come over UDP is skipped.
pub fn push_frame(out: &mut Vec<u8>, port: u16, datagram: &[u8]) {
    let Ok(length @ 1..) = u16::try_from(datagram.len()) else {
        return;
    };
    out.extend_from_slice(&length.to_le_bytes());
    out.extend_from_slice(&port.to_le_bytes());
    out.extend_from_slice(datagram);
}

/// Read one frame into `datagram` and return its port. The end of the stream is an error.
pub fn read_frame(input: &mut impl Read, datagram: &mut Vec<u8>) -> io::Result<u16> {
    let mut header = [0u8; 4];
    input.read_exact(&mut header)?;
    datagram.resize(usize::from(u16::from_le_bytes([header[0], header[1]])), 0);
    input.read_exact(datagram)?;
    Ok(u16::from_le_bytes([header[2], header[3]]))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn frames_have_the_layout_that_the_headset_reads() {
        // `checks/usb_relay.py` has the same bytes.
        let mut stream = Vec::new();
        push_frame(&mut stream, HEADSET_VIDEO_PORT, &[1, 2, 3]);
        push_frame(&mut stream, CONTROL_FRAME, &[]);
        push_frame(&mut stream, CONTROL_FRAME, &[9]);
        assert_eq!(stream, [3, 0, 0x80, 0xBB, 1, 2, 3, 1, 0, 0, 0, 9]);
        let mut input = &stream[..];
        let mut datagram = Vec::new();
        assert_eq!(read_frame(&mut input, &mut datagram).unwrap(), 48000);
        assert_eq!(datagram, [1, 2, 3]);
        assert_eq!(read_frame(&mut input, &mut datagram).unwrap(), 0);
        assert_eq!(datagram, [9]);
        assert!(read_frame(&mut input, &mut datagram).is_err());
    }

    #[test]
    fn a_stream_that_ends_inside_a_frame_is_an_error() {
        let mut stream = Vec::new();
        push_frame(&mut stream, 1, &[1, 2, 3]);
        for end in 1..stream.len() {
            assert!(read_frame(&mut &stream[..end], &mut Vec::new()).is_err());
        }
        push_frame(&mut stream, 1, &vec![0; 70_000]);
        assert_eq!(stream.len(), 7, "a frame cannot describe this length");
    }
}
