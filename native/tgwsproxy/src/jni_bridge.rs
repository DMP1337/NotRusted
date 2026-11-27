use jni::objects::{JClass, JString};
use jni::sys::{jint, jstring};
use jni::JNIEnv;

fn jstring_to_string(env: &mut JNIEnv, s: JString) -> String {
    if s.is_null() {
        return String::new();
    }
    match env.get_string(&s) {
        Ok(js) => js.into(),
        Err(_) => {
            let _ = env.exception_clear();
            String::new()
        }
    }
}

fn string_to_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    match env.new_string(s) {
        Ok(js) => js.into_raw(),
        Err(_) => {
            let _ = env.exception_clear();
            std::ptr::null_mut()
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeStartProxy(
    mut env: JNIEnv,
    _class: JClass,
    host: JString,
    port: jint,
    dc_ips: JString,
    secret: JString,
    verbose: jint,
) -> jint {
    let host = jstring_to_string(&mut env, host);
    let dc_ips = jstring_to_string(&mut env, dc_ips);
    let secret = jstring_to_string(&mut env, secret);
    crate::start_proxy_rs(&host, port as u16, &dc_ips, &secret, verbose != 0) as jint
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeStopProxy(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    crate::stop_proxy_rs() as jint
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeSetPoolSize(
    _env: JNIEnv,
    _class: JClass,
    size: jint,
) {
    crate::set_pool_size_rs(size);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeSetBufferSizeKb(
    _env: JNIEnv,
    _class: JClass,
    kb: jint,
) {
    crate::set_buffer_size_kb_rs(kb);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeSetCfProxyCacheDir(
    mut env: JNIEnv,
    _class: JClass,
    cache_dir: JString,
) {
    let dir = jstring_to_string(&mut env, cache_dir);
    crate::set_cf_proxy_cache_dir_rs(&dir);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeSetCfProxyConfig(
    mut env: JNIEnv,
    _class: JClass,
    enabled: jint,
    priority: jint,
    user_domain: JString,
) {
    let domain = jstring_to_string(&mut env, user_domain);
    crate::set_cf_proxy_config_rs(enabled != 0, priority, &domain);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeSetCfWorkerDomains(
    mut env: JNIEnv,
    _class: JClass,
    domains: JString,
) {
    let raw = jstring_to_string(&mut env, domains);
    crate::set_cf_worker_domains_rs(&raw);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeSetFakeTlsDomain(
    mut env: JNIEnv,
    _class: JClass,
    domain: JString,
) {
    let d = jstring_to_string(&mut env, domain);
    crate::set_fake_tls_domain_rs(&d);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeSetDisableSecure(
    _env: JNIEnv,
    _class: JClass,
    enabled: jint,
) {
    crate::set_disable_secure_rs(enabled != 0);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeSetForceTestDc(
    _env: JNIEnv,
    _class: JClass,
    enabled: jint,
) {
    crate::set_force_test_dc_rs(enabled != 0);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeSetProxyProtocol(
    _env: JNIEnv,
    _class: JClass,
    enabled: jint,
) {
    crate::set_proxy_protocol_rs(enabled != 0);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeSetSecret(
    mut env: JNIEnv,
    _class: JClass,
    secret: JString,
) {
    let s = jstring_to_string(&mut env, secret);
    crate::set_secret_rs(&s);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeGetSecretWithPrefix(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let full = crate::get_secret_with_prefix_rs();
    string_to_jstring(&mut env, &full)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeGetStats(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let stats = crate::config::STATS.summary();
    string_to_jstring(&mut env, &stats)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeGetLogs(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let logs = crate::config::get_logs();
    string_to_jstring(&mut env, &logs)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_proxy_TgWsProxyBridge_nativeClearLogs(
    _env: JNIEnv,
    _class: JClass,
) {
    crate::config::clear_logs();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_nativecore_NotRustedNative_nativeAyuFilterSetRules(
    mut env: JNIEnv,
    _class: JClass,
    global_json: JString,
    chat_entries_json: JString,
) -> jint {
    let g = jstring_to_string(&mut env, global_json);
    let c = jstring_to_string(&mut env, chat_entries_json);
    if crate::ayu_filter_native::set_rules_json(&g, &c) {
        1
    } else {
        0
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_nativecore_NotRustedNative_nativeAyuFilterMatch(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
    dialog_id: jni::sys::jlong,
    filters_enable_in_chats: jni::sys::jboolean,
) -> jint {
    let t = jstring_to_string(&mut env, text);
    crate::ayu_filter_native::match_text(&t, dialog_id, filters_enable_in_chats != 0) as jint
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_nativecore_NotRustedNative_nativeStripReasoning(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
) -> jstring {
    let t = jstring_to_string(&mut env, text);
    let out = crate::reasoning_native::strip_reasoning(&t);
    string_to_jstring(&mut env, &out)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_nativecore_NotRustedNative_nativeScanPluginFile(
    mut env: JNIEnv,
    _class: JClass,
    file_path: JString,
) -> jstring {
    let p = jstring_to_string(&mut env, file_path);
    match crate::capability_scan_native::scan_plugin_file_json(std::path::Path::new(&p)) {
        Some(json) => string_to_jstring(&mut env, &json),
        None => std::ptr::null_mut(),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_nativecore_NotRustedNative_nativeParseLrcJson(
    mut env: JNIEnv,
    _class: JClass,
    lrc_text: JString,
) -> jstring {
    let t = jstring_to_string(&mut env, lrc_text);
    let json = crate::lyrics_native::parse_lrc_to_json(&t);
    string_to_jstring(&mut env, &json)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_nativecore_NotRustedNative_nativeSearchIndexReplace(
    mut env: JNIEnv,
    _class: JClass,
    account: jint,
    media_type: jint,
    entries_tsv: JString,
) -> jint {
    let tsv = jstring_to_string(&mut env, entries_tsv);
    crate::search_index_native::replace_index(account, media_type, &tsv)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_nativecore_NotRustedNative_nativeSearchIndexUpsert(
    mut env: JNIEnv,
    _class: JClass,
    account: jint,
    media_type: jint,
    entries_tsv: JString,
) -> jint {
    let tsv = jstring_to_string(&mut env, entries_tsv);
    crate::search_index_native::upsert_index(account, media_type, &tsv)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_nativecore_NotRustedNative_nativeSearchIndexQuery(
    mut env: JNIEnv,
    _class: JClass,
    account: jint,
    media_type: jint,
    dialog_id: jni::sys::jlong,
    query: JString,
    limit: jint,
) -> jstring {
    let q = jstring_to_string(&mut env, query);
    let res = crate::search_index_native::query_index(
        account,
        media_type,
        dialog_id,
        &q,
        limit.max(1) as usize,
    );
    string_to_jstring(&mut env, &res)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_exteragram_messenger_nativecore_NotRustedNative_nativeSearchMatchText(
    mut env: JNIEnv,
    _class: JClass,
    query: JString,
    title: JString,
    author: JString,
    filename: JString,
) -> jni::sys::jboolean {
    let q = jstring_to_string(&mut env, query);
    let t = jstring_to_string(&mut env, title);
    let a = jstring_to_string(&mut env, author);
    let f = jstring_to_string(&mut env, filename);
    if crate::search_index_native::match_text(&q, &t, &a, &f) {
        1
    } else {
        0
    }
}
