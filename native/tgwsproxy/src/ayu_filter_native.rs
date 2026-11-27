use once_cell::sync::Lazy;
use parking_lot::RwLock;
use regex::{Regex, RegexBuilder, RegexSet, RegexSetBuilder};
use serde::Deserialize;
use std::collections::HashMap;

fn deserialize_null_default<'de, D, T>(deserializer: D) -> Result<T, D::Error>
where
    T: Default + serde::Deserialize<'de>,
    D: serde::Deserializer<'de>,
{
    let opt = Option::deserialize(deserializer)?;
    Ok(opt.unwrap_or_default())
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RawFilterRule {
    #[serde(default, deserialize_with = "deserialize_null_default")]
    regex: String,
    #[serde(default)]
    case_insensitive: bool,
    #[serde(default)]
    reversed: bool,
    #[serde(default = "default_true")]
    enabled: bool,
}

fn default_true() -> bool {
    true
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RawChatEntry {
    dialog_id: i64,
    #[serde(default, deserialize_with = "deserialize_null_default")]
    filters: Vec<RawFilterRule>,
}

#[derive(Debug, Default)]
struct CompiledScope {
    normal_set: Option<RegexSet>,
    reversed_rules: Vec<Regex>,
    has_unsupported: bool,
}

impl CompiledScope {
    fn compile(rules: &[RawFilterRule]) -> Self {
        let mut normal_patterns = Vec::new();
        let mut reversed_rules = Vec::new();
        let mut has_unsupported = false;

        for rule in rules {
            if !rule.enabled || rule.regex.is_empty() {
                continue;
            }
            // Match Java Pattern.MULTILINE semantics
            let pat = if rule.case_insensitive {
                format!("(?mi){}", rule.regex)
            } else {
                format!("(?m){}", rule.regex)
            };

            if rule.reversed {
                match RegexBuilder::new(&rule.regex)
                    .multi_line(true)
                    .case_insensitive(rule.case_insensitive)
                    .build()
                {
                    Ok(re) => reversed_rules.push(re),
                    Err(_) => has_unsupported = true,
                }
            } else {
                // Validate individually so one unsupported PCRE pattern doesn't break the RegexSet
                if Regex::new(&pat).is_ok() {
                    normal_patterns.push(pat);
                } else {
                    has_unsupported = true;
                }
            }
        }

        let normal_set = if normal_patterns.is_empty() {
            None
        } else {
            match RegexSetBuilder::new(&normal_patterns).build() {
                Ok(set) => Some(set),
                Err(_) => {
                    has_unsupported = true;
                    None
                }
            }
        };

        Self {
            normal_set,
            reversed_rules,
            has_unsupported,
        }
    }

    /// Returns `Some(true)` if matched, `Some(false)` if definitely not matched,
    /// or `None` if unsupported syntax requires Java `Pattern` fallback.
    fn matches(&self, text: &str) -> Option<bool> {
        if let Some(set) = &self.normal_set {
            if set.is_match(text) {
                return Some(true);
            }
        }
        for re in &self.reversed_rules {
            if !re.is_match(text) {
                return Some(true);
            }
        }
        if self.has_unsupported {
            None
        } else {
            Some(false)
        }
    }
}

#[derive(Debug, Default)]
struct FilterStore {
    global: CompiledScope,
    per_chat: HashMap<i64, CompiledScope>,
}

static FILTER_STORE: Lazy<RwLock<FilterStore>> = Lazy::new(|| RwLock::new(FilterStore::default()));

pub fn set_rules_json(global_json: &str, chat_entries_json: &str) -> bool {
    let global_trimmed = global_json.trim();
    let global_rules: Vec<RawFilterRule> = if global_trimmed.is_empty() || global_trimmed == "null" {
        Vec::new()
    } else {
        match serde_json::from_str(global_trimmed) {
            Ok(v) => v,
            Err(_) => return false,
        }
    };
    let chat_trimmed = chat_entries_json.trim();
    let chat_entries: Vec<RawChatEntry> = if chat_trimmed.is_empty() || chat_trimmed == "null" {
        Vec::new()
    } else {
        match serde_json::from_str(chat_trimmed) {
            Ok(v) => v,
            Err(_) => return false,
        }
    };

    let global = CompiledScope::compile(&global_rules);
    let mut per_chat = HashMap::with_capacity(chat_entries.len());
    for entry in chat_entries {
        per_chat.insert(entry.dialog_id, CompiledScope::compile(&entry.filters));
    }

    let mut guard = FILTER_STORE.write();
    guard.global = global;
    guard.per_chat = per_chat;
    true
}

/// Returns:
/// - `1`: filtered
/// - `0`: not filtered
/// - `-1`: unsupported PCRE syntax present, fall back to Java `Pattern`
pub fn match_text(text: &str, dialog_id: i64, filters_enable_in_chats: bool) -> i32 {
    let guard = FILTER_STORE.read();

    if let Some(scope) = guard.per_chat.get(&dialog_id) {
        match scope.matches(text) {
            Some(true) => return 1,
            Some(false) => {}
            None => return -1,
        }
    }

    let is_private_dialog = dialog_id > 0;
    if is_private_dialog && !filters_enable_in_chats {
        return 0;
    }

    match guard.global.matches(text) {
        Some(true) => 1,
        Some(false) => 0,
        None => -1,
    }
}
