//! Sizes of a window frame, and where root pixels lie in it.
//!
//! A frame shows its source pixel for pixel whenever it fits. The encoder needs whole blocks, so
//! the rest of the frame is padding, and the header tells the client how much of it is content.
//! Scaling the source to the coded size instead would blur the whole window to gain one row.
use crate::core::CapturedFrame;
use serde_json::Value;

/// X, y, width and height in root pixels.
pub(super) type Bounds = (i32, i32, u32, u32);

/// Side of an H.264 macroblock. A decoder crops frames of other sizes, and Android then leaves out
/// a pixel at each edge and stretches the rest, which blurs all of it.
const BLOCK: u32 = 16;
const MIN_SIDE: u32 = 128;
/// A client that does not know about padding asks for at most this.
const OLD_SIDE: u64 = 2048;
const OLD_PIXELS: u64 = 2_097_152;
/// Enough for a whole screen of 2560 by 1600.
const MAX_SIDE: u64 = 4096;
const MAX_PIXELS: u64 = 4_194_304;

/// Placement of root pixels in the coded atlas.
#[derive(Clone, Copy)]
pub(super) struct Atlas {
    pub source: Bounds,
    /// Size of the encoded frame.
    pub coded: (u16, u16),
    /// The part of the frame, from its top left corner, that shows the source.
    pub content: (u16, u16),
}
impl Atlas {
    /// Atlas pixels covered by a root rectangle. Never empty.
    pub fn place(&self, (x, y, width, height): Bounds) -> (u16, u16, u16, u16) {
        let (source_x, source_y, source_width, source_height) = self.source;
        let (w, h) = self.content;
        // Float to integer casts saturate, so a position left of the atlas becomes 0.
        let scale = |offset: f64, shown: u16, extent: u32| {
            (offset * f64::from(shown) / f64::from(extent)).round() as u16
        };
        let left = f64::from(x - source_x);
        let top = f64::from(y - source_y);
        let x0 = scale(left, w, source_width).min(w - 1);
        let y0 = scale(top, h, source_height).min(h - 1);
        let x1 = scale(left + f64::from(width), w, source_width).min(w);
        let y1 = scale(top + f64::from(height), h, source_height).min(h);
        (x0, y0, (x1 - x0).max(1), (y1 - y0).max(1))
    }
}

/// Whether the client understands frames with padding. Older ones stretch the whole frame.
fn padded(request: &Value) -> bool {
    request["padded"].as_bool() == Some(true)
}

/// Size of the encoded frame for a source: whole blocks around it, or the source scaled down into
/// the requested limits. The client expects the same result in `WindowCaptureFormat.size`.
pub(super) fn coded_size(request: &Value, (width, height): (u32, u32)) -> (u16, u16) {
    let limit = |name: &str, low: u64, old: u64, high: u64| {
        request[name].as_u64().unwrap_or(old).clamp(low, high)
    };
    let dimension = limit("maxDimension", u64::from(MIN_SIDE), OLD_SIDE, MAX_SIDE);
    let pixels = limit("maxPixels", 16_384, OLD_PIXELS, MAX_PIXELS);
    let padded = padded(request);
    if padded {
        let whole = |side: u32| u64::from(side.max(MIN_SIDE).next_multiple_of(BLOCK));
        let (w, h) = (whole(width), whole(height));
        if w <= dimension && h <= dimension && w * h <= pixels {
            return (w as u16, h as u16);
        }
    }
    let (width, height) = (f64::from(width), f64::from(height));
    let (dimension, pixels) = (dimension as f64, pixels as f64);
    let scale = 1f64
        .min(dimension / width)
        .min(dimension / height)
        .min((pixels / (width * height)).sqrt());
    // Without padding H.264 still needs even dimensions.
    let step = if padded { BLOCK } else { 2 };
    let fit = |extent: f64| ((extent * scale) as u32 / step * step).max(MIN_SIDE) as u16;
    (fit(width), fit(height))
}

/// The part of a frame of `coded` pixels that shows the source. A source larger than the frame is
/// scaled to fill it: beyond the limits, or until the frame has grown for a menu (`room.rs`).
pub(super) fn content_size(
    request: &Value,
    (width, height): (u32, u32),
    coded: (u16, u16),
) -> (u16, u16) {
    let fits = width <= u32::from(coded.0) && height <= u32::from(coded.1);
    if padded(request) && fits && width > 0 && height > 0 {
        (width as u16, height as u16)
    } else {
        coded
    }
}

/// Repeat the last column and row of the content in the padding. Color has half the resolution, so
/// a different color there would tint the edge of the window.
pub(super) fn extend_edges(image: &mut CapturedFrame, content: (u16, u16)) {
    let stride = image.stride as usize;
    let row = image.width as usize * 4;
    let (width, height) = (usize::from(content.0) * 4, usize::from(content.1));
    if width < row {
        for line in image.bgra.chunks_mut(stride).take(height) {
            let (shown, padding) = line[..row].split_at_mut(width);
            for pixel in padding.chunks_mut(4) {
                pixel.copy_from_slice(&shown[width - 4..]);
            }
        }
    }
    let last = (height - 1) * stride;
    for y in height..image.height as usize {
        image.bgra.copy_within(last..last + row, y * stride);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn new_client() -> Value {
        json!({"padded": true, "maxDimension": 4096, "maxPixels": 4_194_304})
    }

    #[test]
    fn windows_of_any_size_are_shown_pixel_for_pixel() {
        let request = new_client();
        for (source, coded) in [
            ((838, 521), (848, 528)),
            ((853, 533), (864, 544)),
            ((1280, 800), (1280, 800)),
            ((2560, 1600), (2560, 1600)),
            ((623, 36), (624, 128)),
        ] {
            assert_eq!(coded_size(&request, source), coded);
            let shown = (source.0 as u16, source.1 as u16);
            assert_eq!(content_size(&request, source, coded), shown);
        }
        // Beyond the limits the source is scaled, but still to whole blocks.
        let (w, h) = coded_size(&request, (5120, 3200));
        assert!(w % 16 == 0 && h % 16 == 0 && u64::from(w) * u64::from(h) <= MAX_PIXELS);
        assert_eq!(content_size(&request, (5120, 3200), (w, h)), (w, h));
        // A menu that needs more room than the running encoder has.
        assert_eq!(content_size(&request, (900, 521), (848, 528)), (848, 528));
    }

    #[test]
    fn older_clients_get_frames_without_padding() {
        assert_eq!(coded_size(&json!({}), (801, 601)), (800, 600));
        assert_eq!(coded_size(&json!({}), (4096, 1024)), (2048, 512));
        assert_eq!(
            coded_size(&json!({"maxPixels": 250_000}), (1000, 1000)),
            (500, 500)
        );
        assert_eq!(
            coded_size(&json!({"maxDimension": 1}), (900, 90)),
            (128, 128)
        );
        assert_eq!(content_size(&json!({}), (801, 601), (800, 600)), (800, 600));
    }

    #[test]
    fn atlas_places_companions_at_their_desktop_position() {
        let atlas = Atlas {
            source: (-100, 50, 800, 400),
            coded: (416, 208),
            content: (400, 200),
        };
        assert_eq!(atlas.place(atlas.source), (0, 0, 400, 200));
        assert_eq!(atlas.place((100, 150, 200, 100)), (100, 50, 100, 50));
        // Outside the atlas and smaller than a pixel both still cover one pixel.
        assert_eq!(atlas.place((-500, 50, 10, 10)), (0, 0, 1, 5));
        assert_eq!(atlas.place((5000, 5000, 1, 1)), (399, 199, 1, 1));
    }

    #[test]
    fn padding_repeats_the_edge_of_the_content() {
        let pixel = |x: u8, y: u8| [x, y, 7, 255];
        // Four by three pixels with an unused pixel at the end of each row; two by two are content.
        let mut image = CapturedFrame {
            width: 4,
            height: 3,
            stride: 20,
            bgra: (0..3)
                .flat_map(|y| (0..5).flat_map(move |x| pixel(x, y)))
                .collect(),
            monotonic_ns: 0,
            damage_generation: 0,
        };
        extend_edges(&mut image, (2, 2));
        let at = |x: usize, y: usize| image.bgra[y * 20 + x * 4..][..4].to_vec();
        for (x, y, from) in [
            (1, 1, (1, 1)),
            (3, 0, (1, 0)),
            (0, 2, (0, 1)),
            (3, 2, (1, 1)),
        ] {
            assert_eq!(at(x, y), pixel(from.0, from.1));
        }
        assert_eq!(at(4, 0), pixel(4, 0));
    }
}
