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

// ============================================================================
// Pure-Rust SHA-1, BigUint, DH Prime/Group Validation & Handshake KDF
// ============================================================================

pub fn sha1(data: &[u8]) -> [u8; 20] {
    let mut h0: u32 = 0x67452301;
    let mut h1: u32 = 0xEFCDAB89;
    let mut h2: u32 = 0x98BADCFE;
    let mut h3: u32 = 0x10325476;
    let mut h4: u32 = 0xC3D2E1F0;

    let bit_len = (data.len() as u64).wrapping_mul(8);
    let mut padded = Vec::with_capacity(data.len() + 72);
    padded.extend_from_slice(data);
    padded.push(0x80);
    while (padded.len() % 64) != 56 {
        padded.push(0);
    }
    padded.extend_from_slice(&bit_len.to_be_bytes());

    for chunk in padded.chunks_exact(64) {
        let mut w = [0u32; 80];
        for i in 0..16 {
            w[i] = u32::from_be_bytes([
                chunk[i * 4],
                chunk[i * 4 + 1],
                chunk[i * 4 + 2],
                chunk[i * 4 + 3],
            ]);
        }
        for i in 16..80 {
            w[i] = (w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16]).rotate_left(1);
        }

        let (mut a, mut b, mut c, mut d, mut e) = (h0, h1, h2, h3, h4);
        for (i, &wi) in w.iter().enumerate() {
            let (f, k) = match i {
                0..=19 => ((b & c) | ((!b) & d), 0x5A827999u32),
                20..=39 => (b ^ c ^ d, 0x6ED9EBA1u32),
                40..=59 => ((b & c) | (b & d) | (c & d), 0x8F1BBCDCu32),
                _ => (b ^ c ^ d, 0xCA62C1D6u32),
            };
            let temp = a
                .rotate_left(5)
                .wrapping_add(f)
                .wrapping_add(e)
                .wrapping_add(k)
                .wrapping_add(wi);
            e = d;
            d = c;
            c = b.rotate_left(30);
            b = a;
            a = temp;
        }

        h0 = h0.wrapping_add(a);
        h1 = h1.wrapping_add(b);
        h2 = h2.wrapping_add(c);
        h3 = h3.wrapping_add(d);
        h4 = h4.wrapping_add(e);
    }

    let mut out = [0u8; 20];
    out[0..4].copy_from_slice(&h0.to_be_bytes());
    out[4..8].copy_from_slice(&h1.to_be_bytes());
    out[8..12].copy_from_slice(&h2.to_be_bytes());
    out[12..16].copy_from_slice(&h3.to_be_bytes());
    out[16..20].copy_from_slice(&h4.to_be_bytes());
    out
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_sha1(data: *const u8, len: u32, out20: *mut u8) {
    if out20.is_null() {
        return;
    }
    let slice = if data.is_null() || len == 0 {
        &[]
    } else {
        std::slice::from_raw_parts(data, len as usize)
    };
    let digest = sha1(slice);
    std::ptr::copy_nonoverlapping(digest.as_ptr(), out20, 20);
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_sha256(data: *const u8, len: u32, out32: *mut u8) {
    if out32.is_null() {
        return;
    }
    let slice = if data.is_null() || len == 0 {
        &[]
    } else {
        std::slice::from_raw_parts(data, len as usize)
    };
    let mut hasher = Sha256::new();
    hasher.update(slice);
    let digest = hasher.finalize();
    std::ptr::copy_nonoverlapping(digest.as_ptr(), out32, 32);
}

#[cfg(test)]
mod sha256_tests {
    use super::notrusted_sha256;

    #[test]
    fn test_notrusted_sha256_nist_abc() {
        let input = b"abc";
        let mut out = [0u8; 32];
        unsafe { notrusted_sha256(input.as_ptr(), input.len() as u32, out.as_mut_ptr()) };
        let expected: [u8; 32] = [
            0xba, 0x78, 0x16, 0xbf, 0x8f, 0x01, 0xcf, 0xea, 0x41, 0x41, 0x40, 0xde, 0x5d, 0xae,
            0x22, 0x23, 0xb0, 0x03, 0x61, 0xa3, 0x96, 0x17, 0x7a, 0x9c, 0xb4, 0x10, 0xff, 0x61,
            0xf2, 0x00, 0x15, 0xad,
        ];
        assert_eq!(out, expected);
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct BigUint {
    limbs: Vec<u32>,
}

impl Ord for BigUint {
    fn cmp(&self, other: &Self) -> std::cmp::Ordering {
        let len_cmp = self.limbs.len().cmp(&other.limbs.len());
        if len_cmp != std::cmp::Ordering::Equal {
            return len_cmp;
        }
        for (a, b) in self.limbs.iter().rev().zip(other.limbs.iter().rev()) {
            let c = a.cmp(b);
            if c != std::cmp::Ordering::Equal {
                return c;
            }
        }
        std::cmp::Ordering::Equal
    }
}

impl PartialOrd for BigUint {
    fn partial_cmp(&self, other: &Self) -> Option<std::cmp::Ordering> {
        Some(self.cmp(other))
    }
}

impl BigUint {
    pub fn zero() -> Self {
        Self { limbs: Vec::new() }
    }

    pub fn from_u64(v: u64) -> Self {
        if v == 0 {
            return Self::zero();
        }
        let lo = v as u32;
        let hi = (v >> 32) as u32;
        if hi == 0 {
            Self { limbs: vec![lo] }
        } else {
            Self {
                limbs: vec![lo, hi],
            }
        }
    }

    fn trim(&mut self) {
        while matches!(self.limbs.last(), Some(&0)) {
            self.limbs.pop();
        }
    }

    pub fn from_be_bytes(bytes: &[u8]) -> Self {
        let first_nz = bytes.iter().position(|&b| b != 0).unwrap_or(bytes.len());
        let slice = &bytes[first_nz..];
        if slice.is_empty() {
            return Self::zero();
        }
        let mut limbs = Vec::with_capacity((slice.len() + 3) / 4);
        let mut i = slice.len();
        while i > 0 {
            let start = i.saturating_sub(4);
            let mut val = 0u32;
            for &b in &slice[start..i] {
                val = (val << 8) | (b as u32);
            }
            limbs.push(val);
            i = start;
        }
        let mut out = Self { limbs };
        out.trim();
        out
    }

    pub fn to_be_bytes(&self) -> Vec<u8> {
        if self.is_zero() {
            return Vec::new();
        }
        let mut out = Vec::with_capacity(self.limbs.len() * 4);
        let top = *self.limbs.last().unwrap();
        let top_bytes = top.to_be_bytes();
        let first_nz = top_bytes.iter().position(|&b| b != 0).unwrap_or(4);
        out.extend_from_slice(&top_bytes[first_nz..]);
        for &limb in self.limbs[..self.limbs.len() - 1].iter().rev() {
            out.extend_from_slice(&limb.to_be_bytes());
        }
        out
    }

    pub fn is_zero(&self) -> bool {
        self.limbs.is_empty()
    }

    pub fn is_even(&self) -> bool {
        self.limbs.first().map_or(true, |&l| (l & 1) == 0)
    }

    pub fn bit_len(&self) -> usize {
        if let Some(&top) = self.limbs.last() {
            (self.limbs.len() - 1) * 32 + (32 - top.leading_zeros() as usize)
        } else {
            0
        }
    }

    fn bit(&self, idx: usize) -> bool {
        let word = idx >> 5;
        if word >= self.limbs.len() {
            false
        } else {
            ((self.limbs[word] >> (idx & 31)) & 1) != 0
        }
    }

    pub fn shr1(&mut self) {
        let mut carry = 0u32;
        for limb in self.limbs.iter_mut().rev() {
            let next_carry = *limb & 1;
            *limb = (*limb >> 1) | (carry << 31);
            carry = next_carry;
        }
        self.trim();
    }

    fn shl1_add_bit(&mut self, bit: bool) {
        let mut carry = if bit { 1u32 } else { 0u32 };
        for limb in self.limbs.iter_mut() {
            let next_carry = *limb >> 31;
            *limb = (*limb << 1) | carry;
            carry = next_carry;
        }
        if carry != 0 {
            self.limbs.push(carry);
        }
    }

    pub fn add(&self, other: &Self) -> Self {
        let n = self.limbs.len().max(other.limbs.len());
        let mut out = Vec::with_capacity(n + 1);
        let mut carry = 0u64;
        for i in 0..n {
            let a = *self.limbs.get(i).unwrap_or(&0) as u64;
            let b = *other.limbs.get(i).unwrap_or(&0) as u64;
            let sum = a + b + carry;
            out.push(sum as u32);
            carry = sum >> 32;
        }
        if carry != 0 {
            out.push(carry as u32);
        }
        let mut res = Self { limbs: out };
        res.trim();
        res
    }

    pub fn sub(&self, other: &Self) -> Self {
        if self <= other {
            return Self::zero();
        }
        let mut out = Vec::with_capacity(self.limbs.len());
        let mut borrow = 0i64;
        for i in 0..self.limbs.len() {
            let a = self.limbs[i] as i64;
            let b = *other.limbs.get(i).unwrap_or(&0) as i64;
            let mut diff = a - b - borrow;
            if diff < 0 {
                diff += 1i64 << 32;
                borrow = 1;
            } else {
                borrow = 0;
            }
            out.push(diff as u32);
        }
        let mut res = Self { limbs: out };
        res.trim();
        res
    }

    fn sub_in_place(&mut self, other: &Self) {
        let mut borrow = 0i64;
        for i in 0..self.limbs.len() {
            let a = self.limbs[i] as i64;
            let b = *other.limbs.get(i).unwrap_or(&0) as i64;
            let mut diff = a - b - borrow;
            if diff < 0 {
                diff += 1i64 << 32;
                borrow = 1;
            } else {
                borrow = 0;
            }
            self.limbs[i] = diff as u32;
        }
        self.trim();
    }

    pub fn mul(&self, other: &Self) -> Self {
        if self.is_zero() || other.is_zero() {
            return Self::zero();
        }
        let mut out = vec![0u32; self.limbs.len() + other.limbs.len()];
        for (i, &a) in self.limbs.iter().enumerate() {
            let mut carry = 0u64;
            let a64 = a as u64;
            for (j, &b) in other.limbs.iter().enumerate() {
                let prod = a64 * (b as u64) + (out[i + j] as u64) + carry;
                out[i + j] = prod as u32;
                carry = prod >> 32;
            }
            out[i + other.limbs.len()] = carry as u32;
        }
        let mut res = Self { limbs: out };
        res.trim();
        res
    }

    pub fn div_rem(&self, divisor: &Self) -> (Self, Self) {
        assert!(!divisor.is_zero());
        if self < divisor {
            return (Self::zero(), self.clone());
        }
        let nbits = self.bit_len();
        let mut q = vec![0u32; (nbits + 31) / 32];
        let mut r = Self::zero();
        for i in (0..nbits).rev() {
            r.shl1_add_bit(self.bit(i));
            if &r >= divisor {
                r.sub_in_place(divisor);
                q[i >> 5] |= 1u32 << (i & 31);
            }
        }
        let mut quot = Self { limbs: q };
        quot.trim();
        (quot, r)
    }

    pub fn mod_u64(&self, m: u64) -> u64 {
        assert!(m != 0);
        let m128 = m as u128;
        let mut rem = 0u128;
        for &limb in self.limbs.iter().rev() {
            rem = ((rem << 32) | (limb as u128)) % m128;
        }
        rem as u64
    }

    pub fn mod_exp(&self, exp: &Self, modulus: &Self) -> Self {
        if modulus.limbs == [1] || modulus.is_zero() {
            return Self::zero();
        }
        let (_, mut base) = self.div_rem(modulus);
        let mut result = Self::from_u64(1);
        let bits = exp.bit_len();
        for i in 0..bits {
            if exp.bit(i) {
                let prod = result.mul(&base);
                result = prod.div_rem(modulus).1;
            }
            if i + 1 < bits {
                let sq = base.mul(&base);
                base = sq.div_rem(modulus).1;
            }
        }
        result
    }

    pub fn is_probable_prime(&self, rounds: usize) -> bool {
        let two = Self::from_u64(2);
        if self < &two {
            return false;
        }
        if self == &two {
            return true;
        }
        if self.is_even() {
            return false;
        }
        const SMALL_PRIMES: [u64; 45] = [
            3, 5, 7, 11, 13, 17, 19, 23, 29, 31, 37, 41, 43, 47, 53, 59, 61, 67, 71, 73, 79, 83,
            89, 97, 101, 103, 107, 109, 113, 127, 131, 137, 139, 149, 151, 157, 163, 167, 173,
            179, 181, 191, 193, 197, 199,
        ];
        for &p in &SMALL_PRIMES {
            if self == &Self::from_u64(p) {
                return true;
            }
            if self.mod_u64(p) == 0 {
                return false;
            }
        }

        let one = Self::from_u64(1);
        let n_minus_1 = self.sub(&one);
        let mut d = n_minus_1.clone();
        let mut s = 0usize;
        while d.is_even() {
            d.shr1();
            s += 1;
        }

        let self_bytes = self.to_be_bytes();
        let mut seed_hasher = Sha256::new();
        seed_hasher.update(&self_bytes);
        let mut state: [u8; 32] = seed_hasher.finalize().into();

        for round in 0..rounds {
            let a = if round < 12 {
                let candidate = SMALL_PRIMES[round];
                if Self::from_u64(candidate) >= n_minus_1 {
                    break;
                }
                Self::from_u64(candidate)
            } else {
                let mut h = Sha256::new();
                h.update(&state);
                h.update(&(round as u32).to_le_bytes());
                state = h.finalize().into();
                let mut raw = u64::from_le_bytes(state[0..8].try_into().unwrap());
                raw |= 2;
                let cand = Self::from_u64(raw);
                if cand >= n_minus_1 {
                    Self::from_u64((raw % 1_000_000_000).max(2))
                } else {
                    cand
                }
            };

            let mut x = a.mod_exp(&d, self);
            if x == one || x == n_minus_1 {
                continue;
            }
            let mut witness = true;
            for _ in 1..s {
                let sq = x.mul(&x);
                x = sq.div_rem(self).1;
                if x == n_minus_1 {
                    witness = false;
                    break;
                }
            }
            if witness {
                return false;
            }
        }
        true
    }
}

const TELEGRAM_GOOD_PRIME: [u8; 256] = [
    0xc7, 0x1c, 0xae, 0xb9, 0xc6, 0xb1, 0xc9, 0x04, 0x8e, 0x6c, 0x52, 0x2f, 0x70, 0xf1, 0x3f, 0x73,
    0x98, 0x0d, 0x40, 0x23, 0x8e, 0x3e, 0x21, 0xc1, 0x49, 0x34, 0xd0, 0x37, 0x56, 0x3d, 0x93, 0x0f,
    0x48, 0x19, 0x8a, 0x0a, 0xa7, 0xc1, 0x40, 0x58, 0x22, 0x94, 0x93, 0xd2, 0x25, 0x30, 0xf4, 0xdb,
    0xfa, 0x33, 0x6f, 0x6e, 0x0a, 0xc9, 0x25, 0x13, 0x95, 0x43, 0xae, 0xd4, 0x4c, 0xce, 0x7c, 0x37,
    0x20, 0xfd, 0x51, 0xf6, 0x94, 0x58, 0x70, 0x5a, 0xc6, 0x8c, 0xd4, 0xfe, 0x6b, 0x6b, 0x13, 0xab,
    0xdc, 0x97, 0x46, 0x51, 0x29, 0x69, 0x32, 0x84, 0x54, 0xf1, 0x8f, 0xaf, 0x8c, 0x59, 0x5f, 0x64,
    0x24, 0x77, 0xfe, 0x96, 0xbb, 0x2a, 0x94, 0x1d, 0x5b, 0xcd, 0x1d, 0x4a, 0xc8, 0xcc, 0x49, 0x88,
    0x07, 0x08, 0xfa, 0x9b, 0x37, 0x8e, 0x3c, 0x4f, 0x3a, 0x90, 0x60, 0xbe, 0xe6, 0x7c, 0xf9, 0xa4,
    0xa4, 0xa6, 0x95, 0x81, 0x10, 0x51, 0x90, 0x7e, 0x16, 0x27, 0x53, 0xb5, 0x6b, 0x0f, 0x6b, 0x41,
    0x0d, 0xba, 0x74, 0xd8, 0xa8, 0x4b, 0x2a, 0x14, 0xb3, 0x14, 0x4e, 0x0e, 0xf1, 0x28, 0x47, 0x54,
    0xfd, 0x17, 0xed, 0x95, 0x0d, 0x59, 0x65, 0xb4, 0xb9, 0xdd, 0x46, 0x58, 0x2d, 0xb1, 0x17, 0x8d,
    0x16, 0x9c, 0x6b, 0xc4, 0x65, 0xb0, 0xd6, 0xff, 0x9c, 0xa3, 0x92, 0x8f, 0xef, 0x5b, 0x9a, 0xe4,
    0xe4, 0x18, 0xfc, 0x15, 0xe8, 0x3e, 0xbe, 0xa0, 0xf8, 0x7f, 0xa9, 0xff, 0x5e, 0xed, 0x70, 0x05,
    0x0d, 0xed, 0x28, 0x49, 0xf4, 0x7b, 0xf9, 0x59, 0xd9, 0x56, 0x85, 0x0c, 0xe9, 0x29, 0x85, 0x1f,
    0x0d, 0x81, 0x15, 0xf6, 0x35, 0xb1, 0x05, 0xee, 0x2e, 0x4e, 0x15, 0xd0, 0x4b, 0x24, 0x54, 0xbf,
    0x6f, 0x4f, 0xad, 0xf0, 0x34, 0xb1, 0x04, 0x03, 0x11, 0x9c, 0xd8, 0xe3, 0xb9, 0x2f, 0xcc, 0x5b,
];

pub fn is_good_prime(p_be: &[u8], g: u32) -> bool {
    if !(2..=7).contains(&g) {
        return false;
    }
    let p = BigUint::from_be_bytes(p_be);
    if p.bit_len() != 2048 {
        return false;
    }
    let trimmed = p.to_be_bytes();
    if trimmed.as_slice() == TELEGRAM_GOOD_PRIME {
        return true;
    }
    let x = p.mod_u64(4 * g as u64);
    let residue_ok = match g {
        2 => x == 7,
        3 => x % 3 == 2,
        5 => x % 5 == 1 || x % 5 == 4,
        6 => x == 19 || x == 23,
        7 => x % 7 == 3 || x % 7 == 5 || x % 7 == 6,
        _ => true,
    };
    if !residue_ok || !p.is_probable_prime(64) {
        return false;
    }
    let mut half = p;
    half.shr1();
    half.is_probable_prime(64)
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_is_good_prime(p: *const u8, p_len: u32, g: u32) -> bool {
    if p.is_null() || p_len == 0 {
        return false;
    }
    let slice = std::slice::from_raw_parts(p, p_len as usize);
    is_good_prime(slice, g)
}

pub fn is_good_ga_and_gb(ga_be: &[u8], p_be: &[u8]) -> bool {
    let ga = BigUint::from_be_bytes(ga_be);
    let p = BigUint::from_be_bytes(p_be);
    let ga_bytes = ga.to_be_bytes();
    if ga_bytes.len() > 256 || ga.bit_len() < 2048 - 64 || p <= ga {
        return false;
    }
    let diff = p.sub(&ga);
    diff.bit_len() >= 2048 - 64
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_is_good_ga_gb(
    ga: *const u8,
    ga_len: u32,
    p: *const u8,
    p_len: u32,
) -> bool {
    if ga.is_null() || p.is_null() || ga_len == 0 || p_len == 0 {
        return false;
    }
    let ga_slice = std::slice::from_raw_parts(ga, ga_len as usize);
    let p_slice = std::slice::from_raw_parts(p, p_len as usize);
    is_good_ga_and_gb(ga_slice, p_slice)
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_mod_exp(
    base: *const u8,
    base_len: u32,
    exp: *const u8,
    exp_len: u32,
    modulus: *const u8,
    mod_len: u32,
    out: *mut u8,
    out_cap: u32,
) -> u32 {
    if base.is_null()
        || exp.is_null()
        || modulus.is_null()
        || out.is_null()
        || mod_len == 0
    {
        return 0;
    }
    let b = BigUint::from_be_bytes(std::slice::from_raw_parts(base, base_len as usize));
    let e = BigUint::from_be_bytes(std::slice::from_raw_parts(exp, exp_len as usize));
    let m = BigUint::from_be_bytes(std::slice::from_raw_parts(modulus, mod_len as usize));
    if m.is_zero() {
        return 0;
    }
    let res = b.mod_exp(&e, &m).to_be_bytes();
    if res.len() > out_cap as usize {
        return 0;
    }
    if res.is_empty() {
        if out_cap == 0 {
            return 0;
        }
        *out = 0;
        return 1;
    }
    std::ptr::copy_nonoverlapping(res.as_ptr(), out, res.len());
    res.len() as u32
}

pub fn handshake_kdf(new_nonce: &[u8], server_nonce: &[u8]) -> [u8; 64] {
    let mut out = [0u8; 64];
    let mut buf = Vec::with_capacity(new_nonce.len() + server_nonce.len());
    buf.extend_from_slice(new_nonce);
    buf.extend_from_slice(server_nonce);
    out[0..20].copy_from_slice(&sha1(&buf));

    buf.clear();
    buf.extend_from_slice(server_nonce);
    buf.extend_from_slice(new_nonce);
    out[20..40].copy_from_slice(&sha1(&buf));

    buf.clear();
    buf.extend_from_slice(new_nonce);
    buf.extend_from_slice(new_nonce);
    out[40..60].copy_from_slice(&sha1(&buf));

    let copy_len = new_nonce.len().min(4);
    out[60..60 + copy_len].copy_from_slice(&new_nonce[..copy_len]);
    out
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_handshake_kdf(
    new_nonce: *const u8,
    new_nonce_len: u32,
    server_nonce: *const u8,
    server_nonce_len: u32,
    out64: *mut u8,
) -> bool {
    if new_nonce.is_null()
        || server_nonce.is_null()
        || out64.is_null()
        || new_nonce_len < 4
        || server_nonce_len == 0
    {
        return false;
    }
    let nn = std::slice::from_raw_parts(new_nonce, new_nonce_len as usize);
    let sn = std::slice::from_raw_parts(server_nonce, server_nonce_len as usize);
    let res = handshake_kdf(nn, sn);
    std::ptr::copy_nonoverlapping(res.as_ptr(), out64, 64);
    true
}

// ============================================================================
// Pure-Rust PEM/DER PKCS#1 RSA Parser, MTProto rsa_pad, SimpleConfig & DH-Gen
// ============================================================================

fn b64_decode_std(input: &str) -> Option<Vec<u8>> {
    fn val(b: u8) -> Option<u8> {
        match b {
            b'A'..=b'Z' => Some(b - b'A'),
            b'a'..=b'z' => Some(b - b'a' + 26),
            b'0'..=b'9' => Some(b - b'0' + 52),
            b'+' => Some(62),
            b'/' => Some(63),
            _ => None,
        }
    }
    let clean: Vec<u8> = input
        .bytes()
        .filter(|b| !b.is_ascii_whitespace())
        .collect();
    if clean.len() % 4 != 0 {
        return None;
    }
    let mut out = Vec::with_capacity((clean.len() / 4) * 3);
    for chunk in clean.chunks_exact(4) {
        let a = val(chunk[0])?;
        let b = val(chunk[1])?;
        out.push((a << 2) | (b >> 4));
        if chunk[2] != b'=' {
            let c = val(chunk[2])?;
            out.push((b << 4) | (c >> 2));
            if chunk[3] != b'=' {
                let d = val(chunk[3])?;
                out.push((c << 6) | d);
            }
        } else if chunk[3] != b'=' {
            return None;
        }
    }
    Some(out)
}

fn der_read_len(data: &[u8], pos: &mut usize) -> Option<usize> {
    let first = *data.get(*pos)?;
    *pos += 1;
    if (first & 0x80) == 0 {
        return Some(first as usize);
    }
    let num_bytes = (first & 0x7f) as usize;
    if num_bytes == 0 || num_bytes > 4 || *pos + num_bytes > data.len() {
        return None;
    }
    let mut len = 0usize;
    for _ in 0..num_bytes {
        len = (len << 8) | (data[*pos] as usize);
        *pos += 1;
    }
    Some(len)
}

fn der_read_uint<'a>(data: &'a [u8], pos: &mut usize) -> Option<&'a [u8]> {
    if *data.get(*pos)? != 0x02 {
        return None;
    }
    *pos += 1;
    let len = der_read_len(data, pos)?;
    let slice = data.get(*pos..*pos + len)?;
    *pos += len;
    let trimmed = if slice.first() == Some(&0) && slice.len() > 1 {
        &slice[1..]
    } else {
        slice
    };
    Some(trimmed)
}

pub fn parse_pkcs1_rsa_pubkey_pem(pem: &str) -> Option<(Vec<u8>, Vec<u8>)> {
    const BEGIN: &str = "-----BEGIN RSA PUBLIC KEY-----";
    const END: &str = "-----END RSA PUBLIC KEY-----";
    let start = pem.find(BEGIN)? + BEGIN.len();
    let end = pem[start..].find(END)? + start;
    let der = b64_decode_std(&pem[start..end])?;
    let mut pos = 0usize;
    if *der.get(pos)? != 0x30 {
        return None;
    }
    pos += 1;
    let seq_len = der_read_len(&der, &mut pos)?;
    if pos + seq_len > der.len() {
        return None;
    }
    let seq = &der[pos..pos + seq_len];
    let mut s_pos = 0usize;
    let n = der_read_uint(seq, &mut s_pos)?.to_vec();
    let e = der_read_uint(seq, &mut s_pos)?.to_vec();
    Some((n, e))
}

pub fn rsa_pad_encrypt(inner_data: &[u8], pem: &str) -> Option<[u8; 256]> {
    if inner_data.len() > 144 {
        return None;
    }
    let (n_be, e_be) = parse_pkcs1_rsa_pubkey_pem(pem)?;
    let n = BigUint::from_be_bytes(&n_be);
    let e = BigUint::from_be_bytes(&e_be);
    if n.is_zero() || n_be.len() > 256 {
        return None;
    }

    let mut data_with_padding = [0u8; 192];
    data_with_padding[..inner_data.len()].copy_from_slice(inner_data);

    let mut key_aes_encrypted = [0u8; 256];
    loop {
        if inner_data.len() < 192 {
            if !crate::tgnet_core::fill_os_random(&mut data_with_padding[inner_data.len()..]) {
                return None;
            }
        }
        let mut temp_key = [0u8; 32];
        if !crate::tgnet_core::fill_os_random(&mut temp_key) {
            return None;
        }

        let mut data_with_hash = [0u8; 224];
        for i in 0..192 {
            data_with_hash[i] = data_with_padding[191 - i];
        }
        let mut h1 = Sha256::new();
        h1.update(&temp_key);
        h1.update(&data_with_padding);
        let d1 = h1.finalize();
        data_with_hash[192..224].copy_from_slice(&d1);

        let mut iv = [0u8; 32];
        crate::aes_ige::aes256_ige_in_place(&mut data_with_hash, &temp_key, &mut iv, true);

        let mut h2 = Sha256::new();
        h2.update(&data_with_hash);
        let d2 = h2.finalize();
        for i in 0..32 {
            key_aes_encrypted[i] = temp_key[i] ^ d2[i];
        }
        key_aes_encrypted[32..256].copy_from_slice(&data_with_hash);

        let candidate = BigUint::from_be_bytes(&key_aes_encrypted);
        if candidate < n {
            let enc = candidate.mod_exp(&e, &n).to_be_bytes();
            let mut out = [0u8; 256];
            if enc.len() > 256 {
                return None;
            }
            out[256 - enc.len()..].copy_from_slice(&enc);
            return Some(out);
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_rsa_pad_encrypt(
    inner_data: *const u8,
    inner_len: u32,
    pem_key: *const u8,
    pem_len: u32,
    out_256: *mut u8,
) -> bool {
    if inner_data.is_null() || pem_key.is_null() || out_256.is_null() || inner_len > 144 {
        return false;
    }
    let data = std::slice::from_raw_parts(inner_data, inner_len as usize);
    let Ok(pem) = std::str::from_utf8(std::slice::from_raw_parts(pem_key, pem_len as usize)) else {
        return false;
    };
    let Some(enc) = rsa_pad_encrypt(data, pem) else {
        return false;
    };
    std::ptr::copy_nonoverlapping(enc.as_ptr(), out_256, 256);
    true
}

const SIMPLE_CONFIG_PUBKEY_PEM: &str = "-----BEGIN RSA PUBLIC KEY-----\n\
MIIBCgKCAQEAyr+18Rex2ohtVy8sroGPBwXD3DOoKCSpjDqYoXgCqB7ioln4eDCF\n\
fOBUlfXUEvM/fnKCpF46VkAftlb4VuPDeQSS/ZxZYEGqHaywlroVnXHIjgqoxiAd\n\
192xRGreuXIaUKmkwlM9JID9WS2jUsTpzQ91L8MEPLJ/4zrBwZua8W5fECwCCh2c\n\
9G5IzzBm+otMS/YKwmR1olzRCyEkyAEjXWqBI9Ftv5eG8m0VkBzOG655WIYdyV0H\n\
fDK/NWcvGqa0w/nriMD6mDjKOryamw0OP9QuYgMN0C9xMW9y8SmP4h92OAWodTYg\n\
Y1hZCxdv6cs5UnW9+PWvS+WIbkh+GaWYxwIDAQAB\n\
-----END RSA PUBLIC KEY-----";

pub fn decode_simple_config_bytes(bytes: &mut [u8; 256]) -> bool {
    let Some((n_be, e_be)) = parse_pkcs1_rsa_pubkey_pem(SIMPLE_CONFIG_PUBKEY_PEM) else {
        return false;
    };
    let n = BigUint::from_be_bytes(&n_be);
    let e = BigUint::from_be_bytes(&e_be);
    let x = BigUint::from_be_bytes(bytes);
    let y = x.mod_exp(&e, &n).to_be_bytes();
    if y.len() > 256 {
        return false;
    }
    bytes.fill(0);
    bytes[256 - y.len()..].copy_from_slice(&y);

    let key: [u8; 32] = bytes[0..32].try_into().unwrap();
    let mut iv: [u8; 16] = bytes[16..32].try_into().unwrap();
    crate::crypto_utils::aes256_cbc_in_place(&mut bytes[32..256], &key, &mut iv, false);

    let mut hasher = Sha256::new();
    hasher.update(&bytes[32..240]);
    let digest = hasher.finalize();
    if digest[0..16] != bytes[240..256] {
        return false;
    }
    let data_len = u32::from_le_bytes(bytes[32..36].try_into().unwrap());
    data_len > 0 && data_len <= 208 && (data_len & 3) == 0
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_decode_simple_config(bytes_256: *mut u8) -> bool {
    if bytes_256.is_null() {
        return false;
    }
    let arr: &mut [u8; 256] = &mut *(bytes_256 as *mut [u8; 256]);
    decode_simple_config_bytes(arr)
}

pub fn handshake_verify_dh_gen(
    new_nonce: &[u8],
    auth_key: &[u8],
    tag: u8,
    expected_hash16: &[u8; 16],
) -> Option<i64> {
    let ak_sha1 = sha1(auth_key);
    let auth_key_aux_hash = &ak_sha1[0..8];
    let auth_key_id = i64::from_le_bytes(ak_sha1[12..20].try_into().unwrap());

    let mut check_input = Vec::with_capacity(new_nonce.len() + 1 + 8);
    check_input.extend_from_slice(new_nonce);
    check_input.push(tag);
    check_input.extend_from_slice(auth_key_aux_hash);
    let check = sha1(&check_input);
    if &check[4..20] == expected_hash16 {
        Some(auth_key_id)
    } else {
        None
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_handshake_verify_dh_gen(
    new_nonce: *const u8,
    new_nonce_len: u32,
    auth_key: *const u8,
    auth_key_len: u32,
    tag: u8,
    expected_hash16: *const u8,
    out_auth_key_id: *mut i64,
) -> bool {
    if new_nonce.is_null() || auth_key.is_null() || expected_hash16.is_null() {
        return false;
    }
    let nn = std::slice::from_raw_parts(new_nonce, new_nonce_len as usize);
    let ak = std::slice::from_raw_parts(auth_key, auth_key_len as usize);
    let exp: &[u8; 16] = &*(expected_hash16 as *const [u8; 16]);
    if let Some(id) = handshake_verify_dh_gen(nn, ak, tag, exp) {
        if !out_auth_key_id.is_null() {
            *out_auth_key_id = id;
        }
        true
    } else {
        false
    }
}

pub fn rsa_pubkey_fingerprint(pem: &str) -> Option<u64> {
    let (n, e) = parse_pkcs1_rsa_pubkey_pem(pem)?;
    let mut w = crate::tgnet_core::TlWriter::new();
    w.write_bytes(&n);
    w.write_bytes(&e);
    let digest = sha1(&w.into_vec());
    Some(u64::from_le_bytes(digest[12..20].try_into().unwrap()))
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_rsa_pubkey_fingerprint(
    pem: *const u8,
    pem_len: u32,
    out_fp: *mut u64,
) -> bool {
    if pem.is_null() || out_fp.is_null() || pem_len == 0 {
        return false;
    }
    let Ok(pem_str) = std::str::from_utf8(std::slice::from_raw_parts(pem, pem_len as usize)) else {
        return false;
    };
    if let Some(fp) = rsa_pubkey_fingerprint(pem_str) {
        *out_fp = fp;
        true
    } else {
        false
    }
}
