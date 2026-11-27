use std::collections::{BTreeMap, BTreeSet};
use std::fs::File;
use std::io::Read;
use std::path::Path;
use zip::ZipArchive;

const MAX_PLUGIN_SCAN_BYTES: usize = 8 * 1024 * 1024;

const MARKERS: &[(&str, &str, &str)] = &[
    // network
    ("import requests", "network", "requests"),
    ("urllib.request", "network", "urllib"),
    ("http.client", "network", "http.client"),
    ("import socket", "network", "socket"),
    ("websocket", "network", "websocket"),
    ("java.net", "network", "java.net"),
    ("HttpURLConnection", "network", "HttpURLConnection"),
    ("OkHttpClient", "network", "okhttp"),
    ("WebView", "network", "WebView"),
    ("DownloadManager", "network", "DownloadManager"),
    ("loadHttpFile", "network", "loadHttpFile"),
    ("setDataSource", "network", "setDataSource"),
    ("send_request(", "network", "send_request"),
    // messages.read
    ("MessagesStorage", "messages.read", "MessagesStorage"),
    ("SQLiteDatabase", "messages.read", "MessagesStorage"),
    ("queryFinalized", "messages.read", "SQLite"),
    ("on_update", "messages.read", "on_update"),
    ("add_request_hook", "messages.read", "request hooks"),
    ("send_request(", "messages.read", "send_request"),
    ("sendRequest(", "messages.read", "sendRequest"),
    ("get_messages", "messages.read", "getMessages"),
    ("getMessages", "messages.read", "getMessages"),
    // messages.send
    ("SendMessagesHelper", "messages.send", "SendMessagesHelper"),
    ("send_message(", "messages.send", "send_message"),
    ("send_text(", "messages.send", "send_text"),
    ("send_photo(", "messages.send", "send_photo"),
    ("send_video(", "messages.send", "send_video"),
    ("send_document(", "messages.send", "send_document"),
    ("send_audio(", "messages.send", "send_audio"),
    ("edit_message(", "messages.send", "edit_message"),
    ("get_send_messages_helper", "messages.send", "SendMessagesHelper"),
    ("prepareSending", "messages.send", "prepareSending"),
    ("sendSticker", "messages.send", "sendSticker"),
    ("editMessage(", "messages.send", "editMessage"),
    ("on_send_message", "messages.send", "on_send_message"),
    ("TL_messages_send", "messages.send", "TL_messages_send"),
    ("TL_messages_edit", "messages.send", "TL_messages_edit"),
    ("TL_messages_delete", "messages.send", "TL_messages_delete"),
    ("ConnectionsManager", "messages.send", "ConnectionsManager"),
    // files
    ("java.io.File", "files", "java.io.File"),
    ("FileOutputStream", "files", "FileOutputStream"),
    ("ContentResolver", "files", "ContentResolver"),
    ("MediaStore", "files", "MediaStore"),
    ("import shutil", "files", "shutil"),
    ("os.remove", "files", "os.remove"),
    ("os.listdir", "files", "os.listdir"),
    ("sqlite3", "files", "sqlite3"),
    ("get_files_dir", "files", "get_files_dir"),
    ("get_cache_dir", "files", "get_cache_dir"),
    ("getFilesDir", "files", "getFilesDir"),
    ("getCacheDir", "files", "getCacheDir"),
    // intents
    ("startActivity", "intents", "startActivity"),
    ("android.content.Intent", "intents", "Intent"),
    ("register_intent_handler", "intents", "intent hooks"),
    // settings
    ("NekoConfig", "settings", "app config"),
    ("NaConfig", "settings", "app config"),
    ("ExteraConfig", "settings", "app config"),
    ("PluginsController", "settings", "PluginsController"),
    // hooks
    ("MethodHook", "hooks", "Xposed"),
    ("hook_method", "hooks", "Xposed"),
    ("hook_all_methods", "hooks", "Xposed"),
    ("hook_all_constructors", "hooks", "Xposed"),
    ("XposedBridge", "hooks", "Xposed"),
    ("InMemoryDexClassLoader", "hooks", "DexClassLoader"),
    ("DexClassLoader", "hooks", "DexClassLoader"),
    ("generate_proxy_class", "hooks", "class proxy"),
    ("java_subclass", "hooks", "class proxy"),
    ("joverride", "hooks", "class proxy"),
    ("allocate_instance", "hooks", "class proxy"),
    // native
    ("import ctypes", "native", "ctypes"),
    ("ctypes.CDLL", "native", "ctypes"),
    ("CDLL(", "native", "ctypes"),
    ("loadLibrary", "native", "loadLibrary"),
    (".so\"", "native", "native library"),
    (".so'", "native", "native library"),
    // obfuscation
    ("exec(base64", "obfuscation", "base64 exec"),
    ("marshal.loads", "obfuscation", "marshal"),
    ("zlib.decompress", "obfuscation", "zlib"),
    // dex
    ("__DEX_BEGIN__", "dex", "embedded DEX"),
    ("InMemoryDexClassLoader", "dex", "InMemoryDexClassLoader"),
    ("DexClassLoader", "dex", "DexClassLoader"),
];

pub fn scan_source_text(source: &str) -> BTreeMap<String, Vec<String>> {
    let mut map: BTreeMap<String, BTreeSet<String>> = BTreeMap::new();
    for &(needle, perm, label) in MARKERS {
        if source.contains(needle) {
            map.entry(perm.to_string())
                .or_default()
                .insert(label.to_string());
        }
    }
    map.into_iter()
        .map(|(k, v)| (k, v.into_iter().collect()))
        .collect()
}

pub fn scan_plugin_file_json(path: &Path) -> Option<String> {
    let mut f = File::open(path).ok()?;
    let mut buf = Vec::new();
    f.by_ref()
        .take((MAX_PLUGIN_SCAN_BYTES + 1) as u64)
        .read_to_end(&mut buf)
        .ok()?;
    if buf.len() > MAX_PLUGIN_SCAN_BYTES {
        return None;
    }

    let mut combined = String::new();
    if buf.starts_with(b"PK\x03\x04") {
        let mut archive = ZipArchive::new(std::io::Cursor::new(&buf)).ok()?;
        let mut total = 0usize;
        for i in 0..archive.len().min(256) {
            let entry = archive.by_index(i).ok()?;
            let name = entry.name().to_string();
            if entry.is_dir() || entry.is_symlink() || name.contains("..") {
                continue;
            }
            if !(name.ends_with(".py") || name.ends_with(".plugin") || name.ends_with(".elyx")) {
                continue;
            }
            let mut part = Vec::new();
            entry
                .take((2 * 1024 * 1024 + 1) as u64)
                .read_to_end(&mut part)
                .ok()?;
            total += part.len();
            if total > MAX_PLUGIN_SCAN_BYTES {
                break;
            }
            combined.push_str(&String::from_utf8_lossy(&part));
            combined.push('\n');
        }
    } else {
        combined = String::from_utf8_lossy(&buf).into_owned();
    }

    let result = scan_source_text(&combined);
    serde_json::to_string(&result).ok()
}
