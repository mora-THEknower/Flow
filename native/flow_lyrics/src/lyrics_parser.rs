//! Fast native LRC/TTML parsers (with offset/multi-stamp expansion, x-bg filtering,
//! translations), syllable-weighted word timing synthesizer, and Unicode fuzzy ranker.

use serde::{Deserialize, Serialize};
use std::collections::HashMap;

#[derive(Clone, Serialize)]
pub(crate) struct ParsedWord {
    pub(crate) b: i64,
    pub(crate) e: i64,
    pub(crate) t: String,
}

pub(crate) struct BinaryLyricLine {
    pub(crate) time_ms: Option<i64>,
    pub(crate) text: String,
    pub(crate) translation: Option<String>,
    pub(crate) agent: Option<String>,
    pub(crate) is_bg: bool,
    pub(crate) words: Vec<ParsedWord>,
}

pub(crate) struct BinaryLyrics {
    pub(crate) synced: bool,
    pub(crate) lines: Vec<BinaryLyricLine>,
}

#[derive(Serialize)]
struct ParsedLine {
    t: Option<i64>,
    s: String,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    w: Vec<ParsedWord>,
}

#[derive(Serialize)]
struct ParsedLyrics {
    synced: bool,
    lines: Vec<ParsedLine>,
}

/// Parses a single `mm:ss`, `mm:ss.xx`, `mm:ss.xxx`, or `mm:ss:xx` timestamp slice (no brackets).
fn parse_raw_stamp_ms(inside: &str) -> Option<i64> {
    let inside = inside.trim();
    let colon = inside.find(':')?;
    let (m_str, sec_part) = inside.split_at(colon);
    let sec_part = &sec_part[1..];
    if m_str.is_empty() || m_str.len() > 3 || !m_str.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let minutes: i64 = m_str.parse().ok()?;

    let (s_str, frac_ms) = if let Some(sep) = sec_part.find(['.', ':']) {
        let (s, frac) = sec_part.split_at(sep);
        let f = &frac[1..];
        if f.is_empty() || f.len() > 3 || !f.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        let val: i64 = f.parse().ok()?;
        let ms = match f.len() {
            1 => val * 100,
            2 => val * 10,
            _ => val,
        };
        (s, ms)
    } else {
        (sec_part, 0)
    };

    if s_str.len() != 2 || !s_str.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let seconds: i64 = s_str.parse().ok()?;
    Some(minutes * 60_000 + seconds * 1_000 + frac_ms)
}

fn parse_bracket_stamp(rest: &str, open: u8, close_ch: u8) -> Option<(i64, usize)> {
    let bytes = rest.as_bytes();
    if !bytes.starts_with(&[open]) {
        return None;
    }
    let close = bytes.iter().position(|&b| b == close_ch)?;
    let ms = parse_raw_stamp_ms(&rest[1..close])?;
    Some((ms, close + 1))
}

/// Parses an inline Enhanced LRC `<mm:ss.xx>` or Convx RichSync `<mm:ss.xxx|mm:ss.xxx>` tag.
/// Returns `(start_ms, optional_end_ms, bytes_consumed)`.
fn parse_angle_stamp_range(rest: &str) -> Option<(i64, Option<i64>, usize)> {
    let bytes = rest.as_bytes();
    if !bytes.starts_with(&[b'<']) {
        return None;
    }
    let close = bytes.iter().position(|&b| b == b'>')?;
    let inside = &rest[1..close];
    if let Some(pipe) = inside.find('|') {
        let start_ms = parse_raw_stamp_ms(&inside[..pipe])?;
        let end_ms = parse_raw_stamp_ms(&inside[pipe + 1..]);
        Some((start_ms, end_ms, close + 1))
    } else {
        let start_ms = parse_raw_stamp_ms(inside)?;
        Some((start_ms, None, close + 1))
    }
}

/// Parses an `[mm:ss.xx]` tag inside square brackets `[...]`.
fn parse_leading_stamp(rest: &str) -> Option<(i64, usize)> {
    parse_bracket_stamp(rest, b'[', b']')
}

/// Unescapes literal JSON-escaped newlines/quotes often persisted in DB lyric strings.
fn normalize_raw_lyrics(raw: &str) -> String {
    let mut s = raw.strip_prefix('\u{FEFF}').unwrap_or(raw).trim();
    if s.len() >= 2 && s.starts_with('"') && s.ends_with('"') {
        s = &s[1..s.len() - 1];
    }
    let needs_unescape = s.contains("\\n") || s.contains("\\r") || s.contains("\\t") || s.contains("\\\\");
    let unescaped = if needs_unescape {
        s.replace("\\\\", "\\")
            .replace("\\n", "\n")
            .replace("\\r", "\r")
            .replace("\\t", "\t")
    } else {
        s.to_string()
    };
    if unescaped.contains('&') {
        decode_xml_entities(&unescaped)
    } else {
        unescaped
    }
}

/// Extracts optional `{agent:xxx}` and leading `{bg}` markers from a lyric line body.
fn extract_line_markers(body: &str) -> (Option<String>, bool, &str) {
    let mut s = body.trim_start();
    let mut agent: Option<String> = None;
    let mut is_bg = false;

    loop {
        if let Some(rest) = s.strip_prefix("{bg}") {
            is_bg = true;
            s = rest.trim_start();
            continue;
        }
        if let Some(rest) = s.strip_prefix("{agent:") {
            if let Some(end) = rest.find('}') {
                let val = rest[..end].trim();
                if !val.is_empty() {
                    agent = Some(val.to_string());
                }
                s = rest[end + 1..].trim_start();
                continue;
            }
        }
        break;
    }
    (agent, is_bg, s)
}

/// Removes any leftover inline `<mm:ss...>` or `<mm:ss...|mm:ss...>` tags so raw timestamps never leak to UI.
fn strip_angle_timestamps(text: &str) -> String {
    if !text.contains('<') {
        return text.to_string();
    }
    let mut out = String::with_capacity(text.len());
    let mut i = 0usize;
    while i < text.len() {
        let slice = &text[i..];
        if let Some((_, _, consumed)) = parse_angle_stamp_range(slice) {
            i += consumed;
            if !out.ends_with(' ') && !out.is_empty() {
                out.push(' ');
            }
        } else if let Some(ch) = slice.chars().next() {
            out.push(ch);
            i += ch.len_utf8();
        } else {
            break;
        }
    }
    out.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn parse_enhanced_body(body: &str, base_line_ms: i64, offset: i64) -> Option<(String, Vec<ParsedWord>)> {
    if !body.contains('<') {
        return None;
    }
    let mut clean = String::with_capacity(body.len());
    let mut segs: Vec<(i64, Option<i64>, String)> = Vec::new();
    let mut current_start = base_line_ms;
    let mut current_end: Option<i64> = None;
    let mut cur_word = String::new();
    let mut i = 0usize;
    let mut found_tag = false;

    while i < body.len() {
        let slice = &body[i..];
        if let Some((tag_start, tag_end, consumed)) = parse_angle_stamp_range(slice) {
            found_tag = true;
            let trimmed = cur_word.trim();
            if !trimmed.is_empty() {
                segs.push((current_start, current_end, trimmed.to_string()));
            }
            cur_word.clear();
            current_start = tag_start;
            current_end = tag_end;
            if !clean.is_empty() && !clean.ends_with(' ') {
                clean.push(' ');
            }
            i += consumed;
        } else {
            let ch = slice.chars().next()?;
            clean.push(ch);
            cur_word.push(ch);
            i += ch.len_utf8();
        }
    }

    if !found_tag {
        return None;
    }
    let trimmed = cur_word.trim();
    if !trimmed.is_empty() {
        segs.push((current_start, current_end, trimmed.to_string()));
    }
    let clean_text = clean.split_whitespace().collect::<Vec<_>>().join(" ");
    if clean_text.is_empty() {
        return None;
    }

    let mut words = Vec::with_capacity(segs.len());
    for idx in 0..segs.len() {
        let b = (segs[idx].0 - offset).max(0);
        let declared_end = segs[idx].1.map(|ev| (ev - offset).max(0));
        let next_start = segs.get(idx + 1).map(|next| (next.0 - offset).max(0));
        let raw_end = match (declared_end, next_start) {
            (Some(de), Some(ns)) => de.min(ns),
            (Some(de), None) => de,
            (None, Some(ns)) => ns,
            (None, None) => b + 600,
        };
        let e = raw_end.max(b + 40);
        words.push(ParsedWord {
            b,
            e,
            t: segs[idx].2.clone(),
        });
    }
    Some((clean_text, words))
}

fn parse_offset_tag(raw: &str) -> i64 {
    for line in raw.lines() {
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix('[') {
            if let Some(end) = rest.find(']') {
                let inner = &rest[..end];
                if inner.len() >= 7 && inner[..7].eq_ignore_ascii_case("offset:") {
                    if let Ok(v) = inner[7..].trim().parse::<i64>() {
                        return v;
                    }
                }
            }
        }
    }
    0
}

fn is_metadata_tag_line(trimmed: &str) -> bool {
    if !(trimmed.starts_with('[') && trimmed.ends_with(']')) {
        return false;
    }
    let inner = &trimmed[1..trimmed.len() - 1];
    if let Some(colon) = inner.find(':') {
        let prefix = &inner[..colon];
        !prefix.is_empty() && prefix.bytes().all(|b| b.is_ascii_alphabetic())
    } else {
        false
    }
}

pub(crate) fn parse_lrc_binary(raw: &str) -> Option<BinaryLyrics> {
    let normalized = normalize_raw_lyrics(raw);
    let text = normalized.as_str();
    let offset = parse_offset_tag(text);
    let mut timed: Vec<(i64, String, Option<String>, bool, Vec<ParsedWord>)> = Vec::new();

    for line in text.lines() {
        let mut cursor = line.trim_start();
        let mut stamps: Vec<i64> = Vec::new();
        while let Some((ms, consumed)) = parse_leading_stamp(cursor) {
            stamps.push(ms);
            cursor = &cursor[consumed..];
        }
        if stamps.is_empty() {
            continue;
        }
        let (agent, is_bg, marker_stripped) = extract_line_markers(cursor);
        let body = marker_stripped.trim();
        let base_stamp = stamps[0];
        if let Some((clean_text, base_words)) = parse_enhanced_body(body, base_stamp, offset) {
            for stamp in stamps {
                let delta = stamp - base_stamp;
                let shifted_words = base_words
                    .iter()
                    .map(|w| ParsedWord {
                        b: (w.b + delta).max(0),
                        e: (w.e + delta).max((w.b + delta).max(0) + 40),
                        t: w.t.clone(),
                    })
                    .collect();
                timed.push((
                    (stamp - offset).max(0),
                    clean_text.clone(),
                    agent.clone(),
                    is_bg,
                    shifted_words,
                ));
            }
        } else {
            let safe_body = strip_angle_timestamps(body);
            for stamp in stamps {
                timed.push((
                    (stamp - offset).max(0),
                    safe_body.clone(),
                    agent.clone(),
                    is_bg,
                    Vec::new(),
                ));
            }
        }
    }

    if !timed.is_empty() {
        timed.sort_by_key(|(ms, _, _, _, _)| *ms);
        let len = timed.len();
        for i in 0..len {
            let next_t = timed.get(i + 1).map(|(ms, _, _, _, _)| *ms);
            let start_t = timed[i].0;
            if timed[i].4.is_empty() && !timed[i].1.trim().is_empty() {
                // Guarantee EVERY synced lyric line has word-by-word timings.
                timed[i].4 = synthesize_line_words(&timed[i].1, start_t, next_t);
            } else if let (Some(nt), Some(last)) = (next_t, timed[i].4.last_mut()) {
                if nt > last.b {
                    last.e = nt.min(last.b + 900).max(last.b + 40);
                }
            }
        }
        return Some(BinaryLyrics {
            synced: true,
            lines: timed
                .into_iter()
                .map(|(t, s, agent, is_bg, w)| BinaryLyricLine {
                    time_ms: Some(t),
                    text: s,
                    translation: None,
                    agent,
                    is_bg,
                    words: w,
                })
                .collect(),
        });
    }

    let mut plain: Vec<String> = text
        .lines()
        .map(str::trim)
        .filter(|line| !is_metadata_tag_line(line))
        .map(strip_angle_timestamps)
        .collect();

    while plain.first().is_some_and(|s| s.is_empty()) {
        plain.remove(0);
    }
    while plain.last().is_some_and(|s| s.is_empty()) {
        plain.pop();
    }
    if plain.is_empty() {
        return None;
    }

    Some(BinaryLyrics {
        synced: false,
        lines: plain
            .into_iter()
            .map(|s| BinaryLyricLine {
                time_ms: None,
                text: s,
                translation: None,
                agent: None,
                is_bg: false,
                words: Vec::new(),
            })
            .collect(),
    })
}

/// Parses an LRC or Enhanced LRC or plain-text lyrics payload into compact JSON:
/// `{"synced":bool,"lines":[{"t":ms|null,"s":"text","w":[{"b":ms,"e":ms,"t":"word"}]}]}`.
/// Returns empty string if no usable lines exist.
#[cfg_attr(not(test), allow(dead_code))]
pub fn parse_lrc_json(raw: &str) -> String {
    let Some(parsed) = parse_lrc_binary(raw) else {
        return String::new();
    };
    let payload = ParsedLyrics {
        synced: parsed.synced,
        lines: parsed
            .lines
            .into_iter()
            .map(|l| ParsedLine {
                t: l.time_ms,
                s: l.text,
                w: l.words,
            })
            .collect(),
    };
    serde_json::to_string(&payload).unwrap_or_default()
}

#[cfg_attr(not(test), allow(dead_code))]
fn score_candidate(query_chars: &[char], candidate: &str) -> Option<i64> {
    if query_chars.is_empty() {
        return Some(1);
    }
    let lower = candidate.to_lowercase();
    let cand_chars: Vec<char> = lower.chars().collect();
    if cand_chars.len() < query_chars.len() {
        return None;
    }

    let q_str: String = query_chars.iter().collect();
    if lower == q_str {
        return Some(10_000);
    }
    if lower.starts_with(&q_str) {
        return Some(5_500 - cand_chars.len() as i64);
    }
    if let Some(pos) = lower.find(&q_str) {
        let word_start = pos == 0
            || lower[..pos]
                .chars()
                .next_back()
                .is_some_and(|c| !c.is_alphanumeric());
        return Some(if word_start { 4_000 } else { 2_500 } - pos as i64);
    }

    // Unicode fuzzy subsequence scan with word-start and consecutive-match bonuses.
    let mut qi = 0usize;
    let mut score = 600_i64;
    let mut prev_match: Option<usize> = None;
    for (ci, &ch) in cand_chars.iter().enumerate() {
        if qi >= query_chars.len() {
            break;
        }
        if ch == query_chars[qi] {
            let word_start = ci == 0 || !cand_chars[ci - 1].is_alphanumeric();
            if let Some(prev) = prev_match {
                if ci == prev + 1 {
                    score += 85;
                } else {
                    score -= (ci - prev - 1).min(20) as i64 * 4;
                }
            }
            if word_start {
                score += 60;
            }
            prev_match = Some(ci);
            qi += 1;
        }
    }

    if qi == query_chars.len() {
        Some(score - (cand_chars.len() - query_chars.len()).min(80) as i64)
    } else {
        None
    }
}

/// Public fuzzy candidate matcher shared with `catalog_sort`.
#[cfg_attr(not(test), allow(dead_code))]
pub(crate) fn score_candidate_pub(query_chars: &[char], candidate: &str) -> Option<i64> {
    score_candidate(query_chars, candidate)
}

#[derive(Serialize)]
struct TtmlOutLine {
    t: i64,
    s: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    tr: Option<String>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    w: Vec<ParsedWord>,
}

#[derive(Serialize)]
struct TtmlOutPayload {
    lines: Vec<TtmlOutLine>,
}

struct TtmlLine {
    start_ms: Option<i64>,
    end_ms: Option<i64>,
    text: String,
    words: Vec<ParsedWord>,
    key: Option<String>,
}

#[derive(Clone)]
struct ElementFrame {
    is_span: bool,
    start: Option<i64>,
    end: Option<i64>,
    is_bg: bool,
}

fn decode_xml_entities(input: &str) -> String {
    if !input.contains('&') {
        return input.to_string();
    }
    let mut out = String::with_capacity(input.len());
    let mut rest = input;
    while let Some(amp) = rest.find('&') {
        out.push_str(&rest[..amp]);
        let after_amp = &rest[amp + 1..];
        if let Some(semi) = after_amp.find(';') {
            let entity = &after_amp[..semi];
            let decoded_char = match entity {
                "amp" => Some('&'),
                "lt" => Some('<'),
                "gt" => Some('>'),
                "quot" => Some('"'),
                "apos" => Some('\''),
                _ if entity.starts_with("#x") || entity.starts_with("#X") => {
                    u32::from_str_radix(&entity[2..], 16).ok().and_then(char::from_u32)
                }
                _ if entity.starts_with('#') => {
                    entity[1..].parse::<u32>().ok().and_then(char::from_u32)
                }
                _ => None,
            };
            if let Some(ch) = decoded_char {
                out.push(ch);
                rest = &after_amp[semi + 1..];
                continue;
            }
        }
        out.push('&');
        rest = after_amp;
    }
    out.push_str(rest);
    out
}

fn parse_ttml_time(raw: Option<&str>) -> Option<i64> {
    let text = raw?.trim();
    if text.is_empty() {
        return None;
    }

    if text.contains(':') {
        let mut parts = text.split(':');
        let p0 = parts.next()?;
        let p1 = parts.next()?;
        let p2 = parts.next();
        if parts.next().is_some() {
            return None;
        }
        let (h_str, m_str, s_str) = match p2 {
            Some(sec) => (Some(p0), p1, sec),
            None => (None, p0, p1),
        };
        if let Some(h) = h_str {
            if h.is_empty() || !h.bytes().all(|b| b.is_ascii_digit()) {
                return None;
            }
        }
        if m_str.is_empty() || m_str.len() > 2 || !m_str.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        let (sec_int, sec_valid) = if let Some(dot) = s_str.find('.') {
            let (int_p, frac_p) = (&s_str[..dot], &s_str[dot + 1..]);
            (
                int_p,
                !int_p.is_empty()
                    && int_p.len() <= 2
                    && int_p.bytes().all(|b| b.is_ascii_digit())
                    && !frac_p.is_empty()
                    && frac_p.bytes().all(|b| b.is_ascii_digit()),
            )
        } else {
            (
                s_str,
                !s_str.is_empty()
                    && s_str.len() <= 2
                    && s_str.bytes().all(|b| b.is_ascii_digit()),
            )
        };
        let _ = sec_int;
        if !sec_valid {
            return None;
        }
        let hours: i64 = h_str.map(|h| h.parse().unwrap_or(0)).unwrap_or(0);
        let mins: i64 = m_str.parse().ok()?;
        let secs: f64 = s_str.parse().ok()?;
        return Some(hours * 3_600_000 + mins * 60_000 + (secs * 1_000.0).round() as i64);
    }

    let (num_str, unit) = if let Some(stripped) = text.strip_suffix("ms") {
        (stripped, "ms")
    } else if let Some(last) = text.as_bytes().last() {
        match *last {
            b'h' => (&text[..text.len() - 1], "h"),
            b'm' => (&text[..text.len() - 1], "m"),
            b's' => (&text[..text.len() - 1], "s"),
            _ => (text, ""),
        }
    } else {
        return None;
    };
    if num_str.is_empty() {
        return None;
    }
    let valid_num = if let Some(dot) = num_str.find('.') {
        let (a, b) = (&num_str[..dot], &num_str[dot + 1..]);
        !a.is_empty()
            && a.bytes().all(|c| c.is_ascii_digit())
            && !b.is_empty()
            && b.bytes().all(|c| c.is_ascii_digit())
    } else {
        num_str.bytes().all(|c| c.is_ascii_digit())
    };
    if !valid_num {
        return None;
    }
    let amount: f64 = num_str.parse().ok()?;
    let mult = match unit {
        "h" => 3_600_000.0,
        "m" => 60_000.0,
        "s" | "" => 1_000.0,
        "ms" => 1.0,
        _ => return None,
    };
    Some((amount * mult).round() as i64)
}

fn parse_xml_attributes(raw_attrs: &str) -> Vec<(String, String)> {
    let bytes = raw_attrs.as_bytes();
    let len = bytes.len();
    let mut i = 0usize;
    let mut out = Vec::new();
    while i < len {
        while i < len && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        if i >= len || bytes[i] == b'/' {
            break;
        }
        let name_start = i;
        while i < len && !bytes[i].is_ascii_whitespace() && bytes[i] != b'=' && bytes[i] != b'/' {
            i += 1;
        }
        let full_name = &raw_attrs[name_start..i];
        while i < len && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        if i >= len || bytes[i] != b'=' {
            continue;
        }
        i += 1;
        while i < len && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        if i >= len {
            break;
        }
        let quote = bytes[i];
        let val = if quote == b'"' || quote == b'\'' {
            i += 1;
            let val_start = i;
            while i < len && bytes[i] != quote {
                i += 1;
            }
            let slice = &raw_attrs[val_start..i];
            if i < len {
                i += 1;
            }
            slice
        } else {
            let val_start = i;
            while i < len && !bytes[i].is_ascii_whitespace() {
                i += 1;
            }
            &raw_attrs[val_start..i]
        };
        let local = full_name.rsplit(':').next().unwrap_or(full_name).to_string();
        out.push((local, decode_xml_entities(val)));
    }
    out
}

fn find_attr<'a>(attrs: &'a [(String, String)], local_name: &str) -> Option<&'a str> {
    attrs
        .iter()
        .find(|(k, _)| k == local_name)
        .map(|(_, v)| v.as_str())
}

fn collapse_ttml_whitespace(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut prev_space = true;
    for ch in s.chars() {
        if ch.is_whitespace() {
            if !prev_space {
                out.push(' ');
                prev_space = true;
            }
        } else {
            out.push(ch);
            prev_space = false;
        }
    }
    if out.ends_with(' ') {
        out.pop();
    }
    out
}

pub(crate) fn parse_ttml_binary(raw: &str, preferred_lang: &str) -> Option<BinaryLyrics> {
    if !raw.contains('<') {
        return None;
    }

    let mut lines: Vec<TtmlLine> = Vec::new();
    let mut translations: Vec<(String, HashMap<String, String>)> = Vec::new();

    let mut in_body = false;
    let mut p_active = false;
    let mut p_start_ms: Option<i64> = None;
    let mut p_end_ms: Option<i64> = None;
    let mut p_key: Option<String> = None;
    let mut first_span_ms: Option<i64> = None;
    let mut line_text = String::new();
    let mut line_words: Vec<ParsedWord> = Vec::new();
    let mut p_stack: Vec<ElementFrame> = Vec::new();

    let mut trans_active_idx: Option<usize> = None;
    let mut trans_depth: usize = 0;
    let mut active_text_for: Option<String> = None;
    let mut active_text_buf = String::new();

    let mut cursor = 0usize;
    let len = raw.len();

    while cursor < len {
        let rest = &raw[cursor..];
        let Some(lt_rel) = rest.find('<') else {
            let chunk = &rest;
            if p_active && !p_stack.iter().any(|f| f.is_bg) {
                let piece = decode_xml_entities(chunk);
                line_text.push_str(&piece);
                if let Some(frame) = p_stack.iter().rev().find(|f| f.is_span && f.start.is_some()) {
                    let trimmed = piece.trim();
                    if !trimmed.is_empty() {
                        if let Some(b) = frame.start {
                            let e = frame.end.unwrap_or(b + 300);
                            line_words.push(ParsedWord {
                                b,
                                e,
                                t: trimmed.to_string(),
                            });
                        }
                    }
                }
            } else if active_text_for.is_some() {
                active_text_buf.push_str(&decode_xml_entities(chunk));
            }
            break;
        };

        if lt_rel > 0 {
            let chunk = &rest[..lt_rel];
            if p_active && !p_stack.iter().any(|f| f.is_bg) {
                let piece = decode_xml_entities(chunk);
                line_text.push_str(&piece);
                if let Some(frame) = p_stack.iter().rev().find(|f| f.is_span && f.start.is_some()) {
                    let trimmed = piece.trim();
                    if !trimmed.is_empty() {
                        if let Some(b) = frame.start {
                            let e = frame.end.unwrap_or(b + 300);
                            line_words.push(ParsedWord {
                                b,
                                e,
                                t: trimmed.to_string(),
                            });
                        }
                    }
                }
            } else if active_text_for.is_some() {
                active_text_buf.push_str(&decode_xml_entities(chunk));
            }
        }

        let tag_start = cursor + lt_rel;
        let after_lt = &raw[tag_start + 1..];

        if after_lt.starts_with("!--") {
            if let Some(end_c) = after_lt.find("-->") {
                cursor = tag_start + 1 + end_c + 3;
                continue;
            } else {
                break;
            }
        }
        if after_lt.starts_with("![CDATA[") {
            let body_s = &after_lt[8..];
            if let Some(end_c) = body_s.find("]]>") {
                let piece = &body_s[..end_c];
                if p_active && !p_stack.iter().any(|f| f.is_bg) {
                    line_text.push_str(piece);
                } else if active_text_for.is_some() {
                    active_text_buf.push_str(piece);
                }
                cursor = tag_start + 1 + 8 + end_c + 3;
                continue;
            } else {
                break;
            }
        }
        if after_lt.starts_with('?') {
            if let Some(end_q) = after_lt.find("?>") {
                cursor = tag_start + 1 + end_q + 2;
                continue;
            } else {
                break;
            }
        }

        let Some(gt_rel) = after_lt.find('>') else {
            break;
        };
        let inside = after_lt[..gt_rel].trim();
        cursor = tag_start + 1 + gt_rel + 1;
        if inside.is_empty() {
            continue;
        }

        if let Some(closing) = inside.strip_prefix('/') {
            let tag_name = closing.trim().rsplit(':').next().unwrap_or(closing.trim());
            if p_active {
                if tag_name == "p" {
                    p_active = false;
                    lines.push(TtmlLine {
                        start_ms: p_start_ms.or(first_span_ms),
                        end_ms: p_end_ms,
                        text: collapse_ttml_whitespace(&line_text),
                        words: std::mem::take(&mut line_words),
                        key: p_key.take(),
                    });
                    line_text.clear();
                } else if !p_stack.is_empty() {
                    p_stack.pop();
                }
            } else if trans_active_idx.is_some() {
                if tag_name == "text" {
                    if let (Some(idx), Some(k)) = (trans_active_idx, active_text_for.take()) {
                        let val = active_text_buf.trim();
                        if !val.is_empty() {
                            translations[idx].1.insert(k, val.to_string());
                        }
                    }
                    active_text_buf.clear();
                }
                trans_depth = trans_depth.saturating_sub(1);
                if trans_depth == 0 {
                    trans_active_idx = None;
                }
            } else if tag_name == "body" {
                in_body = false;
            }
            continue;
        }

        let self_closing = inside.ends_with('/');
        let tag_body = if self_closing {
            inside[..inside.len() - 1].trim_end()
        } else {
            inside
        };
        let split_pos = tag_body
            .find(|c: char| c.is_ascii_whitespace())
            .unwrap_or(tag_body.len());
        let raw_name = &tag_body[..split_pos];
        let tag_name = raw_name.rsplit(':').next().unwrap_or(raw_name);
        let attrs_raw = &tag_body[split_pos..];

        if p_active {
            let attrs = parse_xml_attributes(attrs_raw);
            let begin = parse_ttml_time(find_attr(&attrs, "begin"));
            let end = parse_ttml_time(find_attr(&attrs, "end"));
            let parent_bg = p_stack.last().is_some_and(|f| f.is_bg);
            let is_bg = parent_bg || find_attr(&attrs, "role") == Some("x-bg");
            if !is_bg && first_span_ms.is_none() {
                first_span_ms = begin;
            }
            if tag_name == "br" && !is_bg {
                line_text.push(' ');
            }
            if !self_closing {
                p_stack.push(ElementFrame {
                    is_span: tag_name == "span",
                    start: begin,
                    end,
                    is_bg,
                });
            }
            continue;
        }

        if let Some(_idx) = trans_active_idx {
            if !self_closing {
                trans_depth += 1;
            }
            if tag_name == "text" {
                let attrs = parse_xml_attributes(attrs_raw);
                if let Some(k) = find_attr(&attrs, "for") {
                    active_text_for = Some(k.to_string());
                    active_text_buf.clear();
                }
            }
            continue;
        }

        match tag_name {
            "body" if !self_closing => {
                in_body = true;
            }
            "p" if in_body => {
                let attrs = parse_xml_attributes(attrs_raw);
                p_start_ms = parse_ttml_time(find_attr(&attrs, "begin"));
                p_end_ms = parse_ttml_time(find_attr(&attrs, "end"));
                p_key = find_attr(&attrs, "key").map(|s| s.to_string());
                first_span_ms = None;
                line_text.clear();
                line_words.clear();
                p_stack.clear();
                if self_closing {
                    lines.push(TtmlLine {
                        start_ms: p_start_ms,
                        end_ms: p_end_ms,
                        text: String::new(),
                        words: Vec::new(),
                        key: p_key.take(),
                    });
                } else {
                    p_active = true;
                }
            }
            "translation" if !self_closing => {
                let attrs = parse_xml_attributes(attrs_raw);
                if let Some(lang) = find_attr(&attrs, "lang") {
                    let existing = translations.iter().position(|(l, _)| l == lang);
                    let idx = match existing {
                        Some(pos) => pos,
                        None => {
                            translations.push((lang.to_string(), HashMap::new()));
                            translations.len() - 1
                        }
                    };
                    trans_active_idx = Some(idx);
                    trans_depth = 1;
                    active_text_for = None;
                    active_text_buf.clear();
                }
            }
            _ => {}
        }
    }

    let timed: Vec<TtmlLine> = lines
        .into_iter()
        .filter(|l| l.start_ms.is_some() && !l.text.trim().is_empty())
        .collect();
    if timed.is_empty() {
        return None;
    }

    let chosen_tr: Option<&HashMap<String, String>> = if preferred_lang.is_empty() {
        None
    } else {
        translations
            .iter()
            .find(|(lang, _)| {
                lang.split('-')
                    .next()
                    .unwrap_or(lang.as_str())
                    .eq_ignore_ascii_case(preferred_lang)
            })
            .map(|(_, m)| m)
    };

    const GAP_MS: i64 = 3_000;
    let mut out_lines = Vec::with_capacity(timed.len() * 2);
    for (idx, line) in timed.iter().enumerate() {
        let Some(start) = line.start_ms else { continue };
        let tr = chosen_tr.and_then(|map| {
            line.key
                .as_ref()
                .and_then(|k| map.get(k))
                .cloned()
        });
        let next_ms = timed.get(idx + 1).and_then(|n| n.start_ms);
        let words = if line.words.is_empty() && !line.text.trim().is_empty() {
            synthesize_line_words(&line.text, start, next_ms)
        } else {
            line.words.clone()
        };
        out_lines.push(BinaryLyricLine {
            time_ms: Some(start),
            text: line.text.clone(),
            translation: tr,
            agent: None,
            is_bg: false,
            words,
        });
        if let Some(end_ms) = line.end_ms {
            if next_ms.is_none_or(|n| n - end_ms >= GAP_MS) {
                out_lines.push(BinaryLyricLine {
                    time_ms: Some(end_ms),
                    text: String::new(),
                    translation: None,
                    agent: None,
                    is_bg: false,
                    words: Vec::new(),
                });
            }
        }
    }

    Some(BinaryLyrics {
        synced: true,
        lines: out_lines,
    })
}

/// Parses an Apple Music / TTML lyrics XML payload into compact JSON matching `Ttml.kt`:
/// `{"lines":[{"t":ms,"s":"text","tr":"translation","w":[{"b":ms,"e":ms,"t":"word"}]}]}`.
/// Returns empty string when not valid TTML or no timed lines exist.
#[cfg_attr(not(test), allow(dead_code))]
pub fn parse_ttml_json(raw: &str, preferred_lang: &str) -> String {
    let Some(parsed) = parse_ttml_binary(raw, preferred_lang) else {
        return String::new();
    };
    let out_lines = parsed
        .lines
        .into_iter()
        .map(|l| TtmlOutLine {
            t: l.time_ms.unwrap_or(0),
            s: l.text,
            tr: l.translation,
            w: l.words,
        })
        .collect();
    serde_json::to_string(&TtmlOutPayload { lines: out_lines }).unwrap_or_default()
}

#[cfg_attr(not(test), allow(dead_code))]
#[derive(Deserialize)]
struct SynthLineInput {
    i: usize,
    b: i64,
    n: Option<i64>,
    s: String,
}

#[cfg_attr(not(test), allow(dead_code))]
#[derive(Serialize)]
struct SynthLineOutput {
    i: usize,
    w: Vec<ParsedWord>,
}

#[inline]
fn is_combining_mark(ch: char) -> bool {
    matches!(
        ch,
        '\u{0300}'..='\u{036F}'
            | '\u{0591}'..='\u{05C7}'
            | '\u{0610}'..='\u{061A}'
            | '\u{064B}'..='\u{065F}'
            | '\u{0670}'
            | '\u{06D6}'..='\u{06DC}'
            | '\u{06DF}'..='\u{06E4}'
            | '\u{06E7}'..='\u{06E8}'
            | '\u{06EA}'..='\u{06ED}'
            | '\u{FE20}'..='\u{FE2F}'
    )
}

#[inline]
fn is_arabic_char(ch: char) -> bool {
    matches!(
        ch,
        '\u{0600}'..='\u{06FF}'
            | '\u{0750}'..='\u{077F}'
            | '\u{08A0}'..='\u{08FF}'
            | '\u{FB50}'..='\u{FDFF}'
            | '\u{FE70}'..='\u{FEFF}'
    )
}

#[inline]
fn is_cjk_ideograph(ch: char) -> bool {
    matches!(
        ch,
        '\u{4E00}'..='\u{9FFF}'
            | '\u{3040}'..='\u{309F}'
            | '\u{30A0}'..='\u{30FF}'
    )
}

#[inline]
fn is_arabic_long_vowel(ch: char) -> bool {
    matches!(ch, 'ا' | 'و' | 'ي' | 'ى' | 'آ')
}

#[inline]
fn is_latin_vowel(ch: char) -> bool {
    matches!(ch.to_ascii_lowercase(), 'a' | 'e' | 'i' | 'o' | 'u' | 'y')
}

fn tokenize_for_word_sync(text: &str) -> Vec<String> {
    let mut out = Vec::new();
    for tok in text.trim().split_whitespace() {
        if tok.is_empty() {
            continue;
        }
        let char_count = tok.chars().count();
        if char_count > 3 && tok.chars().all(is_cjk_ideograph) {
            let chars: Vec<char> = tok.chars().collect();
            let mut idx = 0usize;
            while idx < chars.len() {
                let end = (idx + 2).min(chars.len());
                out.push(chars[idx..end].iter().collect());
                idx = end;
            }
        } else {
            out.push(tok.to_string());
        }
    }
    out
}

fn estimate_word_weight(token: &str, is_last: bool) -> (f32, f32) {
    let mut arabic_base = 0_i32;
    let mut arabic_long_vowel = 0_i32;
    let mut cjk_count = 0_i32;
    let mut latin_letters = 0_i32;
    let mut latin_syllables = 0_i32;
    let mut prev_vowel = false;

    for ch in token.chars() {
        if is_combining_mark(ch) {
            continue;
        }
        if is_arabic_char(ch) {
            arabic_base += 1;
            if is_arabic_long_vowel(ch) {
                arabic_long_vowel += 1;
            }
            prev_vowel = false;
        } else if is_cjk_ideograph(ch) {
            cjk_count += 1;
            prev_vowel = false;
        } else if ch.is_alphabetic() {
            latin_letters += 1;
            let is_v = is_latin_vowel(ch);
            if is_v && !prev_vowel {
                latin_syllables += 1;
            }
            prev_vowel = is_v;
        } else {
            prev_vowel = false;
        }
    }

    let base_vocal = if arabic_base > 0 && arabic_base >= latin_letters {
        (arabic_base as f32 * 0.42 + arabic_long_vowel as f32 * 0.35).max(0.95)
    } else if cjk_count > 0 && cjk_count >= latin_letters {
        (cjk_count as f32 * 0.95).max(0.95)
    } else if latin_letters > 0 {
        (latin_syllables.max(1) as f32 * 0.68 + latin_letters as f32 * 0.24).max(0.85)
    } else {
        0.85
    };
    let vocal = if is_last { base_vocal + 0.35 } else { base_vocal };

    let last_visible = token.chars().next_back();
    let pause = if is_last {
        0.0
    } else if let Some(ch) = last_visible {
        match ch {
            '.' | '!' | '?' | '؟' | '—' | '…' => 0.80,
            ',' | '،' | ';' | ':' | '、' => 0.50,
            _ => 0.08,
        }
    } else {
        0.0
    };
    (vocal, pause)
}

pub(crate) fn synthesize_line_words(text: &str, start_ms: i64, next_start_ms: Option<i64>) -> Vec<ParsedWord> {
    let tokens = tokenize_for_word_sync(text);
    if tokens.is_empty() {
        return Vec::new();
    }
    let last_idx = tokens.len() - 1;
    let weights: Vec<(f32, f32)> = tokens
        .iter()
        .enumerate()
        .map(|(i, t)| estimate_word_weight(t, i == last_idx))
        .collect();
    let total_weight = weights
        .iter()
        .map(|(v, p)| (*v + *p) as f64)
        .sum::<f64>()
        .max(1.0) as f32;

    let natural_max_ms = ((total_weight * 460.0 + 950.0).round() as i64).clamp(1_600, 6_500);
    let gap_cap_ms = next_start_ms.map(|n| (n - 110).max(start_ms + 420));
    let effective_end_ms = match gap_cap_ms {
        Some(cap) => cap.min(start_ms + natural_max_ms),
        None => start_ms + natural_max_ms,
    };
    let span_ms = (effective_end_ms - start_ms).max(240);

    let pause_sum = weights.iter().map(|w| w.1 as f64).sum::<f64>() as f32;
    let vocal_sum = (weights.iter().map(|w| w.0 as f64).sum::<f64>() as f32).max(1.0);
    let max_pause_budget = span_ms as f32 * 0.18;
    let pause_scale = if pause_sum > 0.0 {
        (span_ms as f32 / total_weight).min(max_pause_budget / pause_sum)
    } else {
        0.0
    };
    let total_pause_ms = pause_sum * pause_scale;
    let vocal_budget_ms = (span_ms as f32 - total_pause_ms).max(span_ms as f32 * 0.78);

    let min_word_ms = 60.min(((vocal_budget_ms / tokens.len() as f32).round() as i64).max(20));
    let mut raw_durations = vec![0_i64; tokens.len()];
    let mut allocated_vocals = 0_i64;
    for i in 0..tokens.len() {
        let w_dur = if i == last_idx {
            (vocal_budget_ms.round() as i64 - allocated_vocals).max(min_word_ms)
        } else {
            ((vocal_budget_ms * (weights[i].0 / vocal_sum)).round() as i64).max(min_word_ms)
        };
        raw_durations[i] = w_dur;
        allocated_vocals += w_dur;
    }

    let vocal_budget_round = vocal_budget_ms.round() as i64;
    if allocated_vocals > vocal_budget_round && allocated_vocals > 0 {
        let ratio = vocal_budget_ms / allocated_vocals as f32;
        let mut used = 0_i64;
        for i in 0..tokens.len() {
            raw_durations[i] = if i == last_idx {
                (vocal_budget_round - used).max(20)
            } else {
                let d = ((raw_durations[i] as f32) * ratio).round() as i64;
                let clamped = d.max(20);
                used += clamped;
                clamped
            };
        }
    }

    let mut out = Vec::with_capacity(tokens.len());
    let mut cursor = start_ms;
    for (i, tok) in tokens.into_iter().enumerate() {
        let dur = raw_durations[i].max(20);
        let w_end = if i == last_idx {
            effective_end_ms.max(cursor + 20)
        } else {
            (cursor + dur)
                .min(effective_end_ms - 20 * (last_idx - i) as i64)
                .max(cursor + 20)
        };
        out.push(ParsedWord {
            b: cursor,
            e: w_end,
            t: tok,
        });
        let pause_after = ((weights[i].1 * pause_scale).round() as i64).max(0);
        let rem = (last_idx - i) as i64;
        cursor = (w_end + pause_after).min(effective_end_ms - 20 * rem.max(0));
    }
    out
}

/// Synthesizes syllable-weighted word timings for line-synced JSON inputs `[{"i":idx,"b":startMs,"n":nextMs,"s":"text"}]`.
#[cfg_attr(not(test), allow(dead_code))]
pub fn synthesize_words_json(lines_json: &str) -> String {
    let Ok(inputs) = serde_json::from_str::<Vec<SynthLineInput>>(lines_json) else {
        return String::new();
    };
    let mut outputs = Vec::with_capacity(inputs.len());
    for item in inputs {
        let words = synthesize_line_words(&item.s, item.b, item.n);
        if !words.is_empty() {
            outputs.push(SynthLineOutput { i: item.i, w: words });
        }
    }
    serde_json::to_string(&outputs).unwrap_or_default()
}

/// Ranks JSON-encoded candidate strings against `query`, returning matching
/// zero-based indices ordered by descending relevance score.
#[cfg_attr(not(test), allow(dead_code))]
pub fn fuzzy_rank_indices(query: &str, candidates_json: &str) -> Vec<i32> {
    let trimmed = query.trim();
    let Ok(candidates) = serde_json::from_str::<Vec<String>>(candidates_json) else {
        return Vec::new();
    };
    if trimmed.is_empty() {
        return (0..candidates.len() as i32).collect();
    }
    let query_chars: Vec<char> = trimmed.to_lowercase().chars().collect();
    let mut scored: Vec<(i64, usize)> = candidates
        .iter()
        .enumerate()
        .filter_map(|(i, name)| score_candidate(&query_chars, name).map(|s| (s, i)))
        .collect();
    scored.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.cmp(&b.1)));
    scored.into_iter().map(|(_, i)| i as i32).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_bom_offset_and_multi_stamps() {
        let raw = "\u{FEFF}[ar:Artist]\n[offset:+250]\n[00:01.50][00:10.5]Chorus\n[00:05.000]Mid\n";
        let out = parse_lrc_json(raw);
        let parsed: serde_json::Value = serde_json::from_str(&out).unwrap();
        assert_eq!(parsed["synced"], true);
        let lines = parsed["lines"].as_array().unwrap();
        assert_eq!(lines.len(), 3);
        assert_eq!(lines[0]["t"], 1250);
        assert_eq!(lines[0]["s"], "Chorus");
        assert_eq!(lines[1]["t"], 4750);
        assert_eq!(lines[2]["t"], 10250);
    }

    #[test]
    fn parses_enhanced_lrc_inline_word_tags() {
        let raw = "[00:10.00]<00:10.00>Hello <00:10.45>world\n[00:12.00]Next line\n";
        let out = parse_lrc_json(raw);
        let parsed: serde_json::Value = serde_json::from_str(&out).unwrap();
        assert_eq!(parsed["synced"], true);
        let lines = parsed["lines"].as_array().unwrap();
        assert_eq!(lines[0]["s"], "Hello world");
        let words = lines[0]["w"].as_array().unwrap();
        assert_eq!(words.len(), 2);
        assert_eq!(words[0]["b"], 10_000);
        assert_eq!(words[0]["e"], 10_450);
        assert_eq!(words[0]["t"], "Hello");
        assert_eq!(words[1]["b"], 10_450);
        assert_eq!(words[1]["e"], 11_350);
        assert_eq!(words[1]["t"], "world");
    }

    #[test]
    fn falls_back_to_plain_lines_without_tags() {
        let raw = "[ti:Song]\n\nFirst line\nSecond line\n\n";
        let out = parse_lrc_json(raw);
        let parsed: serde_json::Value = serde_json::from_str(&out).unwrap();
        assert_eq!(parsed["synced"], false);
        assert_eq!(parsed["lines"].as_array().unwrap().len(), 2);
    }

    #[test]
    fn fuzzy_ranks_exact_prefix_and_subsequence() {
        let cands = serde_json::to_string(&vec![
            "My Nightly Drive",
            "Night",
            "Midnight City",
            "Something Unrelated",
            "Nightfall",
        ])
        .unwrap();
        let ranked = fuzzy_rank_indices("night", &cands);
        assert_eq!(ranked[0], 1); // Exact "Night"
        assert_eq!(ranked[1], 4); // Prefix "Nightfall"
        assert!(!ranked.contains(&3)); // Non-match filtered out
    }

    #[test]
    fn parses_ttml_spans_xbg_translations_and_gaps() {
        let raw = r#"
        <tt xml:lang="en">
          <head>
            <translations>
              <translation xml:lang="en-US">
                <text for="L1">Translated line</text>
              </translation>
            </translations>
          </head>
          <body>
            <div>
              <p begin="00:01.500" end="00:03.000" itunes:key="L1">
                <span begin="00:01.500" end="00:02.100">Hello &amp; </span>
                <span begin="00:02.100" end="00:03.000">world</span>
                <span role="x-bg">(oh yeah)</span>
              </p>
              <p begin="00:07.500" end="00:09.000">Second</p>
            </div>
          </body>
        </tt>"#;
        let out = parse_ttml_json(raw, "en");
        let parsed: serde_json::Value = serde_json::from_str(&out).unwrap();
        let lines = parsed["lines"].as_array().unwrap();
        assert_eq!(lines.len(), 4); // line1, gap at 3000, line2, final gap at 9000
        assert_eq!(lines[0]["t"], 1500);
        assert_eq!(lines[0]["s"], "Hello & world");
        assert_eq!(lines[0]["tr"], "Translated line");
        assert_eq!(lines[0]["w"].as_array().unwrap().len(), 2);
        assert_eq!(lines[1]["t"], 3000);
        assert_eq!(lines[1]["s"], "");
        assert_eq!(lines[2]["t"], 7500);
        assert_eq!(lines[2]["s"], "Second");
        assert_eq!(lines[3]["t"], 9000);
        assert_eq!(lines[3]["s"], "");
    }

    #[test]
    fn parses_convx_richsync_arabic_pipe_tags_and_synthesizes_words() {
        let raw = "[00:31.112]{agent:v2}<00:31.112|00:31.824>خناقاته<00:31.824|00:32.409>بتخلص<00:32.409|00:33.451>بمراضيه\n[00:34.723]<00:34.723|00:34.896>انا<00:34.896|00:35.100>من<00:35.100|00:35.535>اللف\n[00:40.000]Regular line without word tags";
        let parsed = parse_lrc_binary(raw).unwrap();
        assert!(parsed.synced);
        assert_eq!(parsed.lines.len(), 3);
        assert_eq!(parsed.lines[0].text, "خناقاته بتخلص بمراضيه");
        assert!(!parsed.lines[0].text.contains('<'));
        assert!(!parsed.lines[0].text.contains('|'));
        assert_eq!(parsed.lines[0].agent.as_deref(), Some("v2"));
        assert_eq!(parsed.lines[0].words.len(), 3);
        assert_eq!(parsed.lines[0].words[0].t, "خناقاته");
        assert_eq!(parsed.lines[0].words[0].b, 31_112);
        assert_eq!(parsed.lines[0].words[0].e, 31_824);
        // Line 3 had NO word tags — Rust must synthesize word-by-word timings automatically.
        assert_eq!(parsed.lines[2].words.len(), 5);
    }

    #[test]
    fn synthesizes_arabic_and_cjk_words_cleanly() {
        let input = serde_json::json!([
            {"i": 0, "b": 1000, "n": 4000, "s": "مَرْحَبًا بِكُمْ"},
            {"i": 1, "b": 4000, "n": 6000, "s": "夜に駆ける"}
        ])
        .to_string();
        let out = synthesize_words_json(&input);
        let parsed: serde_json::Value = serde_json::from_str(&out).unwrap();
        let arr = parsed.as_array().unwrap();
        assert_eq!(arr.len(), 2);
        let arabic_words = arr[0]["w"].as_array().unwrap();
        assert_eq!(arabic_words.len(), 2);
        assert_eq!(arabic_words[0]["t"], "مَرْحَبًا");
        assert_eq!(arabic_words[1]["t"], "بِكُمْ");
        let cjk_words = arr[1]["w"].as_array().unwrap();
        assert_eq!(cjk_words.len(), 3);
        assert_eq!(cjk_words[0]["t"], "夜に");
        assert_eq!(cjk_words[1]["t"], "駆け");
        assert_eq!(cjk_words[2]["t"], "る");
    }
}
