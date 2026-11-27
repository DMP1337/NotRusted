use std::collections::HashMap;
use std::sync::{OnceLock, RwLock};

#[derive(Debug, Clone)]
struct IndexEntry {
    dialog_id: i64,
    msg_id: i32,
    date: i32,
    blob_lower: String,
    blob_translit: String,
}

#[derive(Debug, Default)]
struct IndexBucket {
    entries: Vec<IndexEntry>,
    pos_by_key: HashMap<(i64, i32), usize>,
}

static INDEX_STORE: OnceLock<RwLock<HashMap<(i32, i32), IndexBucket>>> = OnceLock::new();

fn store() -> &'static RwLock<HashMap<(i32, i32), IndexBucket>> {
    INDEX_STORE.get_or_init(|| RwLock::new(HashMap::new()))
}

fn normalize_lower(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        for lc in ch.to_lowercase() {
            if lc == 'ё' {
                out.push('е');
            } else {
                out.push(lc);
            }
        }
    }
    out
}

pub fn translit_ru_lat(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        for lc in ch.to_lowercase() {
            match lc {
                'а' => out.push('a'),
                'б' => out.push('b'),
                'в' => out.push('v'),
                'г' => out.push('g'),
                'д' => out.push('d'),
                'е' | 'ё' | 'э' => out.push('e'),
                'ж' => out.push_str("zh"),
                'з' => out.push('z'),
                'и' => out.push('i'),
                'й' | 'ы' => out.push('y'),
                'к' => out.push('k'),
                'л' => out.push('l'),
                'м' => out.push('m'),
                'н' => out.push('n'),
                'о' => out.push('o'),
                'п' => out.push('p'),
                'р' => out.push('r'),
                'с' => out.push('s'),
                'т' => out.push('t'),
                'у' => out.push('u'),
                'ф' => out.push('f'),
                'х' => out.push('h'),
                'ц' => out.push_str("ts"),
                'ч' => out.push_str("ch"),
                'ш' => out.push_str("sh"),
                'щ' => out.push_str("sch"),
                'ъ' | 'ь' => {}
                'ю' => out.push_str("yu"),
                'я' => out.push_str("ya"),
                _ => out.push(lc),
            }
        }
    }
    out
}

fn parse_entry_line(line: &str) -> Option<IndexEntry> {
    let mut parts = line.splitn(4, '\t');
    let dialog_id: i64 = parts.next()?.trim().parse().ok()?;
    let msg_id: i32 = parts.next()?.trim().parse().ok()?;
    let date: i32 = parts.next()?.trim().parse().ok()?;
    let raw_text = parts.next()?.trim();
    if raw_text.is_empty() {
        return None;
    }
    let blob_lower = normalize_lower(raw_text);
    let blob_translit = translit_ru_lat(&blob_lower);
    Some(IndexEntry {
        dialog_id,
        msg_id,
        date,
        blob_lower,
        blob_translit,
    })
}

pub fn replace_index(account: i32, media_type: i32, entries_tsv: &str) -> i32 {
    let mut bucket = IndexBucket::default();
    for line in entries_tsv.lines() {
        if line.is_empty() {
            continue;
        }
        if let Some(entry) = parse_entry_line(line) {
            let key = (entry.dialog_id, entry.msg_id);
            if let Some(&idx) = bucket.pos_by_key.get(&key) {
                bucket.entries[idx] = entry;
            } else {
                let idx = bucket.entries.len();
                bucket.pos_by_key.insert(key, idx);
                bucket.entries.push(entry);
            }
        }
    }
    let count = bucket.entries.len() as i32;
    if let Ok(mut guard) = store().write() {
        guard.insert((account, media_type), bucket);
    }
    count
}

pub fn upsert_index(account: i32, media_type: i32, entries_tsv: &str) -> i32 {
    let Ok(mut guard) = store().write() else {
        return 0;
    };
    let bucket = guard.entry((account, media_type)).or_default();
    let mut touched = 0i32;
    for line in entries_tsv.lines() {
        if line.is_empty() {
            continue;
        }
        if let Some(entry) = parse_entry_line(line) {
            let key = (entry.dialog_id, entry.msg_id);
            if let Some(&idx) = bucket.pos_by_key.get(&key) {
                bucket.entries[idx] = entry;
            } else {
                let idx = bucket.entries.len();
                bucket.pos_by_key.insert(key, idx);
                bucket.entries.push(entry);
            }
            touched += 1;
        }
    }
    touched
}

fn score_token(blob_lower: &str, blob_translit: &str, tok: &str, tok_tr: &str) -> Option<i32> {
    if blob_lower.contains(tok) {
        if blob_lower.starts_with(tok) {
            return Some(100);
        }
        let mut word_pat = String::with_capacity(tok.len() + 1);
        word_pat.push(' ');
        word_pat.push_str(tok);
        if blob_lower.contains(&word_pat) {
            return Some(50);
        }
        return Some(10);
    }
    if !tok_tr.is_empty() && blob_translit.contains(tok_tr) {
        if blob_translit.starts_with(tok_tr) {
            return Some(90);
        }
        let mut word_pat = String::with_capacity(tok_tr.len() + 1);
        word_pat.push(' ');
        word_pat.push_str(tok_tr);
        if blob_translit.contains(&word_pat) {
            return Some(45);
        }
        return Some(8);
    }
    None
}

pub fn query_index(
    account: i32,
    media_type: i32,
    dialog_id: i64,
    query: &str,
    limit: usize,
) -> String {
    let norm_q = normalize_lower(query.trim());
    if norm_q.is_empty() {
        return String::new();
    }
    let tokens: Vec<(String, String)> = norm_q
        .split_whitespace()
        .filter(|t| !t.is_empty())
        .map(|t| (t.to_string(), translit_ru_lat(t)))
        .collect();
    if tokens.is_empty() {
        return String::new();
    }

    let clamped_limit = limit.clamp(1, 200);
    let Ok(guard) = store().read() else {
        return String::new();
    };
    let Some(bucket) = guard.get(&(account, media_type)) else {
        return String::new();
    };

    let mut matches: Vec<(i32, i32, i32, i64)> = Vec::new();
    for entry in &bucket.entries {
        if dialog_id != 0 && entry.dialog_id != dialog_id {
            continue;
        }
        let mut total_score = 0i32;
        let mut all_ok = true;
        for (tok, tok_tr) in &tokens {
            if let Some(s) = score_token(&entry.blob_lower, &entry.blob_translit, tok, tok_tr) {
                total_score += s;
            } else {
                all_ok = false;
                break;
            }
        }
        if all_ok {
            matches.push((total_score, entry.date, entry.msg_id, entry.dialog_id));
        }
    }

    matches.sort_unstable_by(|a, b| {
        b.0.cmp(&a.0)
            .then_with(|| b.1.cmp(&a.1))
            .then_with(|| b.2.cmp(&a.2))
    });

    let mut out = String::new();
    for (_, _, msg_id, did) in matches.into_iter().take(clamped_limit) {
        if !out.is_empty() {
            out.push('\n');
        }
        use std::fmt::Write;
        let _ = write!(&mut out, "{did}:{msg_id}");
    }
    out
}

pub fn match_text(query: &str, title: &str, author: &str, filename: &str) -> bool {
    let norm_q = normalize_lower(query.trim());
    if norm_q.is_empty() {
        return true;
    }
    let combined = format!("{title} {author} {filename}");
    let blob_lower = normalize_lower(&combined);
    let blob_translit = translit_ru_lat(&blob_lower);
    for tok in norm_q.split_whitespace() {
        if tok.is_empty() {
            continue;
        }
        let tok_tr = translit_ru_lat(tok);
        if score_token(&blob_lower, &blob_translit, tok, &tok_tr).is_none() {
            return false;
        }
    }
    true
}
