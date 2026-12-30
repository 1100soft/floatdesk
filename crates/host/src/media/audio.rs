//! Captures what the desktop plays and encodes it with Opus.
use super::gst::Pipeline;
use crate::error::Result;

/// Records the monitor of the default output, also after another output becomes the default. The
/// capture buffer is kept short, and old sound is dropped rather than sent late.
const PIPELINE: &str = "pulsesrc name=src client-name=Floatdesk device=@DEFAULT_MONITOR@ \
     provide-clock=false buffer-time=80000 latency-time=10000 \
     ! audioconvert ! audioresample ! audio/x-raw,format=S16LE,rate=48000,channels=2 \
     ! opusenc name=enc bitrate=128000 frame-size=20 \
     ! appsink name=sink emit-signals=false sync=false max-buffers=5 drop=true";

/// A running capture. The desktop keeps playing to its own output.
pub struct DesktopAudio {
    pipeline: Pipeline,
}

impl DesktopAudio {
    /// Fails without a PulseAudio server, which PipeWire also provides, or without the plugins.
    pub fn open() -> Result<Self> {
        let pipeline = Pipeline::launch(PIPELINE)?;
        pipeline.play()?;
        Ok(Self { pipeline })
    }

    /// Wait up to `timeout_ns` for the next Opus packet of 20 ms. Silence is encoded too.
    pub fn pull(&self, timeout_ns: u64) -> Result<Option<Vec<u8>>> {
        self.pipeline.pull(timeout_ns)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The pipeline with a test tone in place of the desktop's sound, which a test must not record.
    #[test]
    fn a_tone_becomes_stereo_opus_packets_of_twenty_milliseconds() {
        let (_, rest) = PIPELINE.split_once(" ! audioconvert").unwrap();
        let tone = format!("audiotestsrc name=src num-buffers=20 ! audioconvert{rest}");
        let tone = tone.replace("max-buffers=5 drop=true", "max-buffers=100");
        let audio = DesktopAudio {
            pipeline: Pipeline::launch(&tone).expect("Opus pipeline"),
        };
        audio.pipeline.play().unwrap();
        let mut packets = 0;
        while let Some(packet) = audio.pull(500_000_000).unwrap() {
            // The first byte names the frame size (20 ms), stereo and one frame per packet.
            assert_eq!(packet[0], 0xFC);
            assert!(packet.len() < 1200, "does not fit into one datagram");
            packets += 1;
        }
        assert!(packets >= 15, "{packets}");
    }
}
