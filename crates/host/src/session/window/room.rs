//! How large the frame of a window stream is while its menus come and go.
//!
//! Menus lie in the frame of the window or menu that they belong to, and can reach far beyond it.
//! A frame that is too small squeezes all of them until they cannot be read, so it has to grow. A
//! new size costs a new encoder here and a new decoder and compositor in the client, which shows
//! the last picture meanwhile. So a frame grows rarely: after a moment, and with room to spare.
use super::atlas::coded_size;
use serde_json::Value;
use std::time::{Duration, Instant};

/// How long the source must be too large before the frame grows. Until then it is shown scaled, so
/// that a menu appears at once and a short tooltip costs nothing.
const GROW_AFTER: Duration = Duration::from_millis(250);

/// Width and height in pixels.
type Size = (u32, u32);

/// The frame size that the client has prepared, if it says so. Such a client also follows a frame
/// that grows.
fn prepared(request: &Value) -> Option<(u16, u16)> {
    let side = |name: &str| {
        request[name]
            .as_u64()
            .and_then(|side| u16::try_from(side).ok())
    };
    let size = (side("frameWidth")?, side("frameHeight")?);
    // Only a size that the rules allow comes back unchanged.
    (coded_size(request, (size.0.into(), size.1.into())) == size).then_some(size)
}

fn fits(source: Size, coded: (u16, u16)) -> bool {
    source.0 <= u32::from(coded.0) && source.1 <= u32::from(coded.1)
}

/// A frame that shows `source` better than one of `coded` pixels does, or None if there is none
/// that is worth the restart.
fn grown(request: &Value, source: Size, coded: (u16, u16)) -> Option<(u16, u16)> {
    if fits(source, coded) {
        return None;
    }
    let spare = |side: u32, has: u16| {
        let has = u32::from(has);
        if side > has {
            side + side / 4
        } else {
            has
        }
    };
    let spacious = (spare(source.0, coded.0), spare(source.1, coded.1));
    let whole = [spacious, source]
        .into_iter()
        .map(|wanted| (wanted, coded_size(request, wanted)))
        .find(|(wanted, size)| fits(*wanted, *size));
    if let Some((_, size)) = whole {
        return Some(size);
    }
    // Beyond the limits every frame is scaled. Menus change the source often, so the gain counts.
    let scaled = coded_size(request, source);
    let scale = |(w, h): (u16, u16)| {
        (f64::from(w) / f64::from(source.0)).min(f64::from(h) / f64::from(source.1))
    };
    (scale(scaled) > scale(coded) * 1.1).then_some(scaled)
}

/// The frame size of a new encoder. `first` is set until the connection has delivered a frame: then
/// the size that the client has prepared is used, because any other one makes it start again.
pub(super) fn opening_size(request: &Value, source: Size, first: bool) -> (u16, u16) {
    match prepared(request).filter(|_| first) {
        Some(size) => grown(request, source, size).unwrap_or(size),
        None => coded_size(request, source),
    }
}

/// Decides when the frame of a running encoder grows. It never shrinks while the encoder runs.
#[derive(Default)]
pub(super) struct FrameRoom {
    /// Since when the source has been too large for the frame.
    crowded_since: Option<Instant>,
}
impl FrameRoom {
    /// The size that the encoder with frames of `coded` pixels should have now.
    pub fn running_size(
        &mut self,
        request: &Value,
        source: Size,
        coded: (u16, u16),
        now: Instant,
    ) -> (u16, u16) {
        let larger = prepared(request).and_then(|_| grown(request, source, coded));
        let Some(larger) = larger else {
            self.crowded_since = None;
            return coded;
        };
        if now - *self.crowded_since.get_or_insert(now) < GROW_AFTER {
            return coded;
        }
        self.crowded_since = None;
        larger
    }
}

#[cfg(test)]
mod tests {
    use super::super::atlas::content_size;
    use super::*;
    use serde_json::json;

    fn request(width: u16, height: u16) -> Value {
        json!({"padded": true, "maxDimension": 4096, "maxPixels": 4_194_304,
            "frameWidth": width, "frameHeight": height})
    }

    /// The size after the source has been `source` for long enough.
    fn settled(request: &Value, source: Size, coded: (u16, u16)) -> (u16, u16) {
        let mut room = FrameRoom::default();
        let start = Instant::now();
        assert_eq!(room.running_size(request, source, coded, start), coded);
        room.running_size(request, source, coded, start + GROW_AFTER)
    }

    #[test]
    fn a_chain_of_menus_is_shown_pixel_for_pixel() {
        // The Mountlet menu of 1 January: 131 by 100, and with its submenus 1320 by 308.
        let (small, chain) = ((144, 128), (1320, 308));
        let request = request(small.0, small.1);
        let size = settled(&request, chain, small);
        assert_eq!(content_size(&request, chain, size), (1320, 308));
        // There is room for the next menu, and closing menus changes nothing.
        assert_eq!(settled(&request, (1500, 380), size), size);
        assert_eq!(settled(&request, (131, 100), size), size);
    }

    #[test]
    fn a_short_overflow_changes_nothing() {
        let request = request(848, 528);
        let (window, menu, coded) = ((838, 521), (1000, 700), (848, 528));
        let mut room = FrameRoom::default();
        let start = Instant::now();
        let at = |ms| start + Duration::from_millis(ms);
        assert_eq!(room.running_size(&request, menu, coded, at(0)), coded);
        assert_eq!(room.running_size(&request, menu, coded, at(200)), coded);
        assert_eq!(room.running_size(&request, window, coded, at(220)), coded);
        // The time starts again with the next menu.
        assert_eq!(room.running_size(&request, menu, coded, at(300)), coded);
        assert_eq!(room.running_size(&request, menu, coded, at(500)), coded);
        assert_ne!(room.running_size(&request, menu, coded, at(550)), coded);
    }

    #[test]
    fn a_new_connection_keeps_the_size_that_the_client_has_prepared() {
        let roomy = request(1600, 1200);
        assert_eq!(opening_size(&roomy, (131, 100), true), (1600, 1200));
        // After a growth the client connects again. The menu may be gone by then.
        let size = settled(&request(848, 528), (1100, 700), (848, 528));
        let again = request(size.0, size.1);
        assert_eq!(opening_size(&again, (1100, 700), true), size);
        assert_eq!(opening_size(&again, (838, 521), true), size);
        // A resized window gets a frame of its own size.
        assert_eq!(opening_size(&again, (838, 521), false), (848, 528));
    }

    #[test]
    fn frames_at_the_limit_restart_only_for_a_visible_gain() {
        let request = request(2560, 1600);
        // A menu beside a window that fills the screen.
        assert_eq!(settled(&request, (2700, 1700), (2560, 1600)), (2560, 1600));
        let size = settled(&request, (3600, 600), (848, 528));
        assert!(size.0 >= 3600 && size.1 >= 600, "{size:?}");
    }

    #[test]
    fn clients_that_name_no_size_keep_the_old_rules() {
        let old = json!({"padded": true, "maxDimension": 4096, "maxPixels": 4_194_304});
        assert_eq!(opening_size(&old, (838, 521), true), (848, 528));
        assert_eq!(settled(&old, (1320, 308), (144, 128)), (144, 128));
        // Neither does one that names a size outside the rules.
        for (width, height) in [(850, 530), (64, 64), (4096, 4096)] {
            let odd = request(width, height);
            assert_eq!(opening_size(&odd, (838, 521), true), (848, 528));
        }
    }
}
