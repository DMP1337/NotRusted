use flate2::read::GzDecoder;
use serde::Serialize;
use std::io::Read;

const MAX_TGS_JSON_BYTES: usize = 4 * 1024 * 1024;

#[derive(Debug, Serialize)]
pub struct NativeLyricLine {
    pub time_ms: u64,
    pub text: String,
}

pub fn parse_lrc_to_json(input: &str) -> String {
    if input.trim().is_empty() {
        return "[]".to_string();
    }

    let mut offset_ms: i64 = 0;
    let mut lines = Vec::new();

    for raw in input.lines() {
        let line = raw.trim();
        if line.is_empty() {
            continue;
        }
        let mut rest = line;
        let mut timestamps = Vec::new();
        while rest.starts_with('[') {
            let Some(close) = rest.find(']') else {
                break;
            };
            let tag = &rest[1..close];
            if let Some(ts) = parse_bracket_ts(tag) {
                timestamps.push(ts);
                rest = &rest[close + 1..];
            } else if timestamps.is_empty() {
                if let Some((k, v)) = tag.split_once(':') {
                    if k.trim().eq_ignore_ascii_case("offset") {
                        if let Ok(off) = v.trim().parse::<i64>() {
                            offset_ms = off;
                        }
                    }
                }
                rest = "";
                break;
            } else {
                break;
            }
        }
        if timestamps.is_empty() {
            continue;
        }
        let text = strip_inline_word_tags(rest.trim());
        for ts in timestamps {
            let adj = (ts as i64).saturating_sub(offset_ms).max(0) as u64;
            lines.push(NativeLyricLine {
                time_ms: adj,
                text: text.clone(),
            });
        }
    }

    lines.sort_by_key(|l| l.time_ms);
    serde_json::to_string(&lines).unwrap_or_else(|_| "[]".to_string())
}

fn parse_bracket_ts(tag: &str) -> Option<u64> {
    let (mm_s, ss_s) = tag.trim().split_once(':')?;
    if mm_s.is_empty() || mm_s.len() > 3 || !mm_s.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let mm: u64 = mm_s.parse().ok()?;
    let (sec_s, frac_s) = if let Some(pair) = ss_s.split_once('.') {
        pair
    } else if let Some(pair) = ss_s.split_once(':') {
        pair
    } else {
        (ss_s, "")
    };
    if sec_s.is_empty() || sec_s.len() > 2 || !sec_s.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let sec: u64 = sec_s.parse().ok()?;
    let frac = if frac_s.is_empty() {
        0
    } else {
        if frac_s.len() > 3 || !frac_s.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        match frac_s.len() {
            1 => frac_s.parse::<u64>().ok()? * 100,
            2 => frac_s.parse::<u64>().ok()? * 10,
            _ => frac_s.parse::<u64>().ok()?,
        }
    };
    Some(
        mm.saturating_mul(60_000)
            .saturating_add(sec.saturating_mul(1_000))
            .saturating_add(frac),
    )
}

fn strip_inline_word_tags(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(open) = rest.find('<') {
        out.push_str(&rest[..open]);
        let after = &rest[open + 1..];
        if let Some(close) = after.find('>') {
            if parse_bracket_ts(&after[..close]).is_some() {
                rest = &after[close + 1..];
                continue;
            }
        }
        out.push('<');
        rest = after;
    }
    out.push_str(rest);
    out.trim().to_string()
}

pub fn decode_tgs_json_safe(bytes: &[u8]) -> Option<String> {
    let dec = GzDecoder::new(bytes);
    let mut limited = dec.take((MAX_TGS_JSON_BYTES + 1) as u64);
    let mut out = Vec::new();
    limited.read_to_end(&mut out).ok()?;
    if out.len() > MAX_TGS_JSON_BYTES {
        return None;
    }
    String::from_utf8(out).ok()
}
