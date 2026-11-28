use flate2::read::GzDecoder;
use std::fs;
use std::io::Read;

const MAX_LOTTIE_BYTES: usize = 16 * 1024 * 1024;

pub fn to_tlottie_fitz(modifier: i32) -> u32 {
    match modifier {
        12 => 1,
        3 => 2,
        4 => 3,
        5 => 4,
        6 => 5,
        _ => 0,
    }
}

pub fn normalize_prefix(prefix: &str) -> &str {
    if let Some(stripped) = prefix.strip_suffix(".**") {
        stripped
    } else if let Some(stripped) = prefix.strip_suffix("**") {
        stripped
    } else {
        prefix
    }
}

pub fn read_lottie_file(path: &str) -> Option<Vec<u8>> {
    let raw = fs::read(path).ok()?;
    if raw.is_empty() {
        return None;
    }
    if raw.len() >= 2 && raw[0] == 0x1f && raw[1] == 0x8b {
        let mut decoder = GzDecoder::new(&raw[..]);
        let mut out = Vec::with_capacity((raw.len() * 4).min(MAX_LOTTIE_BYTES));
        let mut buf = [0u8; 16 * 1024];
        loop {
            let n = decoder.read(&mut buf).ok()?;
            if n == 0 {
                break;
            }
            if out.len().saturating_add(n) > MAX_LOTTIE_BYTES {
                return None;
            }
            out.extend_from_slice(&buf[..n]);
        }
        if out.is_empty() { None } else { Some(out) }
    } else {
        Some(raw)
    }
}

#[cfg(not(test))]
mod jni_impl {
    use super::{normalize_prefix, read_lottie_file, to_tlottie_fitz};
    use core::ffi::{c_int, c_void};
    use jni::objects::{JClass, JIntArray, JObject, JObjectArray, JString};
    use jni::sys::{jboolean, jint, jlong};
    use jni::JNIEnv;

    const DEFAULT_CURVE_TOLERANCE: f32 = 0.125;
    const TLOTTIE_CHANNEL_RGBA: u32 = 0;
    const TLOTTIE_OK: i32 = 0;
    const ANDROID_BITMAP_RESULT_SUCCESS: c_int = 0;
    const ANDROID_BITMAP_FORMAT_RGBA_8888: i32 = 1;
    const ANDROID_BITMAP_FORMAT_A_8: i32 = 8;

    #[repr(C)]
    struct TLottieInstance {
        _private: [u8; 0],
    }

    #[repr(C)]
    struct TLottieLayerColorReplacement {
        layer_name_prefix: *const u8,
        layer_name_prefix_len: usize,
        color: u32,
    }

    #[repr(C)]
    struct TLottieColorReplacement {
        source_color: u32,
        target_color: u32,
    }

    #[repr(C)]
    #[derive(Default)]
    struct AndroidBitmapInfo {
        width: u32,
        height: u32,
        stride: u32,
        format: i32,
        flags: u32,
    }

    extern "C" {
        fn tlottie_new_with_options(
            json_ptr: *const u8,
            json_len: usize,
            fitz_modifier: u32,
            replacements: *const TLottieLayerColorReplacement,
            replacements_len: usize,
            color_replacements: *const TLottieColorReplacement,
            color_replacements_len: usize,
            channel_order: u32,
        ) -> *mut TLottieInstance;
        fn tlottie_drop(renderer: *mut TLottieInstance);
        fn tlottie_frame_rate(renderer: *const TLottieInstance) -> f32;
        fn tlottie_frame_count(renderer: *const TLottieInstance) -> u32;
        fn tlottie_render_with_options(
            renderer: *mut TLottieInstance,
            frame: f32,
            width: u32,
            height: u32,
            out: *mut u32,
            out_len: usize,
            antialias: u32,
            curve_tolerance: f32,
            clear: u32,
        ) -> i32;
        fn tlottie_render_alpha8_with_options(
            renderer: *mut TLottieInstance,
            frame: f32,
            width: u32,
            height: u32,
            out: *mut u8,
            out_len: usize,
            antialias: u32,
            curve_tolerance: f32,
            clear: u32,
        ) -> i32;

        fn AndroidBitmap_getInfo(
            env: *mut c_void,
            jbitmap: *mut c_void,
            info: *mut c_void,
        ) -> c_int;
        fn AndroidBitmap_lockPixels(
            env: *mut c_void,
            jbitmap: *mut c_void,
            addr_ptr: *mut *mut c_void,
        ) -> c_int;
        fn AndroidBitmap_unlockPixels(env: *mut c_void, jbitmap: *mut c_void) -> c_int;
    }

    fn read_layer_colors(
        env: &mut JNIEnv,
        names: &JObjectArray,
        colors: &JIntArray,
    ) -> (Vec<String>, Vec<TLottieLayerColorReplacement>) {
        let mut owned = Vec::new();
        let mut values = Vec::new();
        if names.is_null() || colors.is_null() {
            return (owned, values);
        }
        let Ok(n_len) = env.get_array_length(names) else {
            return (owned, values);
        };
        let Ok(c_len) = env.get_array_length(colors) else {
            return (owned, values);
        };
        let count = n_len.min(c_len).max(0) as usize;
        if count == 0 {
            return (owned, values);
        }
        let mut color_buf = vec![0i32; count];
        if env.get_int_array_region(colors, 0, &mut color_buf).is_err() {
            return (owned, values);
        }
        owned.reserve(count);
        let mut selected_colors = Vec::with_capacity(count);
        for i in 0..count {
            let Ok(obj) = env.get_object_array_element(names, i as jint) else {
                continue;
            };
            if obj.is_null() {
                continue;
            }
            let jstr = JString::from(obj);
            if let Ok(s) = env.get_string(&jstr) {
                let raw: String = s.into();
                owned.push(normalize_prefix(&raw).to_string());
                selected_colors.push(color_buf[i] as u32);
            };
        }
        for (s, c) in owned.iter().zip(selected_colors.into_iter()) {
            values.push(TLottieLayerColorReplacement {
                layer_name_prefix: s.as_ptr(),
                layer_name_prefix_len: s.len(),
                color: c,
            });
        }
        (owned, values)
    }

    fn read_color_replacements(
        env: &mut JNIEnv,
        replacements: &JIntArray,
    ) -> Vec<TLottieColorReplacement> {
        let mut out = Vec::new();
        if replacements.is_null() {
            return out;
        }
        let Ok(len) = env.get_array_length(replacements) else {
            return out;
        };
        if len <= 1 {
            return out;
        }
        let mut buf = vec![0i32; len as usize];
        if env.get_int_array_region(replacements, 0, &mut buf).is_err() {
            return out;
        }
        for pair in buf.chunks_exact(2) {
            out.push(TLottieColorReplacement {
                source_color: (pair[0] as u32) & 0x00ff_ffff,
                target_color: (pair[1] as u32) & 0x00ff_ffff,
            });
        }
        out
    }

    unsafe fn create_and_validate(
        env: &mut JNIEnv,
        bytes: &[u8],
        data: &JIntArray,
        color_replacement: &JIntArray,
        fitz_modifier: jint,
        layer_names: &JObjectArray,
        layer_values: &JIntArray,
    ) -> jlong {
        if bytes.is_empty() {
            return 0;
        }
        let (_owned_prefixes, layer_reps) = read_layer_colors(env, layer_names, layer_values);
        let color_reps = read_color_replacements(env, color_replacement);
        let instance = tlottie_new_with_options(
            bytes.as_ptr(),
            bytes.len(),
            to_tlottie_fitz(fitz_modifier),
            layer_reps.as_ptr(),
            layer_reps.len(),
            color_reps.as_ptr(),
            color_reps.len(),
            TLOTTIE_CHANNEL_RGBA,
        );
        if instance.is_null() {
            return 0;
        }
        let frame_count = tlottie_frame_count(instance);
        let fps = tlottie_frame_rate(instance) as i32;
        if fps <= 0 || fps > 60 || frame_count > 600 {
            tlottie_drop(instance);
            return 0;
        }
        if !data.is_null() {
            if let Ok(d_len) = env.get_array_length(data) {
                if d_len >= 3 {
                    let meta = [frame_count as jint, fps as jint, 0];
                    let _ = env.set_int_array_region(data, 0, &meta);
                }
            }
        }
        instance as usize as jlong
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_ui_Components_RLottieNative_nCreate(
        mut env: JNIEnv,
        _class: JClass,
        src: JString,
        json: JString,
        data: JIntArray,
        color_replacement: JIntArray,
        fitz_modifier: jint,
        layer_names: JObjectArray,
        layer_colors: JIntArray,
    ) -> jlong {
        let input: Option<Vec<u8>> = if !json.is_null() {
            env.get_string(&json).ok().map(|s| String::from(s).into_bytes())
        } else if !src.is_null() {
            env.get_string(&src)
                .ok()
                .and_then(|s| read_lottie_file(&String::from(s)))
        } else {
            None
        };
        let Some(bytes) = input else {
            return 0;
        };
        create_and_validate(
            &mut env,
            &bytes,
            &data,
            &color_replacement,
            fitz_modifier,
            &layer_names,
            &layer_colors,
        )
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_ui_Components_RLottieNative_nCreateWithJson(
        mut env: JNIEnv,
        _class: JClass,
        json: JString,
        data: JIntArray,
        color_replacement: JIntArray,
        layer_names: JObjectArray,
        layer_colors: JIntArray,
    ) -> jlong {
        if json.is_null() {
            return 0;
        }
        let Ok(s) = env.get_string(&json) else {
            return 0;
        };
        let bytes = String::from(s).into_bytes();
        create_and_validate(
            &mut env,
            &bytes,
            &data,
            &color_replacement,
            0,
            &layer_names,
            &layer_colors,
        )
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_ui_Components_RLottieNative_nDestroy(
        _env: JNIEnv,
        _class: JClass,
        ptr: jlong,
    ) {
        if ptr != 0 {
            tlottie_drop(ptr as usize as *mut TLottieInstance);
        }
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_ui_Components_RLottieNative_nGetFrame(
        env: JNIEnv,
        _class: JClass,
        ptr: jlong,
        frame: jint,
        bitmap: JObject,
        clear: jboolean,
    ) -> jint {
        if ptr == 0 || bitmap.is_null() {
            return 0;
        }
        let instance = ptr as usize as *mut TLottieInstance;
        let raw_env = env.get_raw() as *mut c_void;
        let raw_bmp = bitmap.as_raw() as *mut c_void;
        let mut info = AndroidBitmapInfo::default();
        if AndroidBitmap_getInfo(raw_env, raw_bmp, &mut info as *mut _ as *mut c_void) != ANDROID_BITMAP_RESULT_SUCCESS {
            return 0;
        }
        if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 && info.format != ANDROID_BITMAP_FORMAT_A_8 {
            return 0;
        }
        let mut raw_pixels: *mut c_void = core::ptr::null_mut();
        if AndroidBitmap_lockPixels(raw_env, raw_bmp, &mut raw_pixels) < 0 || raw_pixels.is_null() {
            return 0;
        }

        let w = info.width as usize;
        let h = info.height as usize;
        let stride = info.stride as usize;
        let count = w * h;
        let clear_flag = if clear != 0 { 1u32 } else { 0u32 };

        let result = if info.format == ANDROID_BITMAP_FORMAT_A_8 {
            let mut temp = Vec::new();
            let alpha_ptr = if stride != w {
                temp.resize(count, 0u8);
                if clear == 0 {
                    let src = raw_pixels as *const u8;
                    for y in 0..h {
                        core::ptr::copy_nonoverlapping(src.add(y * stride), temp.as_mut_ptr().add(y * w), w);
                    }
                }
                temp.as_mut_ptr()
            } else {
                raw_pixels as *mut u8
            };
            let res = tlottie_render_alpha8_with_options(
                instance,
                frame as f32,
                info.width,
                info.height,
                alpha_ptr,
                count,
                1,
                DEFAULT_CURVE_TOLERANCE,
                clear_flag,
            );
            if res == TLOTTIE_OK && !temp.is_empty() {
                let dst = raw_pixels as *mut u8;
                for y in 0..h {
                    core::ptr::copy_nonoverlapping(temp.as_ptr().add(y * w), dst.add(y * stride), w);
                }
            }
            res
        } else {
            let mut temp = Vec::<u32>::new();
            let pixels_ptr = if stride != w * 4 {
                temp.resize(count, 0u32);
                if clear == 0 {
                    let src = raw_pixels as *const u8;
                    for y in 0..h {
                        core::ptr::copy_nonoverlapping(
                            src.add(y * stride) as *const u32,
                            temp.as_mut_ptr().add(y * w),
                            w,
                        );
                    }
                }
                temp.as_mut_ptr()
            } else {
                raw_pixels as *mut u32
            };
            let res = tlottie_render_with_options(
                instance,
                frame as f32,
                info.width,
                info.height,
                pixels_ptr,
                count,
                1,
                DEFAULT_CURVE_TOLERANCE,
                clear_flag,
            );
            if res == TLOTTIE_OK && !temp.is_empty() {
                let dst = raw_pixels as *mut u8;
                for y in 0..h {
                    core::ptr::copy_nonoverlapping(
                        temp.as_ptr().add(y * w),
                        dst.add(y * stride) as *mut u32,
                        w,
                    );
                }
            }
            res
        };

        AndroidBitmap_unlockPixels(raw_env, raw_bmp);
        if result == TLOTTIE_OK { frame } else { -5 }
    }
}
