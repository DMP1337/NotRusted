use jni::objects::{JByteBuffer, JClass, JShortArray, JString};
use jni::sys::{jboolean, jbyteArray, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::ffi::{c_char, c_int, c_void, CStr, CString};

#[cfg(target_os = "android")]
extern "C" {
    fn op_test_file(path: *const c_char, error: *mut c_int) -> *mut c_void;
    fn op_test_open(of: *mut c_void) -> c_int;
    fn op_open_file(path: *const c_char, error: *mut c_int) -> *mut c_void;
    fn op_pcm_total(of: *mut c_void, li: c_int) -> i64;
    fn op_read(of: *mut c_void, pcm: *mut i16, buf_size: c_int, li: *mut c_int) -> c_int;
    fn op_free(of: *mut c_void);

    fn rnnoise_get_frame_size() -> c_int;
    fn rnnoise_create(model: *mut c_void) -> *mut c_void;
    fn rnnoise_process_frame(st: *mut c_void, out: *mut f32, in_buf: *const f32) -> f32;
    fn rnnoise_destroy(st: *mut c_void);
}

#[cfg(not(target_os = "android"))]
unsafe fn op_test_file(_path: *const c_char, _error: *mut c_int) -> *mut c_void {
    std::ptr::null_mut()
}
#[cfg(not(target_os = "android"))]
unsafe fn op_test_open(_of: *mut c_void) -> c_int {
    -1
}
#[cfg(not(target_os = "android"))]
unsafe fn op_open_file(_path: *const c_char, _error: *mut c_int) -> *mut c_void {
    std::ptr::null_mut()
}
#[cfg(not(target_os = "android"))]
unsafe fn op_pcm_total(_of: *mut c_void, _li: c_int) -> i64 {
    0
}
#[cfg(not(target_os = "android"))]
unsafe fn op_read(_of: *mut c_void, _pcm: *mut i16, _buf_size: c_int, _li: *mut c_int) -> c_int {
    0
}
#[cfg(not(target_os = "android"))]
unsafe fn op_free(_of: *mut c_void) {}
#[cfg(not(target_os = "android"))]
unsafe fn rnnoise_get_frame_size() -> c_int {
    480
}
#[cfg(not(target_os = "android"))]
unsafe fn rnnoise_create(_model: *mut c_void) -> *mut c_void {
    std::ptr::null_mut()
}
#[cfg(not(target_os = "android"))]
unsafe fn rnnoise_process_frame(_st: *mut c_void, _out: *mut f32, _in_buf: *const f32) -> f32 {
    0.0
}
#[cfg(not(target_os = "android"))]
unsafe fn rnnoise_destroy(_st: *mut c_void) {}

#[inline]
fn set_bits(bytes: &mut [u8], bit_offset: usize, value: u8) {
    let byte_idx = bit_offset / 8;
    let bit_idx = bit_offset % 8;
    let shifted = (value as u16) << bit_idx;
    bytes[byte_idx] |= (shifted & 0xff) as u8;
    if byte_idx + 1 < bytes.len() {
        bytes[byte_idx + 1] |= ((shifted >> 8) & 0xff) as u8;
    }
}

pub fn compute_waveform2(sample_buffer: &[i16]) -> [u8; 63] {
    let mut bytes = [0u8; 63];
    if sample_buffer.is_empty() {
        return bytes;
    }

    const RESULT_SAMPLES: usize = 100;
    let sample_rate = (sample_buffer.len() / RESULT_SAMPLES).max(1);
    let mut samples = [0u16; RESULT_SAMPLES];
    let mut peak_sample: u16 = 0;
    let mut index: usize = 0;

    for (sample_index, &s) in sample_buffer.iter().enumerate() {
        let sample = (s as i32).unsigned_abs() as u16;
        if sample > peak_sample {
            peak_sample = sample;
        }
        if sample_index % sample_rate == 0 {
            if index < RESULT_SAMPLES {
                samples[index] = peak_sample;
                index += 1;
            }
            peak_sample = 0;
        }
    }

    let sum_samples: i64 = samples.iter().map(|&s| s as i64).sum();
    let mut peak = ((sum_samples as f32 * 1.8) / RESULT_SAMPLES as f32) as u16;
    if peak < 2500 {
        peak = 2500;
    }

    for (i, &s) in samples.iter().enumerate() {
        let clamped = s.min(peak);
        let val = ((clamped as i32 * 31) / peak as i32).min(31) as u8;
        set_bits(&mut bytes, i * 5, val & 31);
    }

    bytes
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_MediaController_getWaveform2<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    array: JShortArray<'local>,
    length: jint,
) -> jbyteArray {
    if array.is_null() || length <= 0 {
        return std::ptr::null_mut();
    }

    let len = length as usize;
    let mut sample_buffer = vec![0i16; len];
    if env
        .get_short_array_region(&array, 0, &mut sample_buffer)
        .is_err()
    {
        return std::ptr::null_mut();
    }

    let bytes = compute_waveform2(&sample_buffer);
    match env.byte_array_from_slice(&bytes) {
        Ok(arr) => arr.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_MediaController_isOpusFile<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) -> jint {
    if path.is_null() {
        return 0;
    }
    let path_str = match env.get_string(&path) {
        Ok(s) => s.to_string_lossy().into_owned(),
        Err(_) => return 0,
    };
    let c_path = match CString::new(path_str) {
        Ok(c) => c,
        Err(_) => return 0,
    };

    let mut error: c_int = 0;
    let of = op_test_file(c_path.as_ptr(), &mut error);
    let mut result: jint = 0;
    if !of.is_null() {
        if op_test_open(of) == 0 {
            result = 1;
        }
        op_free(of);
    }
    result
}

struct AudioNoiseSuppressorContext {
    state: *mut c_void,
    frame_size: usize,
    float_buf: Vec<f32>,
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_utils_recorder_audio_AudioNoiseSuppressor_nCreate<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jlong {
    let frame_size = rnnoise_get_frame_size();
    if frame_size <= 0 {
        return 0;
    }
    let state = rnnoise_create(std::ptr::null_mut());
    if state.is_null() {
        return 0;
    }
    let ctx = Box::new(AudioNoiseSuppressorContext {
        state,
        frame_size: frame_size as usize,
        float_buf: vec![0.0f32; frame_size as usize],
    });
    Box::into_raw(ctx) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_utils_recorder_audio_AudioNoiseSuppressor_nProcess<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    ptr: jlong,
    buffer: JByteBuffer<'local>,
    sample_count: jint,
) -> jboolean {
    if ptr == 0 || buffer.is_null() || sample_count < 0 {
        return JNI_FALSE;
    }
    let Ok(raw_ptr) = env.get_direct_buffer_address(&buffer) else {
        return JNI_FALSE;
    };
    let Ok(capacity) = env.get_direct_buffer_capacity(&buffer) else {
        return JNI_FALSE;
    };
    if raw_ptr.is_null() || capacity < (sample_count as usize) * std::mem::size_of::<i16>() {
        return JNI_FALSE;
    }

    let ctx = &mut *(ptr as *mut AudioNoiseSuppressorContext);
    let total = sample_count as usize;
    let samples = std::slice::from_raw_parts_mut(raw_ptr as *mut i16, total);

    let mut offset = 0usize;
    while offset < total {
        let block = (total - offset).min(ctx.frame_size);
        for i in 0..block {
            ctx.float_buf[i] = samples[offset + i] as f32;
        }
        if block < ctx.frame_size {
            ctx.float_buf[block..ctx.frame_size].fill(0.0);
        }

        rnnoise_process_frame(
            ctx.state,
            ctx.float_buf.as_mut_ptr(),
            ctx.float_buf.as_ptr(),
        );

        for i in 0..block {
            if !ctx.float_buf[i].is_finite() {
                return JNI_FALSE;
            }
        }
        for i in 0..block {
            let v = ctx.float_buf[i].round().clamp(-32768.0, 32767.0);
            samples[offset + i] = v as i16;
        }

        offset += block;
    }
    JNI_TRUE
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_utils_recorder_audio_AudioNoiseSuppressor_nDestroy<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    ptr: jlong,
) {
    if ptr == 0 {
        return;
    }
    let ctx = Box::from_raw(ptr as *mut AudioNoiseSuppressorContext);
    if !ctx.state.is_null() {
        rnnoise_destroy(ctx.state);
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_MediaController_getWaveform<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) -> jbyteArray {
    if path.is_null() {
        return std::ptr::null_mut();
    }
    let path_str = match env.get_string(&path) {
        Ok(s) => s.to_string_lossy().into_owned(),
        Err(_) => return std::ptr::null_mut(),
    };
    let Ok(c_path) = CString::new(path_str) else {
        return std::ptr::null_mut();
    };

    let mut error: c_int = 0;
    let opus_file = op_open_file(c_path.as_ptr(), &mut error);
    if opus_file.is_null() || error != 0 {
        if !opus_file.is_null() {
            op_free(opus_file);
        }
        return std::ptr::null_mut();
    }

    const RESULT_SAMPLES: usize = 100;
    let total_samples = op_pcm_total(opus_file, -1);
    let sample_rate = ((total_samples / RESULT_SAMPLES as i64).max(1)) as usize;
    let mut samples = [0u16; RESULT_SAMPLES];
    let mut sample_buf = vec![0i16; 64 * 1024];

    let mut sample_index: usize = 0;
    let mut peak_sample: u16 = 0;
    let mut index: usize = 0;
    let mut decode_failed = false;

    loop {
        let read_samples = op_read(
            opus_file,
            sample_buf.as_mut_ptr(),
            sample_buf.len() as c_int,
            std::ptr::null_mut(),
        );
        if read_samples < 0 {
            decode_failed = true;
            break;
        }
        if read_samples == 0 {
            break;
        }
        for &s in &sample_buf[..read_samples as usize] {
            let sample = (s as i32).unsigned_abs() as u16;
            if sample > peak_sample {
                peak_sample = sample;
            }
            if sample_index % sample_rate == 0 {
                if index < RESULT_SAMPLES {
                    samples[index] = peak_sample;
                    index += 1;
                }
                peak_sample = 0;
            }
            sample_index += 1;
        }
    }

    op_free(opus_file);

    if decode_failed {
        return std::ptr::null_mut();
    }

    let sum_samples: i64 = samples.iter().map(|&s| s as i64).sum();
    let mut peak = ((sum_samples as f32 * 1.8) / RESULT_SAMPLES as f32) as u16;
    if peak < 2500 {
        peak = 2500;
    }

    let mut bytes = [0u8; 63];
    for (i, &s) in samples.iter().enumerate() {
        let clamped = s.min(peak);
        let val = ((clamped as i32 * 31) / peak as i32).min(31) as u8;
        set_bits(&mut bytes, i * 5, val & 31);
    }

    match env.byte_array_from_slice(&bytes) {
        Ok(arr) => arr.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_utils_recorder_audio_AudioRecorderNative_nGetWaveform<
    'local,
>(
    env: JNIEnv<'local>,
    class: JClass<'local>,
    path: JString<'local>,
) -> jbyteArray {
    Java_org_telegram_messenger_MediaController_getWaveform(env, class, path)
}

// ============================================================================
// Ogg/Opus Header & Comment Packet Builders (audio.c)
// ============================================================================

pub fn opus_header_to_packet_rust(
    channels: u8,
    preskip: u16,
    input_sample_rate: u32,
    gain: u16,
    channel_mapping: u8,
    nb_streams: u8,
    nb_coupled: u8,
    stream_map: &[u8],
) -> Vec<u8> {
    let mut pkt = Vec::with_capacity(21 + channels as usize);
    pkt.extend_from_slice(b"OpusHead");
    pkt.push(1); // version
    pkt.push(channels);
    pkt.extend_from_slice(&preskip.to_le_bytes());
    pkt.extend_from_slice(&input_sample_rate.to_le_bytes());
    pkt.extend_from_slice(&gain.to_le_bytes());
    pkt.push(channel_mapping);
    if channel_mapping != 0 {
        pkt.push(nb_streams);
        pkt.push(nb_coupled);
        for i in 0..(channels as usize) {
            pkt.push(stream_map.get(i).copied().unwrap_or(0));
        }
    }
    pkt
}

pub fn opus_comment_build_rust(vendor: &str, pad_amount: usize) -> Vec<u8> {
    let vbytes = vendor.as_bytes();
    let base_len = 8 + 4 + vbytes.len() + 4;
    let total_len = if pad_amount > 0 {
        ((base_len + pad_amount + 255) / 255) * 255 - 1
    } else {
        base_len
    };
    let mut buf = Vec::with_capacity(total_len);
    buf.extend_from_slice(b"OpusTags");
    buf.extend_from_slice(&(vbytes.len() as u32).to_le_bytes());
    buf.extend_from_slice(vbytes);
    buf.extend_from_slice(&0u32.to_le_bytes());
    buf.resize(total_len, 0);
    buf
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_opus_header_to_packet(
    channels: c_int,
    preskip: c_int,
    input_sample_rate: u32,
    gain: c_int,
    channel_mapping: c_int,
    nb_streams: c_int,
    nb_coupled: c_int,
    stream_map: *const u8,
    out_packet: *mut u8,
    max_len: c_int,
) -> c_int {
    if out_packet.is_null() || max_len < 19 || channels < 0 || channels > 255 {
        return 0;
    }
    let map_slice = if stream_map.is_null() {
        &[]
    } else {
        std::slice::from_raw_parts(stream_map, channels as usize)
    };
    let pkt = opus_header_to_packet_rust(
        channels as u8,
        preskip as u16,
        input_sample_rate,
        gain as u16,
        channel_mapping as u8,
        nb_streams as u8,
        nb_coupled as u8,
        map_slice,
    );
    if pkt.len() > max_len as usize {
        return 0;
    }
    std::ptr::copy_nonoverlapping(pkt.as_ptr(), out_packet, pkt.len());
    pkt.len() as c_int
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_opus_comment_build(
    vendor: *const c_char,
    pad_amount: usize,
    out_buf: *mut *mut u8,
    out_len: *mut c_int,
) -> c_int {
    if vendor.is_null() || out_buf.is_null() || out_len.is_null() {
        return 0;
    }
    let Ok(vendor_str) = CStr::from_ptr(vendor).to_str() else {
        return 0;
    };
    let buf = opus_comment_build_rust(vendor_str, pad_amount);
    let len = buf.len() as c_int;
    let boxed = buf.into_boxed_slice();
    *out_buf = Box::into_raw(boxed) as *mut u8;
    *out_len = len;
    1
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_opus_comment_free(ptr: *mut u8, len: c_int) {
    if !ptr.is_null() && len > 0 {
        let slice_ptr = std::ptr::slice_from_raw_parts_mut(ptr, len as usize);
        drop(Box::from_raw(slice_ptr));
    }
}
