use core::ffi::c_char;
use hmac::{Hmac, Mac};
use sha2::{Digest, Sha256};
use std::fs::{self, File};
use std::io::{Read, Write};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

type HmacSha256 = Hmac<Sha256>;

const FILE_MAGIC: u32 = 0x31535253;
const MAC_SIZE: usize = 32;
const PAYLOAD_SIZE: usize = 4 + 8;
pub const DISABLE_DELAY_MS: i64 = 6 * 60 * 60 * 1000;

const MASKED_SECRET: [u8; 32] = [
    0x2f, 0x14, 0xd1, 0x45, 0xb9, 0x9a, 0x2a, 0x02, 0xe3, 0x7b, 0xc5, 0xee, 0xbd, 0x90, 0x56, 0xc7,
    0xad, 0xba, 0x92, 0x05, 0x26, 0x6e, 0x6d, 0xf7, 0xb8, 0x19, 0x35, 0xd3, 0xdd, 0x0f, 0x5c, 0x76,
];
const SECRET_MASK: [u8; 32] = [
    0x2d, 0x21, 0xbe, 0xdc, 0x77, 0x83, 0x6f, 0x71, 0x34, 0xc4, 0x73, 0x7d, 0xa8, 0x3a, 0xe1, 0x20,
    0xd1, 0x02, 0x16, 0x49, 0x57, 0xb8, 0xab, 0x94, 0x63, 0xda, 0xb3, 0x66, 0x81, 0x82, 0xc9, 0x0c,
];

#[derive(Default)]
struct SwitchState {
    state_path: PathBuf,
    mac_key: [u8; 32],
}

static INITIALIZED: AtomicBool = AtomicBool::new(false);
static DISABLE_AT_MS: AtomicI64 = AtomicI64::new(0);
static STATE: Mutex<Option<SwitchState>> = Mutex::new(None);

fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

fn derive_key(path: &str) -> [u8; 32] {
    let mut secret = [0u8; 32];
    for i in 0..32 {
        secret[i] = MASKED_SECRET[i] ^ SECRET_MASK[i];
    }
    let mut hasher = Sha256::new();
    hasher.update(&secret);
    hasher.update(path.as_bytes());
    let key: [u8; 32] = hasher.finalize().into();

    for b in &mut secret {
        unsafe { core::ptr::write_volatile(b, 0) };
    }
    key
}

fn encode_payload(value: i64) -> [u8; PAYLOAD_SIZE] {
    let mut out = [0u8; PAYLOAD_SIZE];
    out[0..4].copy_from_slice(&FILE_MAGIC.to_le_bytes());
    out[4..12].copy_from_slice(&(value as u64).to_le_bytes());
    out
}

fn sign(mac_key: &[u8; 32], payload: &[u8; PAYLOAD_SIZE]) -> [u8; MAC_SIZE] {
    let mut mac = HmacSha256::new_from_slice(mac_key).expect("HMAC key size 32");
    mac.update(payload);
    mac.finalize().into_bytes().into()
}

fn ct_eq(a: &[u8; MAC_SIZE], b: &[u8; MAC_SIZE]) -> bool {
    let mut diff = 0u8;
    for i in 0..MAC_SIZE {
        diff |= a[i] ^ b[i];
    }
    diff == 0
}

fn read_state(state_path: &PathBuf, mac_key: &[u8; 32]) -> i64 {
    let Ok(mut file) = File::open(state_path) else {
        return 0;
    };
    let mut buf = Vec::with_capacity(PAYLOAD_SIZE + MAC_SIZE + 1);
    if file.read_to_end(&mut buf).is_err() || buf.len() != PAYLOAD_SIZE + MAC_SIZE {
        return 0;
    }
    let payload: [u8; PAYLOAD_SIZE] = buf[0..PAYLOAD_SIZE].try_into().unwrap();
    let tag: [u8; MAC_SIZE] = buf[PAYLOAD_SIZE..PAYLOAD_SIZE + MAC_SIZE].try_into().unwrap();
    let expected = sign(mac_key, &payload);
    if !ct_eq(&expected, &tag) {
        return 0;
    }
    let magic = u32::from_le_bytes(payload[0..4].try_into().unwrap());
    if magic != FILE_MAGIC {
        return 0;
    }
    let value = u64::from_le_bytes(payload[4..12].try_into().unwrap()) as i64;
    if value > 0 { value } else { 0 }
}

fn write_state(state_path: &PathBuf, mac_key: &[u8; 32], value: i64) -> bool {
    if value == 0 {
        return match fs::remove_file(state_path) {
            Ok(_) => true,
            Err(e) => e.kind() == std::io::ErrorKind::NotFound,
        };
    }
    let payload = encode_payload(value);
    let mac = sign(mac_key, &payload);
    let mut data = [0u8; PAYLOAD_SIZE + MAC_SIZE];
    data[0..PAYLOAD_SIZE].copy_from_slice(&payload);
    data[PAYLOAD_SIZE..].copy_from_slice(&mac);

    let mut tmp = state_path.as_os_str().to_os_string();
    tmp.push(".tmp");
    let tmp_path = PathBuf::from(tmp);
    let write_res = (|| -> std::io::Result<()> {
        let mut f = File::create(&tmp_path)?;
        f.write_all(&data)?;
        f.flush()?;
        f.sync_all()?;
        Ok(())
    })();
    if write_res.is_err() || fs::rename(&tmp_path, state_path).is_err() {
        let _ = fs::remove_file(&tmp_path);
        return false;
    }
    true
}

pub fn init(directory: &str) -> bool {
    let Ok(mut guard) = STATE.lock() else {
        return false;
    };
    if INITIALIZED.load(Ordering::SeqCst) || directory.is_empty() {
        return false;
    }
    let full_path = format!("{directory}/sensitive_request_switch");
    let mac_key = derive_key(&full_path);
    let state_path = PathBuf::from(full_path);
    let value = read_state(&state_path, &mac_key);
    if value == 0 {
        write_state(&state_path, &mac_key, 0);
    }
    DISABLE_AT_MS.store(value, Ordering::SeqCst);
    *guard = Some(SwitchState { state_path, mac_key });
    INITIALIZED.store(true, Ordering::SeqCst);
    true
}

pub fn is_disabled() -> bool {
    let value = DISABLE_AT_MS.load(Ordering::SeqCst);
    value != 0 && now_ms() >= value
}

pub fn disable_at() -> i64 {
    DISABLE_AT_MS.load(Ordering::SeqCst)
}

pub fn schedule_disable() -> i64 {
    let Ok(guard) = STATE.lock() else {
        return 0;
    };
    if !INITIALIZED.load(Ordering::SeqCst) {
        return 0;
    }
    let current = DISABLE_AT_MS.load(Ordering::SeqCst);
    if current != 0 {
        return current;
    }
    let Some(st) = guard.as_ref() else {
        return 0;
    };
    let value = now_ms() + DISABLE_DELAY_MS;
    if !write_state(&st.state_path, &st.mac_key, value) {
        return 0;
    }
    DISABLE_AT_MS.store(value, Ordering::SeqCst);
    value
}

pub fn enforce() {
    let Ok(guard) = STATE.lock() else {
        return;
    };
    DISABLE_AT_MS.store(0, Ordering::SeqCst);
    if INITIALIZED.load(Ordering::SeqCst) {
        if let Some(st) = guard.as_ref() {
            write_state(&st.state_path, &st.mac_key, 0);
        }
    }
}

#[cfg(test)]
pub fn reset_for_test() {
    if let Ok(mut guard) = STATE.lock() {
        *guard = None;
    }
    DISABLE_AT_MS.store(0, Ordering::SeqCst);
    INITIALIZED.store(false, Ordering::SeqCst);
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn notrusted_srs_init(dir_ptr: *const c_char, dir_len: usize) -> bool {
    if dir_ptr.is_null() || dir_len == 0 {
        return false;
    }
    let bytes = core::slice::from_raw_parts(dir_ptr as *const u8, dir_len);
    let Ok(s) = core::str::from_utf8(bytes) else {
        return false;
    };
    init(s)
}

#[unsafe(no_mangle)]
pub extern "C" fn notrusted_srs_is_disabled() -> bool {
    is_disabled()
}

#[unsafe(no_mangle)]
pub extern "C" fn notrusted_srs_disable_at() -> i64 {
    disable_at()
}

#[unsafe(no_mangle)]
pub extern "C" fn notrusted_srs_schedule_disable() -> i64 {
    schedule_disable()
}

#[unsafe(no_mangle)]
pub extern "C" fn notrusted_srs_enforce() {
    enforce();
}
