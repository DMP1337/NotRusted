use aes::cipher::{BlockEncrypt, KeyInit};
use aes::Aes256;
use sha2::{Digest, Sha256};
use std::ffi::c_void;

// ============================================================================
// MTProto AES-IGE FFI (tgnet/Datacenter.cpp)
// ============================================================================

#[no_mangle]
pub unsafe extern "C" fn notrusted_mtproto_aes_ige(
    buffer: *mut u8,
    key: *const u8,
    iv: *mut u8,
    encrypt: bool,
    change_iv: bool,
    length: u32,
) {
    if buffer.is_null() || key.is_null() || iv.is_null() || length == 0 || (length % 16) != 0 {
        return;
    }
    let buf_slice = std::slice::from_raw_parts_mut(buffer, length as usize);
    let key_slice: &[u8; 32] = &*(key as *const [u8; 32]);
    if change_iv {
        let iv_slice: &mut [u8; 32] = &mut *(iv as *mut [u8; 32]);
        crate::aes_ige::aes256_ige_in_place(buf_slice, key_slice, iv_slice, encrypt);
    } else {
        let mut iv_copy = *(iv as *const [u8; 32]);
        crate::aes_ige::aes256_ige_in_place(buf_slice, key_slice, &mut iv_copy, encrypt);
    }
}

// ============================================================================
// MTProto 2.0 KDF (tgnet/Datacenter.cpp::generateMessageKey)
// ============================================================================

pub fn mtproto2_derive_key_iv(
    auth_key: &[u8],
    message_key: &[u8; 16],
    incoming: bool,
) -> [u8; 64] {
    let x = if incoming { 8usize } else { 0usize };
    let mut result = [0u8; 64];
    if auth_key.len() < x + 76 {
        return result;
    }

    let mut hasher_a = Sha256::new();
    hasher_a.update(message_key);
    hasher_a.update(&auth_key[x..x + 36]);
    let sha_a = hasher_a.finalize();

    let mut hasher_b = Sha256::new();
    hasher_b.update(&auth_key[40 + x..76 + x]);
    hasher_b.update(message_key);
    let sha_b = hasher_b.finalize();

    // aes_key = sha256_a[0..8] + sha256_b[8..24] + sha256_a[24..32]
    result[0..8].copy_from_slice(&sha_a[0..8]);
    result[8..24].copy_from_slice(&sha_b[8..24]);
    result[24..32].copy_from_slice(&sha_a[24..32]);

    // aes_iv = sha256_b[0..8] + sha256_a[8..24] + sha256_b[24..32]
    result[32..40].copy_from_slice(&sha_b[0..8]);
    result[40..56].copy_from_slice(&sha_a[8..24]);
    result[56..64].copy_from_slice(&sha_b[24..32]);

    result
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_mtproto2_kdf(
    auth_key: *const u8,
    message_key: *const u8,
    result_64: *mut u8,
    incoming: bool,
) {
    if auth_key.is_null() || message_key.is_null() || result_64.is_null() {
        return;
    }
    let auth_slice = std::slice::from_raw_parts(auth_key, 256);
    let msg_key: &[u8; 16] = &*(message_key as *const [u8; 16]);
    let out = mtproto2_derive_key_iv(auth_slice, msg_key, incoming);
    std::ptr::copy_nonoverlapping(out.as_ptr(), result_64, 64);
}

// ============================================================================
// PQ Factorization (tgnet/Handshake.cpp::factorizeValue)
// ============================================================================

#[inline]
fn gcd_u64(mut a: u64, mut b: u64) -> u64 {
    while a != 0 && b != 0 {
        a >>= a.trailing_zeros();
        b >>= b.trailing_zeros();
        if a > b {
            a -= b;
        } else {
            b -= a;
        }
    }
    if b == 0 {
        a
    } else {
        b
    }
}

pub fn factorize_pq(what: u64) -> Option<(u32, u32)> {
    if what < 4 {
        return None;
    }
    if what % 2 == 0 {
        let p = 2u64;
        let q = what / 2;
        if p <= u32::MAX as u64 && q <= u32::MAX as u64 {
            return Some((p as u32, q as u32));
        }
    }
    for small in [3u64, 5, 7, 11, 13, 17, 19, 23, 29, 31, 37] {
        if what > small && what % small == 0 {
            let q = what / small;
            if q <= u32::MAX as u64 {
                let (p, q) = if small <= q { (small, q) } else { (q, small) };
                return Some((p as u32, q as u32));
            }
        }
    }

    let mut g = 0u64;
    let mut seed: u64 = 0x9E37_79B9_7F4A_7C15 ^ what;
    let mut next_rand = || -> u64 {
        seed ^= seed << 13;
        seed ^= seed >> 7;
        seed ^= seed << 17;
        seed
    };

    let mut it = 0i32;
    let mut i = 0i32;
    while i < 3 || it < 1000 {
        let t = ((next_rand() & 15) + 17) % what;
        let mut x = next_rand() % (what - 1) + 1;
        let mut y = x;
        let lim = 1i32 << (i + 18);
        for j in 1..lim {
            it += 1;
            let x128 = x as u128;
            x = ((x128 * x128 + t as u128) % (what as u128)) as u64;
            let z = if x < y { what + x - y } else { x - y };
            g = gcd_u64(z, what);
            if g != 1 {
                break;
            }
            if (j & (j - 1)) == 0 {
                y = x;
            }
        }
        if g > 1 && g < what {
            break;
        }
        i += 1;
    }

    if g > 1 && g < what {
        let a = g;
        let b = what / g;
        let (p, q) = if a <= b { (a, b) } else { (b, a) };
        if p <= u32::MAX as u64 && q <= u32::MAX as u64 {
            return Some((p as u32, q as u32));
        }
    }
    None
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_factorize_pq(
    what: u64,
    out_p: *mut u32,
    out_q: *mut u32,
) -> bool {
    if out_p.is_null() || out_q.is_null() {
        return false;
    }
    match factorize_pq(what) {
        Some((p, q)) => {
            *out_p = p;
            *out_q = q;
            true
        }
        None => {
            *out_p = 0;
            *out_q = 0;
            false
        }
    }
}

// ============================================================================
// VPX 60MB Memory Guard (replaces vpx_mem_wrapper.c)
// ============================================================================

#[cfg(target_os = "android")]
const VPX_MALLOC_LIMIT: usize = 60 * 1024 * 1024;

#[cfg(target_os = "android")]
extern "C" {
    fn __real_vpx_malloc(size: usize) -> *mut c_void;
    fn __real_vpx_memalign(align: usize, size: usize) -> *mut c_void;
    fn __real_vpx_calloc(num: usize, size: usize) -> *mut c_void;
    fn __real_vpx_free(ptr: *mut c_void);
}

#[cfg(target_os = "android")]
#[no_mangle]
pub unsafe extern "C" fn __wrap_vpx_malloc(size: usize) -> *mut c_void {
    if size > VPX_MALLOC_LIMIT {
        return std::ptr::null_mut();
    }
    __real_vpx_malloc(size)
}

#[cfg(target_os = "android")]
#[no_mangle]
pub unsafe extern "C" fn __wrap_vpx_memalign(align: usize, size: usize) -> *mut c_void {
    let total = size
        .checked_add(align.saturating_sub(1))
        .and_then(|v| v.checked_add(std::mem::size_of::<usize>()));
    match total {
        Some(t) if t <= VPX_MALLOC_LIMIT => __real_vpx_memalign(align, size),
        _ => std::ptr::null_mut(),
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub unsafe extern "C" fn __wrap_vpx_calloc(num: usize, size: usize) -> *mut c_void {
    match num.checked_mul(size) {
        Some(t) if t <= VPX_MALLOC_LIMIT => __real_vpx_calloc(num, size),
        _ => std::ptr::null_mut(),
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub unsafe extern "C" fn __wrap_vpx_free(ptr: *mut c_void) {
    __real_vpx_free(ptr);
}

// ============================================================================
// MTProto Obfuscated2 AES-256-CTR Stream Cipher (tgnet/Connection.cpp)
// ============================================================================

pub struct Aes256CtrStream {
    cipher: Aes256,
    iv: [u8; 16],
    ecount: [u8; 16],
    num: usize,
}

impl Aes256CtrStream {
    pub fn new(key: &[u8; 32], iv: &[u8; 16]) -> Self {
        Self {
            cipher: Aes256::new_from_slice(key).expect("32-byte AES-256 key"),
            iv: *iv,
            ecount: [0u8; 16],
            num: 0,
        }
    }

    pub fn process_in_place(&mut self, data: &mut [u8]) {
        for byte in data.iter_mut() {
            if self.num == 0 {
                let mut block = aes::Block::clone_from_slice(&self.iv);
                self.cipher.encrypt_block(&mut block);
                self.ecount.copy_from_slice(&block);
                for b in self.iv.iter_mut().rev() {
                    *b = b.wrapping_add(1);
                    if *b != 0 {
                        break;
                    }
                }
            }
            *byte ^= self.ecount[self.num];
            self.num = (self.num + 1) & 15;
        }
    }

    pub fn process(&mut self, input: &[u8], output: &mut [u8]) {
        let len = input.len().min(output.len());
        for i in 0..len {
            if self.num == 0 {
                let mut block = aes::Block::clone_from_slice(&self.iv);
                self.cipher.encrypt_block(&mut block);
                self.ecount.copy_from_slice(&block);
                for b in self.iv.iter_mut().rev() {
                    *b = b.wrapping_add(1);
                    if *b != 0 {
                        break;
                    }
                }
            }
            output[i] = input[i] ^ self.ecount[self.num];
            self.num = (self.num + 1) & 15;
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_ctr_new(key_32: *const u8, iv_16: *const u8) -> *mut c_void {
    if key_32.is_null() || iv_16.is_null() {
        return std::ptr::null_mut();
    }
    let key = &*(key_32 as *const [u8; 32]);
    let iv = &*(iv_16 as *const [u8; 16]);
    Box::into_raw(Box::new(Aes256CtrStream::new(key, iv))) as *mut c_void
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_ctr_process(
    ctx: *mut c_void,
    input: *const u8,
    output: *mut u8,
    len: u32,
) {
    if ctx.is_null() || input.is_null() || output.is_null() || len == 0 {
        return;
    }
    let stream = &mut *(ctx as *mut Aes256CtrStream);
    let n = len as usize;
    if std::ptr::eq(input, output) {
        let slice = std::slice::from_raw_parts_mut(output, n);
        stream.process_in_place(slice);
    } else {
        let in_slice = std::slice::from_raw_parts(input, n);
        let out_slice = std::slice::from_raw_parts_mut(output, n);
        stream.process(in_slice, out_slice);
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_ctr_free(ctx: *mut c_void) {
    if !ctx.is_null() {
        drop(Box::from_raw(ctx as *mut Aes256CtrStream));
    }
}

// ============================================================================
// MTProto 2.0 Full Packet Encrypt & Decrypt+Verify (tgnet/Datacenter.cpp)
// ============================================================================

pub fn mtproto2_decrypt_verify(auth_key: &[u8], msg_key: &[u8; 16], data: &mut [u8]) -> bool {
    if auth_key.len() < 128 || data.len() < 32 || (data.len() % 16) != 0 {
        return false;
    }
    let key_iv = mtproto2_derive_key_iv(auth_key, msg_key, true);
    let aes_key: &[u8; 32] = key_iv[0..32].try_into().unwrap();
    let mut aes_iv: [u8; 32] = key_iv[32..64].try_into().unwrap();
    crate::aes_ige::aes256_ige_in_place(data, aes_key, &mut aes_iv, false);

    let msg_len = u32::from_le_bytes(data[28..32].try_into().unwrap()) as usize;
    let total_len = data.len();
    let mut ok = msg_len <= total_len - 32;
    if ok {
        let padding = total_len - (msg_len + 32);
        ok &= (12..=1024).contains(&padding);
    }

    let mut hasher = Sha256::new();
    hasher.update(&auth_key[96..128]);
    hasher.update(&*data);
    let digest = hasher.finalize();

    let mut diff = 0u8;
    for i in 0..16 {
        diff |= digest[i + 8] ^ msg_key[i];
    }
    ok && diff == 0
}

pub fn mtproto2_encrypt_packet(auth_key: &[u8], data: &mut [u8]) -> ([u8; 16], i32) {
    let mut msg_key = [0u8; 16];
    if auth_key.len() < 120 || data.is_empty() || (data.len() % 16) != 0 {
        return (msg_key, 0);
    }
    let mut hasher = Sha256::new();
    hasher.update(&auth_key[88..120]);
    hasher.update(&*data);
    let digest = hasher.finalize();
    let quick_ack = (u32::from_le_bytes(digest[0..4].try_into().unwrap()) & 0x7fff_ffff) as i32;
    msg_key.copy_from_slice(&digest[8..24]);

    let key_iv = mtproto2_derive_key_iv(auth_key, &msg_key, false);
    let aes_key: &[u8; 32] = key_iv[0..32].try_into().unwrap();
    let mut aes_iv: [u8; 32] = key_iv[32..64].try_into().unwrap();
    crate::aes_ige::aes256_ige_in_place(data, aes_key, &mut aes_iv, true);
    (msg_key, quick_ack)
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_mtproto2_decrypt_verify(
    auth_key: *const u8,
    msg_key_16: *const u8,
    data: *mut u8,
    length: u32,
) -> bool {
    if auth_key.is_null() || msg_key_16.is_null() || data.is_null() || length < 32 {
        return false;
    }
    let ak = std::slice::from_raw_parts(auth_key, 256);
    let mk: &[u8; 16] = &*(msg_key_16 as *const [u8; 16]);
    let buf = std::slice::from_raw_parts_mut(data, length as usize);
    mtproto2_decrypt_verify(ak, mk, buf)
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_mtproto2_encrypt_packet(
    auth_key: *const u8,
    data: *mut u8,
    length: u32,
    out_msg_key_16: *mut u8,
    out_quick_ack_id: *mut i32,
) {
    if auth_key.is_null() || data.is_null() || out_msg_key_16.is_null() || length == 0 {
        return;
    }
    let ak = std::slice::from_raw_parts(auth_key, 256);
    let buf = std::slice::from_raw_parts_mut(data, length as usize);
    let (mk, quick_ack) = mtproto2_encrypt_packet(ak, buf);
    std::ptr::copy_nonoverlapping(mk.as_ptr(), out_msg_key_16, 16);
    if !out_quick_ack_id.is_null() {
        *out_quick_ack_id = quick_ack;
    }
}

// ============================================================================
// Obfuscated2 Secret Key Derivation (tgnet/Connection.cpp)
// ============================================================================

pub fn obfuscated_key_with_secret(key_32: &mut [u8; 32], secret: &[u8]) {
    let (start, end) = if secret.len() >= 17 && (secret[0] == 0xdd || secret[0] == 0xee) {
        (1usize, 17usize)
    } else {
        (0usize, secret.len().min(16))
    };
    let mut hasher = Sha256::new();
    hasher.update(&*key_32);
    hasher.update(&secret[start..end]);
    let digest = hasher.finalize();
    key_32.copy_from_slice(&digest[..32]);
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_obfuscated_key_with_secret(
    key_32: *mut u8,
    secret: *const u8,
    secret_len: u32,
) {
    if key_32.is_null() {
        return;
    }
    let key_arr: &mut [u8; 32] = &mut *(key_32 as *mut [u8; 32]);
    let sec = if secret.is_null() || secret_len == 0 {
        &[]
    } else {
        std::slice::from_raw_parts(secret, secret_len as usize)
    };
    obfuscated_key_with_secret(key_arr, sec);
}
