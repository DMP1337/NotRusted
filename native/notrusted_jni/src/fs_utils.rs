use std::fs;
use std::path::Path;

const LISTDIR_DOCTYPE_OTHER_THAN_MUSIC: i32 = 1;
const LISTDIR_DOCTYPE_MUSIC: i32 = 2;
const LISTDIR_DOCTYPE2_EMOJI: i32 = 3;
const LISTDIR_DOCTYPE2_TEMP: i32 = 4;
const LISTDIR_DOCTYPE2_OTHER: i32 = 5;

fn should_skip_name(name: &str, doc_type: i32) -> bool {
    if doc_type <= 0 {
        return false;
    }
    let lower = name.to_ascii_lowercase();
    let is_music = lower.ends_with(".mp3") || lower.ends_with(".m4a");
    let is_emoji = lower.ends_with(".tgs") || lower.ends_with(".webm");
    let is_temp = lower.ends_with(".tmp") || lower.ends_with(".temp") || lower.ends_with(".preload");

    (is_music && doc_type == LISTDIR_DOCTYPE_OTHER_THAN_MUSIC)
        || (!is_music && doc_type == LISTDIR_DOCTYPE_MUSIC)
        || (is_emoji && doc_type == LISTDIR_DOCTYPE2_OTHER)
        || (!is_emoji && doc_type == LISTDIR_DOCTYPE2_EMOJI)
        || (is_temp && doc_type == LISTDIR_DOCTYPE2_OTHER)
        || (!is_temp && doc_type == LISTDIR_DOCTYPE2_TEMP)
}

fn file_atime_and_mtime(meta: &fs::Metadata) -> (i64, i64) {
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        (meta.atime(), meta.mtime())
    }
    #[cfg(not(unix))]
    {
        use std::time::UNIX_EPOCH;
        let mtime = meta
            .modified()
            .ok()
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_secs() as i64)
            .unwrap_or(0);
        let atime = meta
            .accessed()
            .ok()
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_secs() as i64)
            .unwrap_or(0);
        (atime, mtime)
    }
}

pub fn listdir(path: &Path, mode: i32, doc_type: i32, time_sec: i64, subdirs: bool) -> i64 {
    let mut value = 0i64;
    let Ok(entries) = fs::read_dir(path) else {
        return 0;
    };
    for entry in entries.flatten() {
        let name_os = entry.file_name();
        let name = name_os.to_string_lossy();
        if name.starts_with('.') {
            continue;
        }
        if should_skip_name(&name, doc_type) {
            continue;
        }
        let Ok(file_type) = entry.file_type() else {
            continue;
        };
        if file_type.is_dir() {
            if subdirs {
                value += listdir(&entry.path(), mode, doc_type, time_sec, subdirs);
            }
            continue;
        }
        let Ok(meta) = fs::symlink_metadata(entry.path()) else {
            continue;
        };
        if mode == 0 {
            value += meta.len() as i64;
        } else if mode == 1 {
            let (atime, mtime) = file_atime_and_mtime(&meta);
            let cmp = if atime != 0 { atime } else { mtime };
            if cmp < time_sec {
                let _ = fs::remove_file(entry.path());
            }
        }
    }
    value
}

pub fn get_last_usage_file_time(path: &Path) -> i64 {
    let Ok(meta) = fs::metadata(path) else {
        return 0;
    };
    let (atime, mtime) = file_atime_and_mtime(&meta);
    if atime > 316_000_000 {
        atime
    } else {
        mtime
    }
}

pub fn readlink_path(path: &str) -> Option<String> {
    fs::read_link(path)
        .ok()
        .map(|p| p.to_string_lossy().into_owned())
}

pub fn readlink_fd(fd: i32) -> Option<String> {
    if fd < 0 {
        return None;
    }
    let path = format!("/proc/self/fd/{fd}");
    readlink_path(&path)
}
