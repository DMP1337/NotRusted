use aes::Aes256;
use cipher::{generic_array::GenericArray, BlockDecrypt, BlockEncrypt, KeyInit};
use hmac::{Hmac, Mac};
use sha2::Sha512;

type HmacSha512 = Hmac<Sha512>;

pub fn aes256_cbc_in_place(buf: &mut [u8], key: &[u8; 32], iv: &mut [u8; 16], encrypt: bool) {
    if buf.is_empty() || buf.len() % 16 != 0 {
        return;
    }
    let cipher = Aes256::new(GenericArray::from_slice(key));
    if encrypt {
        for chunk in buf.chunks_exact_mut(16) {
            for i in 0..16 {
                chunk[i] ^= iv[i];
            }
            cipher.encrypt_block(GenericArray::from_mut_slice(chunk));
            iv.copy_from_slice(chunk);
        }
    } else {
        for chunk in buf.chunks_exact_mut(16) {
            let mut next_iv = [0u8; 16];
            next_iv.copy_from_slice(chunk);
            cipher.decrypt_block(GenericArray::from_mut_slice(chunk));
            for i in 0..16 {
                chunk[i] ^= iv[i];
            }
            *iv = next_iv;
        }
    }
}

#[inline]
fn ctr128_inc(counter: &mut [u8; 16]) {
    let mut n = 16usize;
    while n > 0 {
        n -= 1;
        let (next, overflow) = counter[n].overflowing_add(1);
        counter[n] = next;
        if !overflow {
            break;
        }
    }
}

pub fn aes256_ctr128_in_place(
    buf: &mut [u8],
    key: &[u8; 32],
    iv: &mut [u8; 16],
    ecount: &mut [u8; 16],
    num: &mut usize,
) {
    let cipher = Aes256::new(GenericArray::from_slice(key));
    let mut n = *num % 16;
    for byte in buf.iter_mut() {
        if n == 0 {
            ecount.copy_from_slice(iv);
            cipher.encrypt_block(GenericArray::from_mut_slice(ecount));
            ctr128_inc(iv);
        }
        *byte ^= ecount[n];
        n = (n + 1) % 16;
    }
    *num = n;
}

pub fn aes256_ctr_file_offset(
    buf: &mut [u8],
    key: &[u8; 32],
    iv: &mut [u8; 16],
    file_offset: i32,
) {
    let cipher = Aes256::new(GenericArray::from_slice(key));
    let mut ecount = [0u8; 16];
    let mut num = (file_offset.rem_euclid(16)) as usize;

    let o1 = file_offset / 16;
    iv[12..16].copy_from_slice(&o1.to_be_bytes());
    ecount.copy_from_slice(iv);
    cipher.encrypt_block(GenericArray::from_mut_slice(&mut ecount));

    let o2 = (file_offset + 15) / 16;
    iv[12..16].copy_from_slice(&o2.to_be_bytes());

    aes256_ctr128_in_place(buf, key, iv, &mut ecount, &mut num);
}

pub fn pbkdf2_hmac_sha512(password: &[u8], salt: &[u8], iterations: u32, dst: &mut [u8]) -> i32 {
    if iterations == 0 {
        return 0;
    }
    if dst.is_empty() {
        return 1;
    }
    let Ok(base_mac) = <HmacSha512 as Mac>::new_from_slice(password) else {
        return 0;
    };

    let mut block_index = 1u32;
    let mut offset = 0usize;
    while offset < dst.len() {
        let mut mac = base_mac.clone();
        mac.update(salt);
        mac.update(&block_index.to_be_bytes());
        let mut u: [u8; 64] = mac.finalize().into_bytes().into();
        let mut t = u;

        for _ in 1..iterations {
            let mut iter_mac = base_mac.clone();
            iter_mac.update(&u);
            u = iter_mac.finalize().into_bytes().into();
            for i in 0..64 {
                t[i] ^= u[i];
            }
        }

        let take = (dst.len() - offset).min(64);
        dst[offset..offset + take].copy_from_slice(&t[..take]);
        offset += take;
        block_index = block_index.wrapping_add(1);
    }
    1
}
