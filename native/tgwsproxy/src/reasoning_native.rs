const OPEN_TAG: &str = "<think>";
const CLOSE_TAG: &str = "</think>";

/// UTF-8 safe case-insensitive `<think>...</think>` stripper matching `ReasoningFilter.java`.
pub fn strip_reasoning(text: &str) -> String {
    if text.is_empty() {
        return String::new();
    }
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    let mut in_reasoning = false;

    while !rest.is_empty() {
        if in_reasoning {
            if let Some(close) = find_ascii_case_insensitive(rest, CLOSE_TAG) {
                rest = &rest[close + CLOSE_TAG.len()..];
                in_reasoning = false;
            } else {
                break;
            }
        } else if let Some(open) = find_ascii_case_insensitive(rest, OPEN_TAG) {
            out.push_str(&rest[..open]);
            rest = &rest[open + OPEN_TAG.len()..];
            in_reasoning = true;
        } else {
            out.push_str(rest);
            break;
        }
    }
    out
}

fn find_ascii_case_insensitive(haystack: &str, needle: &str) -> Option<usize> {
    if haystack.len() < needle.len() {
        return None;
    }
    let hb = haystack.as_bytes();
    let nb = needle.as_bytes();
    for i in 0..=(hb.len() - nb.len()) {
        if haystack.is_char_boundary(i) && hb[i..i + nb.len()].eq_ignore_ascii_case(nb) {
            return Some(i);
        }
    }
    None
}
