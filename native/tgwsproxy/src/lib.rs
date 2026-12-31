pub mod ayu_filter_native;
pub mod balancer;
pub mod capability_scan_native;
pub mod cfproxy;
pub mod config;
pub mod crypto;
pub mod desync;
pub mod faketls;
pub mod jni_bridge;
pub mod lyrics_native;
pub mod proxy;
pub mod reasoning_native;
pub mod search_index_native;
pub mod ws;

use config::*;
use once_cell::sync::OnceCell;
use parking_lot::Mutex;
use proxy::{parse_cidr_pool, run_proxy, ProxyPools};
use std::collections::HashMap;
use std::ffi::{CStr, CString};
use std::os::raw::{c_char, c_int};
use std::sync::atomic::Ordering;
use std::sync::Arc;
use tokio::runtime::Runtime;
use tokio_util::sync::CancellationToken;

// Глобальный рантайм — никогда не дропается
static RUNTIME: OnceCell<Runtime> = OnceCell::new();

struct ProxyState {
    pools: Arc<ProxyPools>,
    handle: tokio::task::JoinHandle<()>,
    cancel_tasks: CancellationToken,
}

static STATE: OnceCell<Mutex<Option<ProxyState>>> = OnceCell::new();

fn state_cell() -> &'static Mutex<Option<ProxyState>> {
    STATE.get_or_init(|| Mutex::new(None))
}

fn runtime() -> &'static Runtime {
    RUNTIME.get_or_init(|| {
        // Многопоточный рантайм, кол-во воркеров адекватно мобиле
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(4)
            .thread_name("tgwsproxy-rt")
            .enable_all()
            .build()
            .expect("failed to build global tokio runtime")
    })
}

fn cstr_to_string(p: *const c_char) -> String {
    if p.is_null() {
        return String::new();
    }
    unsafe { CStr::from_ptr(p).to_string_lossy().into_owned() }
}

// ---------------------------------------------------------------------------
// Shared Rust helpers (used by both C-ABI and JNI bridge)
// ---------------------------------------------------------------------------

pub(crate) fn start_proxy_rs(
    host: &str,
    port: u16,
    dc_ips: &str,
    secret: &str,
    is_verbose: bool,
) -> i32 {
    let cell = state_cell();
    let mut guard = cell.lock();

    if guard.is_some() {
        return -1;
    }

    init_logging(is_verbose);
    cfproxy::clear_cfproxy_429_cooldowns();

    if secret.len() == 32 && hex::decode(secret).is_ok() {
        *PROXY_SECRET.write() = secret.to_string();
    }

    cfproxy::init_cfproxy_domains();

    let dc_opt_map: HashMap<i32, String> = parse_cidr_pool(dc_ips);

    let rt = runtime();
    let cancel_tasks = CancellationToken::new();
    let pools = Arc::new(ProxyPools::new(cancel_tasks.clone()));

    // Канал готовности: ждём успешного bind перед возвратом
    let (tx, rx) = std::sync::mpsc::channel::<Result<(), String>>();

    let pools_task = pools.clone();
    let host_task = host.to_string();
    let map_task = dc_opt_map;
    let cancel_root = cancel_tasks.clone();

    let handle = rt.spawn(async move {
        // Предварительный bind для сигнала готовности
        let addr = format!("{}:{}", host_task, port);
        match tokio::net::TcpListener::bind(&addr).await {
            Ok(listener) => {
                let _ = tx.send(Ok(()));
                if let Err(e) =
                    run_proxy(pools_task, host_task, port, map_task, cancel_root, listener).await
                {
                    lerror!("listen on {}: {}", addr, e);
                }
            }
            Err(e) => {
                let _ = tx.send(Err(format!("listen on {}: {}", addr, e)));
            }
        }
    });

    // Ждём результат bind
    match rx.recv() {
        Ok(Ok(())) => {}
        Ok(Err(_)) | Err(_) => {
            handle.abort();
            return -3;
        }
    }

    *guard = Some(ProxyState {
        pools,
        handle,
        cancel_tasks,
    });

    0
}

pub(crate) fn stop_proxy_rs() -> i32 {
    let cell = state_cell();
    let mut guard = cell.lock();

    let state = match guard.take() {
        Some(s) => s,
        None => return -1,
    };

    // graceful shutdown — НЕ дропаем рантайм
    linfo!("StopProxy: cancelling all tasks");
    state.cancel_tasks.cancel();

    let rt = runtime();
    let pools = state.pools.clone();
    let handle = state.handle;
    rt.block_on(async move {
        linfo!("StopProxy: waiting for proxy tasks to finish (max 2s)");
        let _ = tokio::time::timeout(std::time::Duration::from_secs(2), handle).await;
        linfo!("StopProxy: closing pool connections");
        pools.close_all().await;
        pools.reset().await;
        linfo!("StopProxy: done");
    });

    STATS.reset();
    WS_BLACKLIST.write().clear();
    DC_FAIL_UNTIL.write().clear();
    IP_FAIL_UNTIL.write().clear();
    cfproxy::clear_cfproxy_429_cooldowns();
    proxy::set_ws_pool_fronting_first(true);

    linfo!("StopProxy: exit");
    0
}

pub(crate) fn set_pool_size_rs(size: i32) {
    // Оригинал: pool_size = max(0, N); 0 отключает преконнект пула.
    let n = size.clamp(0, 16);
    POOL_SIZE.store(n, Ordering::Relaxed);
}

pub(crate) fn set_buffer_size_kb_rs(kb: i32) {
    // proxy --buf-kb: размер SO_RCVBUF/SO_SNDBUF, минимум 4KB.
    let n = kb.clamp(4, 4096);
    BUFFER_SIZE.store(n * 1024, Ordering::Relaxed);
    RECV_BUF.store(n * 1024, Ordering::Relaxed);
    SEND_BUF.store(n * 1024, Ordering::Relaxed);
}

pub(crate) fn set_cf_proxy_cache_dir_rs(dir: &str) {
    CFPROXY.write().cache_dir = dir.trim().to_string();
}

pub(crate) fn set_cf_proxy_config_rs(enabled: bool, _priority: i32, user_domain: &str) {
    CFPROXY_ENABLED.store(enabled, Ordering::Relaxed);
    // Поддержка нескольких доменов как --cfproxy-domain (repeatable).
    let list = coerce_domain_list_str(user_domain);
    let mut cfg = CFPROXY.write();
    cfg.user_domain = user_domain.trim().to_string();
    if !list.is_empty() {
        cfg.domains = list;
        cfg.active = cfg.domains[0].clone();
        crate::balancer::BALANCER
            .write()
            .update_domains_list(&cfg.domains);
    }
}

pub(crate) fn set_cf_worker_domains_rs(raw: &str) {
    *CF_WORKER_DOMAINS.write() = coerce_domain_list_str(raw);
}

pub(crate) fn set_fake_tls_domain_rs(domain: &str) {
    *FAKE_TLS_DOMAIN.write() = domain.trim().to_string();
}

pub(crate) fn set_disable_secure_rs(enabled: bool) {
    // --no-secure: порт 80 для CF proxy/worker.
    DISABLE_SECURE.store(enabled, Ordering::Relaxed);
}

pub(crate) fn set_force_test_dc_rs(enabled: bool) {
    // --force-test-dc: весь трафик на тестовые DC.
    FORCE_TEST_DC.store(enabled, Ordering::Relaxed);
}

pub(crate) fn set_proxy_protocol_rs(enabled: bool) {
    // --proxy-protocol: принимать PROXY protocol v1.
    PROXY_PROTOCOL.store(enabled, Ordering::Relaxed);
}

pub(crate) fn set_secret_rs(secret: &str) {
    if secret.len() != 32 || hex::decode(secret).is_err() {
        return;
    }
    *PROXY_SECRET.write() = secret.to_string();
}

pub(crate) fn get_secret_with_prefix_rs() -> String {
    // ee-secret при включённом FakeTLS: ee{secret}{domain_hex} — как в оригинале.
    let sec = PROXY_SECRET.read().clone();
    let ftls = FAKE_TLS_DOMAIN.read().clone();
    if ftls.is_empty() {
        format!("dd{}", sec)
    } else {
        format!(
            "ee{}{}",
            sec,
            ftls.as_bytes()
                .iter()
                .map(|b| format!("{:02x}", b))
                .collect::<String>()
        )
    }
}

// ---------------------------------------------------------------------------
// C-ABI Exports
// ---------------------------------------------------------------------------

/// # Safety
/// Указатели должны быть валидными C-строками (или null).
#[unsafe(no_mangle)]
pub unsafe extern "C" fn StartProxy(
    c_host: *const c_char,
    port: c_int,
    c_dc_ips: *const c_char,
    c_secret: *const c_char,
    verbose: c_int,
) -> c_int {
    let host = cstr_to_string(c_host);
    let dc_ips_str = cstr_to_string(c_dc_ips);
    let secret_str = cstr_to_string(c_secret);
    start_proxy_rs(&host, port as u16, &dc_ips_str, &secret_str, verbose != 0) as c_int
}

#[unsafe(no_mangle)]
pub extern "C" fn StopProxy() -> c_int {
    stop_proxy_rs() as c_int
}

#[unsafe(no_mangle)]
pub extern "C" fn SetPoolSize(size: c_int) {
    set_pool_size_rs(size);
}

#[unsafe(no_mangle)]
pub extern "C" fn SetBufferSizeKb(kb: c_int) {
    set_buffer_size_kb_rs(kb);
}

/// # Safety
/// `c_cache_dir` — валидная C-строка или null.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn SetCfProxyCacheDir(c_cache_dir: *const c_char) {
    let dir = cstr_to_string(c_cache_dir);
    set_cf_proxy_cache_dir_rs(&dir);
}

/// # Safety
/// `c_user_domain` — валидная C-строка или null (можно списком через , ; пробел).
#[unsafe(no_mangle)]
pub unsafe extern "C" fn SetCfProxyConfig(
    enabled: c_int,
    priority: c_int,
    c_user_domain: *const c_char,
) {
    let user_domain = cstr_to_string(c_user_domain);
    set_cf_proxy_config_rs(enabled != 0, priority, &user_domain);
}

/// # Safety
/// `c_domains` — валидная C-строка или null (--cfproxy-worker-domain, repeatable).
#[unsafe(no_mangle)]
pub unsafe extern "C" fn SetCfWorkerDomains(c_domains: *const c_char) {
    let raw = cstr_to_string(c_domains);
    set_cf_worker_domains_rs(&raw);
}

/// # Safety
/// `c_domain` — валидная C-строка или null (--fake-tls-domain, ee-secret).
#[unsafe(no_mangle)]
pub unsafe extern "C" fn SetFakeTlsDomain(c_domain: *const c_char) {
    let d = cstr_to_string(c_domain);
    set_fake_tls_domain_rs(&d);
}

#[unsafe(no_mangle)]
pub extern "C" fn SetDisableSecure(v: c_int) {
    set_disable_secure_rs(v != 0);
}

#[unsafe(no_mangle)]
pub extern "C" fn SetForceTestDc(v: c_int) {
    set_force_test_dc_rs(v != 0);
}

#[unsafe(no_mangle)]
pub extern "C" fn SetProxyProtocol(v: c_int) {
    set_proxy_protocol_rs(v != 0);
}

/// # Safety
/// `c_secret` — валидная C-строка или null.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn SetSecret(c_secret: *const c_char) {
    let s = cstr_to_string(c_secret);
    set_secret_rs(&s);
}

#[unsafe(no_mangle)]
pub extern "C" fn GetStats() -> *mut c_char {
    let s = STATS.summary();
    CString::new(s).unwrap_or_default().into_raw()
}

#[unsafe(no_mangle)]
pub extern "C" fn GetSecretWithPrefix() -> *mut c_char {
    let full = get_secret_with_prefix_rs();
    CString::new(full).unwrap_or_default().into_raw()
}

#[unsafe(no_mangle)]
pub extern "C" fn GetLogs() -> *mut c_char {
    let logs = config::get_logs();
    CString::new(logs).unwrap_or_default().into_raw()
}

#[unsafe(no_mangle)]
pub extern "C" fn ClearLogs() {
    config::clear_logs();
}

/// # Safety
/// `p` должен быть указателем, ранее возвращённым из этой библиотеки.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn FreeString(p: *mut c_char) {
    if p.is_null() {
        return;
    }
    unsafe {
        let _ = CString::from_raw(p);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;

    fn pick_free_port() -> c_int {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind ephemeral port");
        listener.local_addr().unwrap().port() as c_int
    }

    fn take_c_string(ptr: *mut c_char) -> String {
        assert!(!ptr.is_null(), "returned C string pointer was null");
        let s = unsafe { CStr::from_ptr(ptr).to_string_lossy().into_owned() };
        unsafe { FreeString(ptr) };
        s
    }

    #[test]
    fn test_start_stop_lifecycle_and_duplicate_start() {
        let _ = StopProxy();
        SetPoolSize(0);

        let host = CString::new("127.0.0.1").unwrap();
        let dc_ips = CString::new("").unwrap();
        let secret = CString::new("0123456789abcdef0123456789abcdef").unwrap();
        let port = pick_free_port();

        unsafe {
            assert_eq!(
                StartProxy(host.as_ptr(), port, dc_ips.as_ptr(), secret.as_ptr(), 0),
                0
            );
            assert_eq!(
                StartProxy(host.as_ptr(), port, dc_ips.as_ptr(), secret.as_ptr(), 0),
                -1
            );
        }
        assert_eq!(StopProxy(), 0);
        assert_eq!(StopProxy(), -1);

        let port2 = pick_free_port();
        unsafe {
            assert_eq!(
                StartProxy(host.as_ptr(), port2, dc_ips.as_ptr(), secret.as_ptr(), 0),
                0
            );
        }
        assert_eq!(StopProxy(), 0);
    }

    #[test]
    fn test_bind_collision_returns_minus_3() {
        let _ = StopProxy();
        SetPoolSize(0);

        let occupied = TcpListener::bind("127.0.0.1:0").expect("bind occupied port");
        let occupied_port = occupied.local_addr().unwrap().port() as c_int;

        let host = CString::new("127.0.0.1").unwrap();
        let dc_ips = CString::new("").unwrap();
        let secret = CString::new("0123456789abcdef0123456789abcdef").unwrap();

        unsafe {
            assert_eq!(
                StartProxy(
                    host.as_ptr(),
                    occupied_port,
                    dc_ips.as_ptr(),
                    secret.as_ptr(),
                    0
                ),
                -3
            );
        }

        // State must remain clean after bind failure so a valid start succeeds.
        let free_port = pick_free_port();
        unsafe {
            assert_eq!(
                StartProxy(host.as_ptr(), free_port, dc_ips.as_ptr(), secret.as_ptr(), 0),
                0
            );
        }
        assert_eq!(StopProxy(), 0);
        drop(occupied);
    }

    #[test]
    fn test_secret_prefix_dd_and_ee() {
        let raw_secret = "abcdef0123456789abcdef0123456789";
        let c_secret = CString::new(raw_secret).unwrap();
        let empty_domain = CString::new("").unwrap();
        let tls_domain = CString::new("example.com").unwrap();

        unsafe {
            SetSecret(c_secret.as_ptr());
            SetFakeTlsDomain(empty_domain.as_ptr());
        }
        let dd = take_c_string(GetSecretWithPrefix());
        assert_eq!(dd, format!("dd{}", raw_secret));

        unsafe {
            SetFakeTlsDomain(tls_domain.as_ptr());
        }
        let ee = take_c_string(GetSecretWithPrefix());
        assert_eq!(
            ee,
            format!("ee{}6578616d706c652e636f6d", raw_secret)
        );

        unsafe {
            SetFakeTlsDomain(empty_domain.as_ptr());
        }
    }

    #[test]
    fn test_pool_and_buffer_clamping() {
        SetPoolSize(-5);
        assert_eq!(POOL_SIZE.load(Ordering::Relaxed), 0);

        SetPoolSize(99);
        assert_eq!(POOL_SIZE.load(Ordering::Relaxed), 16);

        SetBufferSizeKb(1);
        assert_eq!(BUFFER_SIZE.load(Ordering::Relaxed), 4 * 1024);
        assert_eq!(RECV_BUF.load(Ordering::Relaxed), 4 * 1024);
        assert_eq!(SEND_BUF.load(Ordering::Relaxed), 4 * 1024);

        SetBufferSizeKb(99999);
        assert_eq!(BUFFER_SIZE.load(Ordering::Relaxed), 4096 * 1024);
        assert_eq!(RECV_BUF.load(Ordering::Relaxed), 4096 * 1024);
        assert_eq!(SEND_BUF.load(Ordering::Relaxed), 4096 * 1024);
    }

    #[test]
    fn test_log_ring_buffer_capture_and_clear() {
        ClearLogs();
        assert_eq!(take_c_string(GetLogs()), "");

        for i in 0..550 {
            config::push_log("INFO", &format!("ring-entry-{}", i));
        }

        let captured = take_c_string(GetLogs());
        let lines: Vec<&str> = captured.lines().collect();
        assert_eq!(lines.len(), 500);
        assert!(!lines[0].contains("ring-entry-0"));
        assert!(lines[0].contains("ring-entry-50"));
        assert!(lines[499].contains("ring-entry-549"));

        linfo!("macro-captured-line");
        let after_macro = take_c_string(GetLogs());
        let after_lines: Vec<&str> = after_macro.lines().collect();
        assert_eq!(after_lines.len(), 500);
        assert!(after_lines[499].contains("macro-captured-line"));

        ClearLogs();
        assert_eq!(take_c_string(GetLogs()), "");
    }

    #[test]
    fn test_ayu_filter_native_regex_set_reversed_and_fallback() {
        let global = r#"[
            {"regex":"casino|bet\\d+","caseInsensitive":true,"reversed":false,"enabled":true},
            {"regex":"disabled","caseInsensitive":false,"reversed":false,"enabled":false}
        ]"#;
        let per_chat = r#"[
            {"dialogId":-200,"filters":[{"regex":"important","caseInsensitive":true,"reversed":true,"enabled":true}]},
            {"dialogId":-300,"filters":[{"regex":"foo(?=bar)","caseInsensitive":false,"reversed":false,"enabled":true}]}
        ]"#;
        assert!(ayu_filter_native::set_rules_json(global, per_chat));
        assert_eq!(ayu_filter_native::match_text("Mega CASINO", -100, true), 1);
        assert_eq!(ayu_filter_native::match_text("Mega CASINO", 100, false), 0);
        assert_eq!(ayu_filter_native::match_text("disabled", -100, true), 0);
        // Reversed rule on -200
        assert_eq!(ayu_filter_native::match_text("random", -200, true), 1);
        assert_eq!(ayu_filter_native::match_text("Important note", -200, true), 0);
        // PCRE lookahead falls back to Java (-1)
        assert_eq!(ayu_filter_native::match_text("nothing", -300, true), -1);
    }

    #[test]
    fn test_reasoning_native_and_lyrics_and_capability_scan() {
        assert_eq!(
            reasoning_native::strip_reasoning("Hi <THINK>secret</think>Rust!"),
            "Hi Rust!"
        );
        let lrc = "[offset:100]\n[00:01.00]<00:01.00>Hello <00:01.50>world\n[00:05]Plain line";
        let json = lyrics_native::parse_lrc_to_json(lrc);
        assert!(json.contains("\"time_ms\":900"));
        assert!(json.contains("\"time_ms\":4900"));
        assert!(json.contains("Hello world"));

        let src = "import requests\nXposedBridge.hookAllMethods()\nexec(base64.b64decode('x'))";
        let caps = capability_scan_native::scan_source_text(src);
        assert!(caps.contains_key("network"));
        assert!(caps.contains_key("hooks"));
        assert!(caps.contains_key("obfuscation"));
    }

    #[test]
    fn test_search_index_native_translit_multitoken_and_dialog_scope() {
        let tsv = "\
100\t10\t1700000100\tКино Группа крови\n\
100\t11\t1700000200\tЁлка Прованс\n\
-200\t20\t1700000300\tDaft Punk Instant Crush\n";
        assert_eq!(search_index_native::replace_index(0, 4, tsv), 3);

        // Translit + ё->е + multi-token
        assert_eq!(search_index_native::query_index(0, 4, 0, "kino krovi", 10), "100:10");
        assert_eq!(search_index_native::query_index(0, 4, 0, "елка", 10), "100:11");
        assert_eq!(search_index_native::query_index(0, 4, -200, "daft", 10), "-200:20");
        assert_eq!(search_index_native::query_index(0, 4, 100, "daft", 10), "");

        assert!(search_index_native::match_text("kino krovi", "Группа крови", "Кино", ""));
        assert!(!search_index_native::match_text("metallica", "Группа крови", "Кино", ""));
    }
}
