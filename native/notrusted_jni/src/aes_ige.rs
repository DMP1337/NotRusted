use aes::Aes256;
use cipher::{generic_array::GenericArray, BlockDecrypt, BlockEncrypt, KeyInit};
#[cfg(not(test))]
use core::ffi::{c_int, c_void};

#[inline]
pub fn aes_ige_in_place_with<F>(buf: &mut [u8], iv: &mut [u8; 32], encrypt: bool, mut block_op: F)
where
    F: FnMut(&mut [u8; 16]),
{
    if buf.is_empty() || buf.len() % 16 != 0 {
        return;
    }
    let mut iv1 = [0u8; 16];
    let mut iv2 = [0u8; 16];
    iv1.copy_from_slice(&iv[0..16]);
    iv2.copy_from_slice(&iv[16..32]);

    for chunk in buf.chunks_exact_mut(16) {
        let mut inp = [0u8; 16];
        inp.copy_from_slice(chunk);

        if encrypt {
            let mut tmp = [0u8; 16];
            for i in 0..16 {
                tmp[i] = inp[i] ^ iv1[i];
            }
            block_op(&mut tmp);
            for i in 0..16 {
                tmp[i] ^= iv2[i];
            }
            chunk.copy_from_slice(&tmp);
            iv1 = tmp;
            iv2 = inp;
        } else {
            let mut tmp = [0u8; 16];
            for i in 0..16 {
                tmp[i] = inp[i] ^ iv2[i];
            }
            block_op(&mut tmp);
            for i in 0..16 {
                tmp[i] ^= iv1[i];
            }
            chunk.copy_from_slice(&tmp);
            iv1 = inp;
            iv2 = tmp;
        }
    }

    iv[0..16].copy_from_slice(&iv1);
    iv[16..32].copy_from_slice(&iv2);
}

#[inline]
pub fn aes_ige_out_of_place_with<F>(
    input: &[u8],
    output: &mut [u8],
    iv: &mut [u8; 32],
    encrypt: bool,
    mut block_op: F,
) where
    F: FnMut(&mut [u8; 16]),
{
    if input.len() != output.len() || input.is_empty() || input.len() % 16 != 0 {
        return;
    }
    let mut iv1 = [0u8; 16];
    let mut iv2 = [0u8; 16];
    iv1.copy_from_slice(&iv[0..16]);
    iv2.copy_from_slice(&iv[16..32]);

    for (in_chunk, out_chunk) in input.chunks_exact(16).zip(output.chunks_exact_mut(16)) {
        let mut inp = [0u8; 16];
        inp.copy_from_slice(in_chunk);

        if encrypt {
            let mut tmp = [0u8; 16];
            for i in 0..16 {
                tmp[i] = inp[i] ^ iv1[i];
            }
            block_op(&mut tmp);
            for i in 0..16 {
                tmp[i] ^= iv2[i];
            }
            out_chunk.copy_from_slice(&tmp);
            iv1 = tmp;
            iv2 = inp;
        } else {
            let mut tmp = [0u8; 16];
            for i in 0..16 {
                tmp[i] = inp[i] ^ iv2[i];
            }
            block_op(&mut tmp);
            for i in 0..16 {
                tmp[i] ^= iv1[i];
            }
            out_chunk.copy_from_slice(&tmp);
            iv1 = inp;
            iv2 = tmp;
        }
    }

    iv[0..16].copy_from_slice(&iv1);
    iv[16..32].copy_from_slice(&iv2);
}

pub fn aes256_ige_in_place(buf: &mut [u8], key: &[u8; 32], iv: &mut [u8; 32], encrypt: bool) {
    let cipher = Aes256::new(GenericArray::from_slice(key));
    if encrypt {
        aes_ige_in_place_with(buf, iv, true, |block| {
            cipher.encrypt_block(GenericArray::from_mut_slice(block));
        });
    } else {
        aes_ige_in_place_with(buf, iv, false, |block| {
            cipher.decrypt_block(GenericArray::from_mut_slice(block));
        });
    }
}

#[cfg(not(test))]
extern "C" {
    fn AES_encrypt(input: *const u8, output: *mut u8, key: *const c_void);
    fn AES_decrypt(input: *const u8, output: *mut u8, key: *const c_void);
}

/// Drop-in replacement for OpenSSL `AES_ige_encrypt` used by `tgnet/Datacenter.cpp`.
#[cfg(not(test))]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn AES_ige_encrypt(
    input: *const u8,
    output: *mut u8,
    length: usize,
    key: *const c_void,
    ivec: *mut u8,
    enc: c_int,
) {
    if input.is_null() || output.is_null() || key.is_null() || ivec.is_null() {
        return;
    }
    if length == 0 || length % 16 != 0 || (enc != 0 && enc != 1) {
        return;
    }
    let encrypt = enc == 1;
    let iv_slice = core::slice::from_raw_parts_mut(ivec, 32);
    let mut iv = [0u8; 32];
    iv.copy_from_slice(iv_slice);

    let block_op = |block: &mut [u8; 16]| {
        if encrypt {
            AES_encrypt(block.as_ptr(), block.as_mut_ptr(), key);
        } else {
            AES_decrypt(block.as_ptr(), block.as_mut_ptr(), key);
        }
    };

    if input as *const u8 == output as *const u8 {
        let buf = core::slice::from_raw_parts_mut(output, length);
        aes_ige_in_place_with(buf, &mut iv, encrypt, block_op);
    } else {
        let in_slice = core::slice::from_raw_parts(input, length);
        let out_slice = core::slice::from_raw_parts_mut(output, length);
        aes_ige_out_of_place_with(in_slice, out_slice, &mut iv, encrypt, block_op);
    }

    iv_slice.copy_from_slice(&iv);
}
