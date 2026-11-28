use hmac::{Hmac, Mac};
use jni::objects::{JClass, JString};
use jni::sys::jbyteArray;
use jni::JNIEnv;
use sha2::Sha256;
use std::sync::atomic::{AtomicU64, Ordering};

#[cfg(target_os = "android")]
extern "C" {
    fn RAND_bytes(buf: *mut u8, num: i32) -> i32;
}

static FALLBACK_RNG: AtomicU64 = AtomicU64::new(0x9E37_79B9_7F4A_7C15);

fn fill_random(buf: &mut [u8]) {
    #[cfg(target_os = "android")]
    unsafe {
        if RAND_bytes(buf.as_mut_ptr(), buf.len() as i32) == 1 {
            return;
        }
    }
    let mut state = FALLBACK_RNG.fetch_add(0x6A09_E667_F3BC_C909, Ordering::Relaxed);
    if state == 0 {
        state = 0x1234_5678_9ABC_DEF0;
    }
    for chunk in buf.chunks_mut(8) {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        let bytes = state.to_le_bytes();
        let n = chunk.len();
        chunk.copy_from_slice(&bytes[..n]);
    }
}

fn rand_u32() -> u32 {
    let mut b = [0u8; 4];
    fill_random(&mut b);
    u32::from_le_bytes(b)
}

// ============================================================================
// Field arithmetic mod p = 2^255 - 19 for Curve25519 Montgomery Elligator/X25519
// ============================================================================

#[derive(Clone, Copy)]
struct Fe([i64; 16]);

impl Fe {
    const ZERO: Fe = Fe([0; 16]);
    const ONE: Fe = Fe([1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
    const A: Fe = Fe([
        0x6D16, 0x0007, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, // 486662 = 7 * 65536 + 27910 (0x6D16)
    ]);

    fn from_bytes(s: &[u8; 32]) -> Self {
        let mut o = [0i64; 16];
        for i in 0..16 {
            o[i] = (s[2 * i] as i64) + ((s[2 * i + 1] as i64) << 8);
        }
        o[15] &= 0x7fff;
        Fe(o)
    }

    fn carry(&mut self) {
        for i in 0..16 {
            self.0[i] += 1 << 16;
            let c = self.0[i] >> 16;
            if i < 15 {
                self.0[i + 1] += c - 1;
            } else {
                self.0[0] += 38 * (c - 1);
            }
            self.0[i] -= c << 16;
        }
    }

    fn sel25519(p: &mut Fe, q: &mut Fe, b: i64) {
        let c = !(b - 1);
        for i in 0..16 {
            let t = c & (p.0[i] ^ q.0[i]);
            p.0[i] ^= t;
            q.0[i] ^= t;
        }
    }

    fn to_bytes(&self) -> [u8; 32] {
        let mut t = *self;
        t.carry();
        t.carry();
        t.carry();
        let mut m = Fe::ZERO;
        for _ in 0..2 {
            m.0[0] = t.0[0] - 0xffed;
            for i in 1..15 {
                m.0[i] = t.0[i] - 0xffff - ((m.0[i - 1] >> 16) & 1);
                m.0[i - 1] &= 0xffff;
            }
            m.0[15] = t.0[15] - 0x7fff - ((m.0[14] >> 16) & 1);
            let b = (m.0[15] >> 16) & 1;
            m.0[14] &= 0xffff;
            Self::sel25519(&mut t, &mut m, 1 - b);
        }
        let mut out = [0u8; 32];
        for i in 0..16 {
            out[2 * i] = (t.0[i] & 0xff) as u8;
            out[2 * i + 1] = (t.0[i] >> 8) as u8;
        }
        out
    }

    fn add(&self, b: &Fe) -> Fe {
        let mut o = [0i64; 16];
        for i in 0..16 {
            o[i] = self.0[i] + b.0[i];
        }
        Fe(o)
    }

    fn sub(&self, b: &Fe) -> Fe {
        let mut o = [0i64; 16];
        for i in 0..16 {
            o[i] = self.0[i] - b.0[i];
        }
        Fe(o)
    }

    fn mul(&self, b: &Fe) -> Fe {
        let mut t = [0i64; 31];
        for i in 0..16 {
            for j in 0..16 {
                t[i + j] += self.0[i] * b.0[j];
            }
        }
        for i in 0..15 {
            t[i] += 38 * t[i + 16];
        }
        let mut o = Fe([
            t[0], t[1], t[2], t[3], t[4], t[5], t[6], t[7], t[8], t[9], t[10], t[11], t[12],
            t[13], t[14], t[15],
        ]);
        o.carry();
        o.carry();
        o
    }

    fn sq(&self) -> Fe {
        self.mul(self)
    }

    fn inv(&self) -> Fe {
        let mut c = *self;
        for a in (0..=253).rev() {
            c = c.sq();
            if a != 2 && a != 4 {
                c = c.mul(self);
            }
        }
        c
    }

    fn pow_p_minus_1_div_2(&self) -> Fe {
        // (p - 1)/2 = 2^254 - 10
        let mut z = *self;
        let z2 = z.sq();
        let z9 = z2.sq().sq().mul(&z);
        let z11 = z9.mul(&z2);
        let z_5_0 = z11.sq().mul(&z9);
        let mut t = z_5_0;
        for _ in 0..5 {
            t = t.sq();
        }
        let z_10_0 = t.mul(&z_5_0);
        t = z_10_0;
        for _ in 0..10 {
            t = t.sq();
        }
        let z_20_0 = t.mul(&z_10_0);
        t = z_20_0;
        for _ in 0..20 {
            t = t.sq();
        }
        t = t.mul(&z_20_0);
        for _ in 0..10 {
            t = t.sq();
        }
        let z_50_0 = t.mul(&z_10_0);
        t = z_50_0;
        for _ in 0..50 {
            t = t.sq();
        }
        let z_100_0 = t.mul(&z_50_0);
        t = z_100_0;
        for _ in 0..100 {
            t = t.sq();
        }
        t = t.mul(&z_100_0);
        for _ in 0..50 {
            t = t.sq();
        }
        t = t.mul(&z_50_0);
        t = t.sq().sq().sq().sq(); // 2^254 - 16
        let _ = &mut z;
        // multiply by z^(6) = z^(110_2): 2^254 - 16 + 6 = 2^254 - 10
        t.mul(&z2).mul(&z2.sq())
    }
}

fn eval_y2(x: &Fe) -> Fe {
    // y^2 = ((x + 486662) * x + 1) * x
    x.add(&Fe::A).mul(x).add(&Fe::ONE).mul(x)
}

fn double_x(x: &Fe) -> Fe {
    // x_2 = (x^2 - 1)^2 / (4 * y^2)
    let y2 = eval_y2(x);
    let four = Fe([4, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
    let denom = y2.mul(&four).inv();
    let num = x.sq().sub(&Fe::ONE).sq();
    num.mul(&denom)
}

pub fn generate_public_key_x25519() -> [u8; 32] {
    let one_bytes = Fe::ONE.to_bytes();
    let mut x;
    loop {
        let mut raw = [0u8; 32];
        fill_random(&mut raw);
        raw[31] &= 127;
        let x0 = Fe::from_bytes(&raw);
        let x_sq = x0.sq();
        let y2 = eval_y2(&x_sq);
        let legendre = y2.pow_p_minus_1_div_2().to_bytes();
        if legendre == one_bytes {
            x = x_sq;
            break;
        }
    }
    for _ in 0..3 {
        x = double_x(&x);
    }
    let mut out = x.to_bytes();
    out.reverse();
    out
}

pub fn generate_key_ml_kem_768() -> [u8; 1184] {
    const Q: u32 = 3329;
    const N: usize = 384;
    let mut key = [0u8; 1184];
    let mut vals = vec![0u8; N * 2 * 4];
    fill_random(&mut vals);
    for i in 0..N {
        let v0 = u32::from_le_bytes(vals[i * 8..i * 8 + 4].try_into().unwrap()) % Q;
        let v1 = u32::from_le_bytes(vals[i * 8 + 4..i * 8 + 8].try_into().unwrap()) % Q;
        key[i * 3] = (v0 & 0xff) as u8;
        key[i * 3 + 1] = ((v0 >> 8) | ((v1 & 0x0f) << 4)) as u8;
        key[i * 3 + 2] = (v1 >> 4) as u8;
    }
    fill_random(&mut key[1152..1184]);
    key
}

fn generate_grease() -> [u8; 8] {
    let mut g = [0u8; 8];
    fill_random(&mut g);
    for b in g.iter_mut() {
        *b = (*b & 0xf0) + 0x0A;
    }
    let mut i = 1;
    while i < 8 {
        if g[i] == g[i - 1] {
            g[i] ^= 0x10;
        }
        i += 2;
    }
    g
}

#[derive(Clone)]
enum Op {
    Bytes(&'static [u8]),
    Random(usize),
    K,
    M,
    E,
    P,
    Zero(usize),
    Domain,
    Grease(usize),
    BeginScope,
    EndScope,
    Permutation(Vec<Vec<Op>>),
}

fn write_op(
    op: &Op,
    domain: &[u8],
    grease: &[u8; 8],
    scopes: &mut Vec<usize>,
    out: &mut Vec<u8>,
) {
    match op {
        Op::Bytes(b) => out.extend_from_slice(b),
        Op::Random(len) => {
            let start = out.len();
            out.resize(start + *len, 0);
            fill_random(&mut out[start..start + *len]);
        }
        Op::K => {
            let k = generate_public_key_x25519();
            out.extend_from_slice(&k);
        }
        Op::M => {
            let m = generate_key_ml_kem_768();
            out.extend_from_slice(&m);
        }
        Op::Zero(len) => {
            out.resize(out.len() + *len, 0);
        }
        Op::Domain => {
            let len = domain.len().min(253);
            out.extend_from_slice(&domain[..len]);
        }
        Op::Grease(seed) => {
            let g = grease[*seed];
            out.push(g);
            out.push(g);
        }
        Op::BeginScope => {
            scopes.push(out.len());
            out.extend_from_slice(&[0, 0]);
        }
        Op::EndScope => {
            if let Some(begin) = scopes.pop() {
                let size = out.len() - begin - 2;
                out[begin] = ((size >> 8) & 0xff) as u8;
                out[begin + 1] = (size & 0xff) as u8;
            }
        }
        Op::E => {
            let len = match rand_u32() % 4 {
                0 => 144,
                1 => 176,
                2 => 208,
                _ => 240,
            };
            let start = out.len();
            out.resize(start + len, 0);
            fill_random(&mut out[start..start + len]);
        }
        Op::P => {
            let len = out.len();
            if len <= 513 {
                write_op(&Op::Bytes(b"\x00\x15"), domain, grease, scopes, out);
                write_op(&Op::BeginScope, domain, grease, scopes, out);
                write_op(&Op::Zero(513 - len), domain, grease, scopes, out);
                write_op(&Op::EndScope, domain, grease, scopes, out);
            }
        }
        Op::Permutation(parts) => {
            let mut list: Vec<&Vec<Op>> = parts.iter().collect();
            let n = list.len();
            for i in 0..n.saturating_sub(1) {
                let j = i + (rand_u32() as usize) % (n - i);
                list.swap(i, j);
            }
            for part in list {
                for inner in part {
                    write_op(inner, domain, grease, scopes, out);
                }
            }
        }
    }
}

pub fn tls_hello_generate(domain: &[u8]) -> Vec<u8> {
    let grease = generate_grease();
    let ops = [
        Op::Bytes(b"\x16\x03\x01"),
        Op::BeginScope,
        Op::Bytes(b"\x01\x00"),
        Op::BeginScope,
        Op::Bytes(b"\x03\x03"),
        Op::Zero(32),
        Op::Bytes(b"\x20"),
        Op::Random(32),
        Op::Bytes(b"\x00\x20"),
        Op::Grease(0),
        Op::Bytes(b"\x13\x01\x13\x02\x13\x03\xc0\x2b\xc0\x2f\xc0\x2c\xc0\x30\xcc\xa9\xcc\xa8\xc0\x13\xc0\x14\x00\x9c\x00\x9d\x00\x2f\x00\x35\x01\x00"),
        Op::BeginScope,
        Op::Grease(2),
        Op::Bytes(b"\x00\x00"),
        Op::Permutation(vec![
            vec![
                Op::Bytes(b"\x00\x00"),
                Op::BeginScope,
                Op::BeginScope,
                Op::Bytes(b"\x00"),
                Op::BeginScope,
                Op::Domain,
                Op::EndScope,
                Op::EndScope,
                Op::EndScope,
            ],
            vec![Op::Bytes(b"\x00\x05\x00\x05\x01\x00\x00\x00\x00")],
            vec![
                Op::Bytes(b"\x00\x0a\x00\x0c\x00\x0a"),
                Op::Grease(4),
                Op::Bytes(b"\x11\xec\x00\x1d\x00\x17\x00\x18"),
            ],
            vec![Op::Bytes(b"\x00\x0b\x00\x02\x01\x00")],
            vec![Op::Bytes(b"\x00\x0d\x00\x18\x00\x16\x09\x04\x09\x05\x09\x06\x04\x03\x08\x04\x04\x01\x05\x03\x08\x05\x05\x01\x08\x06\x06\x01")],
            vec![Op::Bytes(b"\x00\x10\x00\x0e\x00\x0c\x02\x68\x32\x08\x68\x74\x74\x70\x2f\x31\x2e\x31")],
            vec![Op::Bytes(b"\x00\x12\x00\x00")],
            vec![Op::Bytes(b"\x00\x17\x00\x00")],
            vec![Op::Bytes(b"\x00\x1b\x00\x03\x02\x00\x02")],
            vec![Op::Bytes(b"\x00\x23\x00\x00")],
            vec![
                Op::Bytes(b"\x00\x2b\x00\x07\x06"),
                Op::Grease(6),
                Op::Bytes(b"\x03\x04\x03\x03"),
            ],
            vec![Op::Bytes(b"\x00\x2d\x00\x02\x01\x01")],
            vec![
                Op::Bytes(b"\x00\x33\x04\xef\x04\xed"),
                Op::Grease(4),
                Op::Bytes(b"\x00\x01\x00\x11\xec\x04\xc0"),
                Op::M,
                Op::K,
                Op::Bytes(b"\x00\x1d\x00\x20"),
                Op::K,
            ],
            vec![Op::Bytes(b"\x44\xcd\x00\x05\x00\x03\x02\x68\x32")],
            vec![
                Op::Bytes(b"\xfe\x0d"),
                Op::BeginScope,
                Op::Bytes(b"\x00\x00\x01\x00\x01"),
                Op::Random(1),
                Op::Bytes(b"\x00\x20"),
                Op::K,
                Op::BeginScope,
                Op::E,
                Op::EndScope,
                Op::EndScope,
            ],
            vec![Op::Bytes(b"\xff\x01\x00\x01\x00")],
        ]),
        Op::Grease(3),
        Op::Bytes(b"\x00\x01\x00"),
        Op::P,
        Op::EndScope,
        Op::EndScope,
        Op::EndScope,
    ];

    let mut out = Vec::with_capacity(2048);
    let mut scopes = Vec::with_capacity(8);
    for op in &ops {
        write_op(op, domain, &grease, &mut scopes, &mut out);
    }
    out
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_tls_hello_write(
    domain: *const u8,
    domain_len: u32,
    out_buf: *mut u8,
    out_cap: u32,
) -> u32 {
    if out_buf.is_null() {
        return 0;
    }
    let dom = if domain.is_null() || domain_len == 0 {
        &[]
    } else {
        std::slice::from_raw_parts(domain, domain_len as usize)
    };
    let hello = tls_hello_generate(dom);
    if hello.len() > out_cap as usize {
        return 0;
    }
    std::ptr::copy_nonoverlapping(hello.as_ptr(), out_buf, hello.len());
    hello.len() as u32
}

pub fn tls_hello_build_signed(domain: &[u8], secret: &[u8], current_time: i32) -> Vec<u8> {
    let mut hello = tls_hello_generate(domain);
    if hello.len() >= 43 {
        type HmacSha256 = Hmac<Sha256>;
        if let Ok(mut mac) = HmacSha256::new_from_slice(secret) {
            mac.update(&hello);
            let mut digest = mac.finalize().into_bytes();
            let t_bytes = current_time.to_le_bytes();
            for i in 0..4 {
                digest[28 + i] ^= t_bytes[i];
            }
            hello[11..43].copy_from_slice(&digest[0..32]);
        }
    }
    hello
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_tls_hello_build_signed(
    domain: *const u8,
    domain_len: u32,
    secret: *const u8,
    secret_len: u32,
    current_time: i32,
    out_buf: *mut u8,
    out_cap: u32,
) -> u32 {
    if out_buf.is_null() {
        return 0;
    }
    let dom = if domain.is_null() || domain_len == 0 {
        &[]
    } else {
        std::slice::from_raw_parts(domain, domain_len as usize)
    };
    let sec = if secret.is_null() || secret_len == 0 {
        &[]
    } else {
        std::slice::from_raw_parts(secret, secret_len as usize)
    };
    let hello = tls_hello_build_signed(dom, sec, current_time);
    if hello.len() > out_cap as usize {
        return 0;
    }
    std::ptr::copy_nonoverlapping(hello.as_ptr(), out_buf, hello.len());
    hello.len() as u32
}

pub fn tls_verify_server_hello(buf: &[u8], client_random: &[u8; 32], secret: &[u8]) -> i32 {
    if buf.len() < 16 {
        return 0;
    }
    if &buf[0..3] != b"\x16\x03\x03" {
        return -1;
    }
    let len1 = u16::from_be_bytes([buf[3], buf[4]]) as usize;
    if len1 > 65536 - 5 {
        return -1;
    }
    if buf.len() < 5 + len1 + 11 {
        return 0;
    }
    if &buf[5 + len1..5 + len1 + 9] != b"\x14\x03\x03\x00\x01\x01\x17\x03\x03" {
        return -1;
    }
    let len2 = u16::from_be_bytes([buf[5 + 9 + len1], buf[5 + 10 + len1]]) as usize;
    if len2 > 65536 - len1 - 5 - 11 {
        return -1;
    }
    if buf.len() < len2 + len1 + 5 + 11 {
        return 0;
    }
    let server_random = &buf[11..43];
    type HmacSha256 = Hmac<Sha256>;
    let Ok(mut mac) = HmacSha256::new_from_slice(secret) else {
        return -2;
    };
    mac.update(client_random);
    mac.update(&buf[0..11]);
    mac.update(&[0u8; 32]);
    mac.update(&buf[43..]);
    let expected = mac.finalize().into_bytes();
    if expected.as_slice() == server_random {
        1
    } else {
        -2
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_tls_verify_server_hello(
    buf: *const u8,
    buf_len: u32,
    client_random_32: *const u8,
    secret: *const u8,
    secret_len: u32,
) -> i32 {
    if buf.is_null() || client_random_32.is_null() {
        return -1;
    }
    let slice = std::slice::from_raw_parts(buf, buf_len as usize);
    let cr: &[u8; 32] = &*(client_random_32 as *const [u8; 32]);
    let sec = if secret.is_null() || secret_len == 0 {
        &[]
    } else {
        std::slice::from_raw_parts(secret, secret_len as usize)
    };
    tls_verify_server_hello(slice, cr, sec)
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_tgnet_ConnectionsManager_nativeTestGenerateClientHello<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    domain: JString<'local>,
) -> jbyteArray {
    let domain_str = if domain.is_null() {
        String::new()
    } else {
        match env.get_string(&domain) {
            Ok(s) => s.to_string_lossy().into_owned(),
            Err(_) => String::new(),
        }
    };
    let hello = tls_hello_generate(domain_str.as_bytes());
    match env.byte_array_from_slice(&hello) {
        Ok(arr) => arr.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
