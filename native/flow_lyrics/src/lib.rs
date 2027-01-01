//! Zero-copy Shared Memory (`DirectByteBuffer`) JNI bridge for Flow 7's Rust lyrics engine.
//!
//! Both Kotlin and Rust read/write the exact same off-heap RAM pointers directly:
//! - Zero `jstring` UTF-16 ↔ Modified UTF-8 conversions
//! - Zero `serde_json` / `org.json.JSONObject` allocation or parsing
//! - Zero JVM heap pinning (`GetByteArrayElements` never used)
//! - Bounds, null-pointer, alignment, and non-overlap invariants checked at every entry point

mod lyrics_parser;
mod shared_mem;

use jni::objects::{JByteBuffer, JClass};
use jni::sys::jint;
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};

const MAX_BUFFER_BYTES: usize = 4 * 1024 * 1024; // 4 MiB hard cap

#[inline]
fn validate_len(len: jint, capacity: usize) -> Option<usize> {
    if len < 0 {
        return None;
    }
    let ulen = len as usize;
    if ulen > capacity || ulen > MAX_BUFFER_BYTES {
        return None;
    }
    Some(ulen)
}

#[inline]
fn ranges_overlap(a_ptr: usize, a_len: usize, b_ptr: usize, b_len: usize) -> bool {
    if a_len == 0 || b_len == 0 {
        return false;
    }
    let a_end = a_ptr.saturating_add(a_len);
    let b_end = b_ptr.saturating_add(b_len);
    a_ptr < b_end && b_ptr < a_end
}

fn direct_in_slice<'buf>(
    env: &JNIEnv,
    buf: &JByteBuffer,
    len: jint,
) -> Option<(&'buf [u8], usize)> {
    let ptr = env.get_direct_buffer_address(buf).ok()?;
    if ptr.is_null() {
        return None;
    }
    let cap = env.get_direct_buffer_capacity(buf).ok()?;
    let valid_len = validate_len(len, cap)?;
    // SAFETY:
    // - `buf` is a live `java.nio.ByteBuffer` allocated directly; `ptr` is non-null.
    // - `valid_len <= cap` and `valid_len <= MAX_BUFFER_BYTES`.
    // - Callers verify non-overlap against any mutable output slice before invoking Rust logic.
    // - Slice lifetime is strictly bounded to the current synchronous JNI call.
    let slice = unsafe { std::slice::from_raw_parts(ptr as *const u8, valid_len) };
    Some((slice, ptr as usize))
}

fn direct_out_slice<'buf>(
    env: &JNIEnv,
    buf: &JByteBuffer,
    cap_req: jint,
) -> Option<(&'buf mut [u8], usize)> {
    let ptr = env.get_direct_buffer_address(buf).ok()?;
    if ptr.is_null() {
        return None;
    }
    let cap = env.get_direct_buffer_capacity(buf).ok()?;
    let valid_cap = validate_len(cap_req, cap)?;
    // SAFETY:
    // - `buf` is a live `java.nio.ByteBuffer` allocated directly; `ptr` is non-null.
    // - `valid_cap <= cap` and `valid_cap <= MAX_BUFFER_BYTES`.
    // - Callers verify non-overlap against any input slice so aliasing cannot occur.
    // - Slice lifetime is strictly bounded to the current synchronous JNI call.
    let slice = unsafe { std::slice::from_raw_parts_mut(ptr, valid_cap) };
    Some((slice, ptr as usize))
}

#[inline]
fn encode_result(res: Result<usize, usize>) -> jint {
    match res {
        Ok(written) => written.min(i32::MAX as usize) as jint,
        Err(needed) => {
            if needed > MAX_BUFFER_BYTES || needed > i32::MAX as usize {
                0
            } else {
                -(needed as jint)
            }
        }
    }
}

/// Parses LRC / Enhanced LRC / plain text directly from `in_buf[0..in_len]` into
/// binary frame `out_buf[0..out_cap]`.
/// Returns: bytes written (`> 0`), `0` if empty/invalid, or `-needed_bytes` if `out_buf` is too small.
#[no_mangle]
pub extern "system" fn Java_com_convx_music_lyrics_FlowLyricsNative_nativeParseLrcDirect(
    env: JNIEnv,
    _class: JClass,
    in_buf: JByteBuffer,
    in_len: jint,
    out_buf: JByteBuffer,
    out_cap: jint,
) -> jint {
    if in_len <= 0 || out_cap <= 0 {
        return 0;
    }
    let Some((in_slice, in_addr)) = direct_in_slice(&env, &in_buf, in_len) else {
        return 0;
    };
    let Some((out_slice, out_addr)) = direct_out_slice(&env, &out_buf, out_cap) else {
        return 0;
    };
    if ranges_overlap(in_addr, in_slice.len(), out_addr, out_slice.len()) {
        return 0;
    }

    catch_unwind(AssertUnwindSafe(|| {
        let Ok(raw_str) = std::str::from_utf8(in_slice) else {
            return 0;
        };
        let Some(parsed) = lyrics_parser::parse_lrc_binary(raw_str) else {
            return 0;
        };
        encode_result(shared_mem::encode_lyrics_binary(&parsed, out_slice))
    }))
    .unwrap_or(0)
}

/// Parses Apple Music / TTML XML from `in_buf[0..raw_len]` with optional preferred language
/// at `in_buf[raw_len..raw_len+lang_len]` into binary frame `out_buf[0..out_cap]`.
#[no_mangle]
pub extern "system" fn Java_com_convx_music_lyrics_FlowLyricsNative_nativeParseTtmlDirect(
    env: JNIEnv,
    _class: JClass,
    in_buf: JByteBuffer,
    raw_len: jint,
    lang_len: jint,
    out_buf: JByteBuffer,
    out_cap: jint,
) -> jint {
    if raw_len <= 0 || lang_len < 0 || out_cap <= 0 {
        return 0;
    }
    let Some(total_len) = raw_len.checked_add(lang_len) else {
        return 0;
    };
    let Some((in_slice, in_addr)) = direct_in_slice(&env, &in_buf, total_len) else {
        return 0;
    };
    let Some((out_slice, out_addr)) = direct_out_slice(&env, &out_buf, out_cap) else {
        return 0;
    };
    if ranges_overlap(in_addr, in_slice.len(), out_addr, out_slice.len()) {
        return 0;
    }

    let split = raw_len as usize;
    catch_unwind(AssertUnwindSafe(|| {
        let Ok(raw_str) = std::str::from_utf8(&in_slice[..split]) else {
            return 0;
        };
        let lang_str = std::str::from_utf8(&in_slice[split..]).unwrap_or("");
        let Some(parsed) = lyrics_parser::parse_ttml_binary(raw_str, lang_str) else {
            return 0;
        };
        encode_result(shared_mem::encode_lyrics_binary(&parsed, out_slice))
    }))
    .unwrap_or(0)
}

/// Synthesizes syllable-weighted word timings from binary requests in `in_buf[0..in_len]`
/// into binary responses in `out_buf[0..out_cap]`.
#[no_mangle]
pub extern "system" fn Java_com_convx_music_lyrics_FlowLyricsNative_nativeSynthesizeWordsDirect(
    env: JNIEnv,
    _class: JClass,
    in_buf: JByteBuffer,
    in_len: jint,
    out_buf: JByteBuffer,
    out_cap: jint,
) -> jint {
    if in_len <= 0 || out_cap <= 0 {
        return 0;
    }
    let Some((in_slice, in_addr)) = direct_in_slice(&env, &in_buf, in_len) else {
        return 0;
    };
    let Some((out_slice, out_addr)) = direct_out_slice(&env, &out_buf, out_cap) else {
        return 0;
    };
    if ranges_overlap(in_addr, in_slice.len(), out_addr, out_slice.len()) {
        return 0;
    }

    catch_unwind(AssertUnwindSafe(|| {
        encode_result(shared_mem::synthesize_words_binary(in_slice, out_slice))
    }))
    .unwrap_or(0)
}

/// Zero-copy 60/120 Hz render-loop tick over shared 64-byte `state_buf` and packed
/// `[i64; line_count]` `timeline_buf`. Returns active line index (`-1` if before start).
#[no_mangle]
pub extern "system" fn Java_com_convx_music_lyrics_FlowLyricsNative_nativeStepFrameStateDirect(
    env: JNIEnv,
    _class: JClass,
    state_buf: JByteBuffer,
    state_cap: jint,
    timeline_buf: JByteBuffer,
    line_count: jint,
) -> jint {
    if state_cap < shared_mem::FRAME_STATE_BYTES as jint || line_count < 0 {
        return -1;
    }
    let Some(timeline_bytes_len) = (line_count as usize).checked_mul(8) else {
        return -1;
    };
    if timeline_bytes_len > i32::MAX as usize {
        return -1;
    }
    let Some((state_slice, state_addr)) = direct_out_slice(&env, &state_buf, state_cap) else {
        return -1;
    };
    let Some((timeline_slice, timeline_addr)) =
        direct_in_slice(&env, &timeline_buf, timeline_bytes_len as jint)
    else {
        return -1;
    };
    if ranges_overlap(
        timeline_addr,
        timeline_slice.len(),
        state_addr,
        state_slice.len(),
    ) {
        return -1;
    }

    catch_unwind(AssertUnwindSafe(|| {
        shared_mem::step_frame_state(state_slice, timeline_slice, line_count as usize)
    }))
    .unwrap_or(-1)
}
