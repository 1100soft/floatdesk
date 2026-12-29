//! Cursor images are larger than a datagram, so they travel in fragments.
use super::{ControlPacket, CursorState, ProtocolError};

/// Pixel bytes in one fragment.
const CURSOR_CHUNK: usize = 1024;

/// Split a cursor image into datagrams. Position-only when `pixels` is empty.
pub fn cursor_packets(state: &CursorState) -> Result<Vec<ControlPacket>, ProtocolError> {
    if state.pixels.is_empty() || state.bitmap_w == 0 || state.bitmap_h == 0 {
        let mut only = state.clone();
        only.pixels.clear();
        only.frag_index = 0;
        only.frag_count = 0;
        return Ok(vec![ControlPacket::Cursor(only)]);
    }
    let expected = state.bitmap_w as usize * state.bitmap_h as usize * 4;
    if state.pixels.len() != expected {
        return Err(ProtocolError::CursorFragment);
    }
    let chunks: Vec<_> = state.pixels.chunks(CURSOR_CHUNK).collect();
    let frag_count = u16::try_from(chunks.len()).map_err(|_| ProtocolError::CursorFragment)?;
    Ok(chunks
        .into_iter()
        .enumerate()
        .map(|(i, chunk)| {
            ControlPacket::Cursor(CursorState {
                frag_index: i as u16,
                frag_count,
                pixels: chunk.to_vec(),
                ..state.clone()
            })
        })
        .collect())
}

/// Reassemble cursor fragments. Returns `None` until every fragment of a shape has arrived.
#[derive(Debug, Default)]
pub struct CursorAssembler {
    shape_id: u64,
    frag_count: u16,
    parts: Vec<Option<Vec<u8>>>,
}

impl CursorAssembler {
    /// Apply one fragment. The returned state has the full bitmap when reassembly finishes,
    /// and an empty bitmap when the packet was position-only.
    pub fn push(&mut self, incoming: CursorState) -> Result<CursorState, ProtocolError> {
        if incoming.frag_count == 0 {
            return Ok(incoming);
        }
        if incoming.frag_index >= incoming.frag_count {
            return Err(ProtocolError::CursorFragment);
        }
        if self.shape_id != incoming.shape_id || self.frag_count != incoming.frag_count {
            self.shape_id = incoming.shape_id;
            self.frag_count = incoming.frag_count;
            self.parts = vec![None; incoming.frag_count as usize];
        }
        self.parts[incoming.frag_index as usize] = Some(incoming.pixels.clone());
        if self.parts.iter().any(Option::is_none) {
            let mut pending = incoming;
            pending.pixels.clear();
            return Ok(pending);
        }
        let mut pixels = Vec::new();
        for part in self.parts.iter().flatten() {
            pixels.extend_from_slice(part);
        }
        let expected = incoming.bitmap_w as usize * incoming.bitmap_h as usize * 4;
        if pixels.len() != expected {
            return Err(ProtocolError::CursorFragment);
        }
        Ok(CursorState {
            pixels,
            frag_index: 0,
            frag_count: 1,
            ..incoming
        })
    }
}
