//! Desktop sound on the wire: one Opus packet of 20 ms in each RTP packet (RFC 7587).

use crate::rtp::RTP_HEADER;

/// Differs from the video's type, so that a packet at the wrong port is noticed.
pub const AUDIO_PAYLOAD_TYPE: u8 = 111;
/// Sound is always 48 kHz stereo. RTP timestamps count samples of one channel.
pub const AUDIO_RATE_HZ: u32 = 48_000;
pub const AUDIO_FRAME_SAMPLES: u32 = AUDIO_RATE_HZ / 50;

/// Numbers the packets of one capture. A new capture needs a new `ssrc`, from which the headset
/// knows that the numbers start again.
pub struct AudioPacketizer {
    ssrc: u32,
    sequence: u16,
    timestamp: u32,
}

impl AudioPacketizer {
    pub fn new(ssrc: u32) -> Self {
        Self {
            ssrc,
            sequence: 0,
            timestamp: 0,
        }
    }

    pub fn packetize(&mut self, opus: &[u8]) -> Vec<u8> {
        let mut packet = Vec::with_capacity(RTP_HEADER + opus.len());
        packet.push(0x80);
        packet.push(AUDIO_PAYLOAD_TYPE);
        packet.extend_from_slice(&self.sequence.to_be_bytes());
        packet.extend_from_slice(&self.timestamp.to_be_bytes());
        packet.extend_from_slice(&self.ssrc.to_be_bytes());
        packet.extend_from_slice(opus);
        self.sequence = self.sequence.wrapping_add(1);
        self.timestamp = self.timestamp.wrapping_add(AUDIO_FRAME_SAMPLES);
        packet
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn packets_have_the_layout_that_the_headset_reads() {
        // `checks/audio_stream.py` has the same bytes.
        let mut packets = AudioPacketizer::new(0xA0D1_0001);
        assert_eq!(
            packets.packetize(&[0xFC, 1])[..],
            [0x80, 111, 0, 0, 0, 0, 0, 0, 0xA0, 0xD1, 0, 1, 0xFC, 1]
        );
        assert_eq!(
            packets.packetize(&[0xFC, 2])[..],
            [0x80, 111, 0, 1, 0, 0, 3, 0xC0, 0xA0, 0xD1, 0, 1, 0xFC, 2]
        );
    }

    #[test]
    fn numbers_wrap_around() {
        let mut packets = AudioPacketizer::new(1);
        packets.sequence = u16::MAX;
        packets.timestamp = u32::MAX;
        packets.packetize(&[0]);
        assert_eq!(packets.packetize(&[0])[2..8], [0, 0, 0, 0, 3, 0xBF]);
    }
}
