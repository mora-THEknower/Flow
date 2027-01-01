//! Zero-copy little-endian binary protocol and real-time frame-state math
//! over shared `java.nio.ByteBuffer` (DirectByteBuffer) memory.

use crate::lyrics_parser::{synthesize_line_words, BinaryLyrics};
use std::f32::consts::PI;

pub const LYRICS_MAGIC: u32 = 0x464C_4F57; // "FLOW"
pub const LYRICS_VERSION: u32 = 2;
#[cfg_attr(not(test), allow(dead_code))]
pub const LYRICS_HEADER_BYTES: usize = 16;
pub const FRAME_STATE_BYTES: usize = 64;

struct BinWriter<'out> {
    buf: &'out mut [u8],
    pos: usize,
    needed: usize,
    overflowed: bool,
}

impl<'out> BinWriter<'out> {
    fn new(buf: &'out mut [u8]) -> Self {
        Self {
            buf,
            pos: 0,
            needed: 0,
            overflowed: false,
        }
    }

    #[inline]
    fn write_bytes(&mut self, data: &[u8]) {
        self.needed = self.needed.saturating_add(data.len());
        if self.overflowed {
            return;
        }
        let end = match self.pos.checked_add(data.len()) {
            Some(v) if v <= self.buf.len() => v,
            _ => {
                self.overflowed = true;
                return;
            }
        };
        self.buf[self.pos..end].copy_from_slice(data);
        self.pos = end;
    }

    #[inline]
    fn write_u16(&mut self, v: u16) {
        self.write_bytes(&v.to_le_bytes());
    }

    #[inline]
    fn write_u32(&mut self, v: u32) {
        self.write_bytes(&v.to_le_bytes());
    }

    #[inline]
    fn write_i32(&mut self, v: i32) {
        self.write_bytes(&v.to_le_bytes());
    }

    #[inline]
    fn write_i64(&mut self, v: i64) {
        self.write_bytes(&v.to_le_bytes());
    }

    fn finish(self) -> Result<usize, usize> {
        if self.overflowed {
            Err(self.needed)
        } else {
            Ok(self.pos)
        }
    }
}

struct BinReader<'src> {
    buf: &'src [u8],
    pos: usize,
}

impl<'src> BinReader<'src> {
    fn new(buf: &'src [u8]) -> Self {
        Self { buf, pos: 0 }
    }

    #[inline]
    fn read_exact(&mut self, len: usize) -> Option<&'src [u8]> {
        let end = self.pos.checked_add(len)?;
        if end > self.buf.len() {
            return None;
        }
        let slice = &self.buf[self.pos..end];
        self.pos = end;
        Some(slice)
    }

    #[inline]
    fn read_u32(&mut self) -> Option<u32> {
        let b = self.read_exact(4)?;
        Some(u32::from_le_bytes([b[0], b[1], b[2], b[3]]))
    }

    #[inline]
    fn read_i32(&mut self) -> Option<i32> {
        let b = self.read_exact(4)?;
        Some(i32::from_le_bytes([b[0], b[1], b[2], b[3]]))
    }

    #[inline]
    fn read_i64(&mut self) -> Option<i64> {
        let b = self.read_exact(8)?;
        Some(i64::from_le_bytes([
            b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7],
        ]))
    }
}

/// Encodes parsed lyrics into a compact little-endian binary frame directly inside `out`.
/// Returns `Ok(bytes_written)` on success or `Err(bytes_needed)` if `out` must grow.
pub fn encode_lyrics_binary(payload: &BinaryLyrics, out: &mut [u8]) -> Result<usize, usize> {
    let mut w = BinWriter::new(out);
    w.write_u32(LYRICS_MAGIC);
    w.write_u32(LYRICS_VERSION);
    w.write_u32(if payload.synced { 1 } else { 0 });
    w.write_u32(payload.lines.len().min(u32::MAX as usize) as u32);

    for line in &payload.lines {
        let text_bytes = line.text.as_bytes();
        let tr_bytes = line.translation.as_deref().unwrap_or("").as_bytes();
        let agent_bytes = line.agent.as_deref().unwrap_or("").as_bytes();
        let agent_len = agent_bytes.len().min(u8::MAX as usize);
        let word_count = line.words.len().min(u16::MAX as usize);
        let line_flags = u8::from(line.is_bg);

        w.write_i64(line.time_ms.unwrap_or(-1));
        w.write_u32(text_bytes.len().min(u32::MAX as usize) as u32);
        w.write_u32(tr_bytes.len().min(u32::MAX as usize) as u32);
        w.write_u16(word_count as u16);
        w.write_bytes(&[agent_len as u8, line_flags]);
        w.write_bytes(text_bytes);
        if !tr_bytes.is_empty() {
            w.write_bytes(tr_bytes);
        }
        if agent_len > 0 {
            w.write_bytes(&agent_bytes[..agent_len]);
        }
        for word in line.words.iter().take(word_count) {
            let wb = word.t.as_bytes();
            w.write_i64(word.b);
            w.write_i64(word.e);
            w.write_u32(wb.len().min(u32::MAX as usize) as u32);
            w.write_bytes(wb);
        }
    }
    w.finish()
}

/// Decodes binary line-sync requests from `input`, synthesizes syllable-weighted word
/// timings, and writes binary output directly into `out`.
///
/// Input layout:
///   `count: u32`
///   repeated `count` times: `idx: i32, start_ms: i64, next_ms: i64 (-1=None), text_len: u32, utf8[text_len]`
///
/// Output layout:
///   `out_count: u32`
///   repeated `out_count` times: `idx: i32, word_count: u16, reserved: u16, word[word_count]`
///   where `word` = `start_ms: i64, end_ms: i64, word_len: u32, utf8[word_len]`
pub fn synthesize_words_binary(input: &[u8], out: &mut [u8]) -> Result<usize, usize> {
    let mut r = BinReader::new(input);
    let Some(count) = r.read_u32() else {
        return Ok(0);
    };
    let mut results = Vec::with_capacity(count.min(4096) as usize);
    for _ in 0..count {
        let Some(idx) = r.read_i32() else { break };
        let Some(start_ms) = r.read_i64() else { break };
        let Some(next_raw) = r.read_i64() else { break };
        let Some(text_len) = r.read_u32() else { break };
        let Some(text_bytes) = r.read_exact(text_len as usize) else {
            break;
        };
        let Ok(text) = std::str::from_utf8(text_bytes) else {
            continue;
        };
        let next_ms = if next_raw >= 0 { Some(next_raw) } else { None };
        let words = synthesize_line_words(text, start_ms, next_ms);
        if !words.is_empty() {
            results.push((idx, words));
        }
    }
    if results.is_empty() {
        return Ok(0);
    }

    let mut w = BinWriter::new(out);
    w.write_u32(results.len() as u32);
    for (idx, words) in &results {
        let wc = words.len().min(u16::MAX as usize);
        w.write_i32(*idx);
        w.write_u16(wc as u16);
        w.write_u16(0);
        for word in words.iter().take(wc) {
            let wb = word.t.as_bytes();
            w.write_i64(word.b);
            w.write_i64(word.e);
            w.write_u32(wb.len() as u32);
            w.write_bytes(wb);
        }
    }
    w.finish()
}

#[inline]
fn read_i64_le(buf: &[u8], off: usize) -> i64 {
    i64::from_le_bytes([
        buf[off],
        buf[off + 1],
        buf[off + 2],
        buf[off + 3],
        buf[off + 4],
        buf[off + 5],
        buf[off + 6],
        buf[off + 7],
    ])
}

#[inline]
fn read_u32_le(buf: &[u8], off: usize) -> u32 {
    u32::from_le_bytes([buf[off], buf[off + 1], buf[off + 2], buf[off + 3]])
}

#[inline]
fn write_i32_le(buf: &mut [u8], off: usize, v: i32) {
    buf[off..off + 4].copy_from_slice(&v.to_le_bytes());
}

#[inline]
fn write_u32_le(buf: &mut [u8], off: usize, v: u32) {
    buf[off..off + 4].copy_from_slice(&v.to_le_bytes());
}

#[inline]
fn write_f32_le(buf: &mut [u8], off: usize, v: f32) {
    buf[off..off + 4].copy_from_slice(&v.to_le_bytes());
}

/// Binary-searches the packed `[i64; line_count]` timeline buffer for the active lyric line
/// at `playhead_ms` and computes word progress + Spicy/Apple/Karaoke physics directly in
/// the shared 64-byte `state` buffer.
///
/// Layout of `state` (64 bytes, little-endian):
/// - `[0..8]`   IN  `playhead_ms: i64`
/// - `[8..16]`  IN  `word_start_ms: i64`
/// - `[16..24]` IN  `word_end_ms: i64`
/// - `[24..28]` IN  `mode: u32` (0 = Apple Music, 1 = Spicy, 2 = Karaoke)
/// - `[28..32]` OUT `active_line_idx: i32` (-1 if none)
/// - `[32..36]` OUT `word_progress: f32` (0.0..=1.0)
/// - `[36..40]` OUT `word_scale: f32`
/// - `[40..44]` OUT `word_alpha: f32`
/// - `[44..48]` OUT `word_offset_y: f32`
/// - `[48..52]` OUT `is_singing: u32` (0 or 1)
pub fn step_frame_state(state: &mut [u8], timeline_bytes: &[u8], line_count: usize) -> i32 {
    if state.len() < FRAME_STATE_BYTES {
        return -1;
    }
    let playhead_ms = read_i64_le(state, 0);
    let word_start_ms = read_i64_le(state, 8);
    let word_end_ms = read_i64_le(state, 16);
    let mode = read_u32_le(state, 24);

    let max_lines = timeline_bytes.len() / 8;
    let count = line_count.min(max_lines);
    let active_idx: i32 = if count == 0 {
        -1
    } else {
        // Upper-bound binary search: last index with timestamp <= playhead_ms.
        let mut lo = 0usize;
        let mut hi = count;
        while lo < hi {
            let mid = lo + (hi - lo) / 2;
            let ts = read_i64_le(timeline_bytes, mid * 8);
            if ts <= playhead_ms {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        if lo == 0 { -1 } else { (lo - 1) as i32 }
    };

    let span = (word_end_ms - word_start_ms).max(50) as f32;
    let raw_p = (playhead_ms - word_start_ms) as f32 / span;
    let progress = raw_p.clamp(0.0, 1.0);
    let is_singing = u32::from(playhead_ms >= word_start_ms && playhead_ms <= word_end_ms);

    let alpha = if progress >= 0.99 {
        1.0
    } else if progress <= 0.01 {
        0.36
    } else {
        0.36 + 0.64 * progress
    };

    let (scale, offset_y) = if mode == 1 && is_singing == 1 {
        let s = 1.0 + 0.045 * (progress * PI).sin();
        (s, -(s - 1.0) * 32.0)
    } else {
        (1.0, 0.0)
    };

    write_i32_le(state, 28, active_idx);
    write_f32_le(state, 32, progress);
    write_f32_le(state, 36, scale);
    write_f32_le(state, 40, alpha);
    write_f32_le(state, 44, offset_y);
    write_u32_le(state, 48, is_singing);
    active_idx
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::lyrics_parser::{parse_lrc_binary, parse_ttml_binary};

    #[test]
    fn encodes_lrc_binary_and_reports_resize() {
        let parsed = parse_lrc_binary("[00:01.00]Hello <00:01.50>world\n[00:03.00]Line two").unwrap();
        let mut tiny = [0u8; 8];
        let needed = encode_lyrics_binary(&parsed, &mut tiny).unwrap_err();
        assert!(needed > LYRICS_HEADER_BYTES);

        let mut buf = vec![0u8; needed];
        let written = encode_lyrics_binary(&parsed, &mut buf).unwrap();
        assert_eq!(written, needed);
        assert_eq!(u32::from_le_bytes([buf[0], buf[1], buf[2], buf[3]]), LYRICS_MAGIC);
        assert_eq!(u32::from_le_bytes([buf[4], buf[5], buf[6], buf[7]]), LYRICS_VERSION);
        assert_eq!(u32::from_le_bytes([buf[8], buf[9], buf[10], buf[11]]), 1); // synced
        assert_eq!(u32::from_le_bytes([buf[12], buf[13], buf[14], buf[15]]), 2); // 2 lines
    }

    #[test]
    fn encodes_ttml_binary_with_translation() {
        let raw = r#"<tt xml:lang="en"><head><translations><translation xml:lang="en-US"><text for="L1">Bonjour</text></translation></translations></head><body><div><p begin="00:01.000" end="00:02.500" itunes:key="L1"><span begin="00:01.000" end="00:02.500">Hello</span></p></div></body></tt>"#;
        let parsed = parse_ttml_binary(raw, "en").unwrap();
        let mut buf = vec![0u8; 512];
        let written = encode_lyrics_binary(&parsed, &mut buf).unwrap();
        assert!(written > LYRICS_HEADER_BYTES);
        assert_eq!(u32::from_le_bytes([buf[12], buf[13], buf[14], buf[15]]), 2); // line + end gap
    }

    #[test]
    fn synthesizes_words_binary_roundtrip() {
        let mut input = Vec::new();
        input.extend_from_slice(&1u32.to_le_bytes()); // count
        input.extend_from_slice(&7i32.to_le_bytes()); // idx
        input.extend_from_slice(&1000i64.to_le_bytes()); // start
        input.extend_from_slice(&3000i64.to_le_bytes()); // next
        let text = "Hello world".as_bytes();
        input.extend_from_slice(&(text.len() as u32).to_le_bytes());
        input.extend_from_slice(text);

        let mut out = vec![0u8; 512];
        let written = synthesize_words_binary(&input, &mut out).unwrap();
        assert!(written > 12);
        assert_eq!(u32::from_le_bytes([out[0], out[1], out[2], out[3]]), 1);
        assert_eq!(i32::from_le_bytes([out[4], out[5], out[6], out[7]]), 7);
        assert_eq!(u16::from_le_bytes([out[8], out[9]]), 2);
    }

    #[test]
    fn steps_shared_frame_state_binary_search_and_spicy_math() {
        let timeline: Vec<u8> = [1000i64, 3000, 6000, 9000]
            .into_iter()
            .flat_map(i64::to_le_bytes)
            .collect();
        let mut state = [0u8; FRAME_STATE_BYTES];
        state[0..8].copy_from_slice(&3500i64.to_le_bytes()); // playhead
        state[8..16].copy_from_slice(&3000i64.to_le_bytes()); // word start
        state[16..24].copy_from_slice(&4000i64.to_le_bytes()); // word end
        state[24..28].copy_from_slice(&1u32.to_le_bytes()); // Spicy mode

        let idx = step_frame_state(&mut state, &timeline, 4);
        assert_eq!(idx, 1);
        let progress = f32::from_le_bytes([state[32], state[33], state[34], state[35]]);
        let scale = f32::from_le_bytes([state[36], state[37], state[38], state[39]]);
        let singing = u32::from_le_bytes([state[48], state[49], state[50], state[51]]);
        assert!((progress - 0.5).abs() < 1e-4);
        assert!(scale > 1.04); // peak of sin(0.5 * pi)
        assert_eq!(singing, 1);
    }
}
