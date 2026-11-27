use crate::aes_ige::aes256_ige_in_place;
use crate::crypto_utils::{
    aes256_cbc_in_place, aes256_ctr128_in_place, aes256_ctr_file_offset, pbkdf2_hmac_sha512,
};
use crate::fs_utils::{get_last_usage_file_time, listdir, readlink_fd, readlink_path};
use jni::objects::{JByteArray, JClass, JObject, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_ABORT};
use jni::JNIEnv;
use std::path::Path;

fn read_bytes<'local, 'obj>(env: &mut JNIEnv<'local>, arr: &JByteArray<'obj>) -> Option<Vec<u8>> {
    if arr.is_null() {
        return None;
    }
    env.convert_byte_array(arr).ok()
}

fn write_bytes_region<'local, 'obj>(
    env: &mut JNIEnv<'local>,
    arr: &JByteArray<'obj>,
    start: usize,
    data: &[u8],
) {
    if arr.is_null() || data.is_empty() {
        return;
    }
    let signed: &[i8] = unsafe { core::slice::from_raw_parts(data.as_ptr() as *const i8, data.len()) };
    let _ = env.set_byte_array_region(arr, start as jint, signed);
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_aesIgeEncryption(
    mut env: JNIEnv,
    _class: JClass,
    buffer: JObject,
    key: JByteArray,
    iv: JByteArray,
    encrypt: jboolean,
    offset: jint,
    length: jint,
) {
    if buffer.is_null() || offset < 0 || length <= 0 {
        return;
    }
    let Ok(base_ptr) = env.get_direct_buffer_address((&buffer).into()) else {
        return;
    };
    if base_ptr.is_null() {
        return;
    }
    let Some(key_vec) = read_bytes(&mut env, &key) else {
        return;
    };
    let Some(iv_vec) = read_bytes(&mut env, &iv) else {
        return;
    };
    if key_vec.len() < 32 || iv_vec.len() < 32 {
        return;
    }
    let key_arr: [u8; 32] = key_vec[0..32].try_into().unwrap();
    let mut iv_arr: [u8; 32] = iv_vec[0..32].try_into().unwrap();
    let slice = core::slice::from_raw_parts_mut(base_ptr.add(offset as usize), length as usize);
    aes256_ige_in_place(slice, &key_arr, &mut iv_arr, encrypt != 0);
    write_bytes_region(&mut env, &iv, 0, &iv_arr);
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_aesIgeEncryptionByteArray(
    mut env: JNIEnv,
    _class: JClass,
    buffer: JByteArray,
    key: JByteArray,
    iv: JByteArray,
    encrypt: jboolean,
    _offset: jint,
    length: jint,
) {
    if length <= 0 {
        return;
    }
    let Some(mut buf_vec) = read_bytes(&mut env, &buffer) else {
        return;
    };
    let Some(key_vec) = read_bytes(&mut env, &key) else {
        return;
    };
    let Some(iv_vec) = read_bytes(&mut env, &iv) else {
        return;
    };
    let len = length as usize;
    if buf_vec.len() < len || key_vec.len() < 32 || iv_vec.len() < 32 {
        return;
    }
    let key_arr: [u8; 32] = key_vec[0..32].try_into().unwrap();
    let mut iv_arr: [u8; 32] = iv_vec[0..32].try_into().unwrap();
    aes256_ige_in_place(&mut buf_vec[0..len], &key_arr, &mut iv_arr, encrypt != 0);
    write_bytes_region(&mut env, &iv, 0, &iv_arr);
    write_bytes_region(&mut env, &buffer, 0, &buf_vec[0..len]);
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_pbkdf2(
    mut env: JNIEnv,
    _class: JClass,
    password: JByteArray,
    salt: JByteArray,
    dst: JByteArray,
    iterations: jint,
) -> jint {
    if iterations <= 0 {
        return 0;
    }
    let Some(pwd_vec) = read_bytes(&mut env, &password) else {
        return 0;
    };
    let Some(salt_vec) = read_bytes(&mut env, &salt) else {
        return 0;
    };
    let Ok(dst_len) = env.get_array_length(&dst) else {
        return 0;
    };
    if dst_len < 0 {
        return 0;
    }
    let mut dst_vec = vec![0u8; dst_len as usize];
    let res = pbkdf2_hmac_sha512(&pwd_vec, &salt_vec, iterations as u32, &mut dst_vec);
    write_bytes_region(&mut env, &dst, 0, &dst_vec);
    res
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_aesCtrDecryption(
    mut env: JNIEnv,
    _class: JClass,
    buffer: JObject,
    key: JByteArray,
    iv: JByteArray,
    offset: jint,
    length: jint,
) {
    if buffer.is_null() || offset < 0 || length <= 0 {
        return;
    }
    let Ok(base_ptr) = env.get_direct_buffer_address((&buffer).into()) else {
        return;
    };
    if base_ptr.is_null() {
        return;
    }
    let Some(key_vec) = read_bytes(&mut env, &key) else {
        return;
    };
    let Some(iv_vec) = read_bytes(&mut env, &iv) else {
        return;
    };
    if key_vec.len() < 32 || iv_vec.len() < 16 {
        return;
    }
    let key_arr: [u8; 32] = key_vec[0..32].try_into().unwrap();
    let mut iv_arr: [u8; 16] = iv_vec[0..16].try_into().unwrap();
    let mut ecount = [0u8; 16];
    let mut num = 0usize;
    let slice = core::slice::from_raw_parts_mut(base_ptr.add(offset as usize), length as usize);
    aes256_ctr128_in_place(slice, &key_arr, &mut iv_arr, &mut ecount, &mut num);
    let _ = JNI_ABORT;
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_aesCtrDecryptionByteArray(
    mut env: JNIEnv,
    _class: JClass,
    buffer: JByteArray,
    key: JByteArray,
    iv: JByteArray,
    offset: jint,
    length: jlong,
    file_offset: jint,
) {
    if offset < 0 || length <= 0 {
        return;
    }
    let Some(mut buf_vec) = read_bytes(&mut env, &buffer) else {
        return;
    };
    let Some(key_vec) = read_bytes(&mut env, &key) else {
        return;
    };
    let Some(iv_vec) = read_bytes(&mut env, &iv) else {
        return;
    };
    let off = offset as usize;
    let len = length as usize;
    if off.saturating_add(len) > buf_vec.len() || key_vec.len() < 32 || iv_vec.len() < 16 {
        return;
    }
    let key_arr: [u8; 32] = key_vec[0..32].try_into().unwrap();
    let mut iv_arr: [u8; 16] = iv_vec[0..16].try_into().unwrap();
    aes256_ctr_file_offset(&mut buf_vec[off..off + len], &key_arr, &mut iv_arr, file_offset);
    write_bytes_region(&mut env, &buffer, off, &buf_vec[off..off + len]);
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_aesCbcEncryptionByteArray(
    mut env: JNIEnv,
    _class: JClass,
    buffer: JByteArray,
    key: JByteArray,
    iv: JByteArray,
    _offset: jint,
    length: jint,
    file_offset: jint,
    encrypt: jint,
) {
    if length <= 0 {
        return;
    }
    let Some(mut buf_vec) = read_bytes(&mut env, &buffer) else {
        return;
    };
    let Some(key_vec) = read_bytes(&mut env, &key) else {
        return;
    };
    let Some(iv_vec) = read_bytes(&mut env, &iv) else {
        return;
    };
    let len = length as usize;
    if buf_vec.len() < len || key_vec.len() < 32 || iv_vec.len() < 16 {
        return;
    }
    let key_arr: [u8; 32] = key_vec[0..32].try_into().unwrap();
    let mut iv_arr: [u8; 16] = iv_vec[0..16].try_into().unwrap();
    if encrypt == 0 && file_offset != 0 {
        let o = (file_offset + 15) / 16;
        iv_arr[12..16].copy_from_slice(&o.to_be_bytes());
    }
    aes256_cbc_in_place(&mut buf_vec[0..len], &key_arr, &mut iv_arr, encrypt != 0);
    write_bytes_region(&mut env, &buffer, 0, &buf_vec[0..len]);
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_aesCbcEncryption(
    mut env: JNIEnv,
    _class: JClass,
    buffer: JObject,
    key: JByteArray,
    iv: JByteArray,
    offset: jint,
    length: jint,
    encrypt: jint,
) {
    if buffer.is_null() || offset < 0 || length <= 0 {
        return;
    }
    let Ok(base_ptr) = env.get_direct_buffer_address((&buffer).into()) else {
        return;
    };
    if base_ptr.is_null() {
        return;
    }
    let Some(key_vec) = read_bytes(&mut env, &key) else {
        return;
    };
    let Some(iv_vec) = read_bytes(&mut env, &iv) else {
        return;
    };
    if key_vec.len() < 32 || iv_vec.len() < 16 {
        return;
    }
    let key_arr: [u8; 32] = key_vec[0..32].try_into().unwrap();
    let mut iv_arr: [u8; 16] = iv_vec[0..16].try_into().unwrap();
    let slice = core::slice::from_raw_parts_mut(base_ptr.add(offset as usize), length as usize);
    aes256_cbc_in_place(slice, &key_arr, &mut iv_arr, encrypt != 0);
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_getDirSize(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
    doc_type: jint,
    subdirs: jboolean,
) -> jlong {
    let Ok(p) = env.get_string(&path) else {
        return 0;
    };
    let s: String = p.into();
    listdir(Path::new(&s), 0, doc_type, 0, subdirs != 0)
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_getLastUsageFileTime(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jlong {
    let Ok(p) = env.get_string(&path) else {
        return 0;
    };
    let s: String = p.into();
    get_last_usage_file_time(Path::new(&s))
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_clearDir(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
    doc_type: jint,
    time: jlong,
    subdirs: jboolean,
) {
    let Ok(p) = env.get_string(&path) else {
        return;
    };
    let s: String = p.into();
    listdir(Path::new(&s), 1, doc_type, time, subdirs != 0);
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_readlink(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jstring {
    let Ok(p) = env.get_string(&path) else {
        return core::ptr::null_mut();
    };
    let s: String = p.into();
    match readlink_path(&s) {
        Some(target) => env
            .new_string(&target)
            .map(|js| js.into_raw())
            .unwrap_or(core::ptr::null_mut()),
        None => core::ptr::null_mut(),
    }
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_readlinkFd(
    env: JNIEnv,
    _class: JClass,
    fd: jint,
) -> jstring {
    match readlink_fd(fd) {
        Some(target) => env
            .new_string(&target)
            .map(|js| js.into_raw())
            .unwrap_or(core::ptr::null_mut()),
        None => core::ptr::null_mut(),
    }
}
