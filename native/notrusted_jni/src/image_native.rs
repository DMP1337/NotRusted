use jni::objects::{JClass, JFloatArray, JIntArray, JObject};
use jni::sys::{jboolean, jfloat, jint, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::cell::RefCell;
use std::ffi::c_void;
use std::sync::OnceLock;

#[repr(C)]
#[derive(Default)]
struct AndroidBitmapInfo {
    width: u32,
    height: u32,
    stride: u32,
    format: i32,
    flags: u32,
}

const ANDROID_BITMAP_RESULT_SUCCESS: i32 = 0;
const ANDROID_BITMAP_FORMAT_RGBA_8888: i32 = 1;
const ANDROID_BITMAP_FORMAT_RGB_565: i32 = 4;
const ANDROID_BITMAP_FORMAT_RGBA_4444: i32 = 7;
const ANDROID_BITMAP_FORMAT_A_8: i32 = 8;
const ANDROID_BITMAP_FORMAT_RGBA_F16: i32 = 9;
const ANDROID_BITMAP_FORMAT_RGBA_1010102: i32 = 10;
const ANDROID_BITMAP_FLAGS_IS_HARDWARE: u32 = 1 << 31;

#[cfg(target_os = "android")]
mod android_bitmap_ffi {
    use std::ffi::c_void;
    extern "C" {
        pub fn AndroidBitmap_getInfo(
            env: *mut c_void,
            jbitmap: *mut c_void,
            info: *mut c_void,
        ) -> i32;
        pub fn AndroidBitmap_lockPixels(
            env: *mut c_void,
            jbitmap: *mut c_void,
            addr_ptr: *mut *mut c_void,
        ) -> i32;
        pub fn AndroidBitmap_unlockPixels(env: *mut c_void, jbitmap: *mut c_void) -> i32;
        pub fn ARGBScale(
            src_argb: *const u8,
            src_stride_argb: i32,
            src_width: i32,
            src_height: i32,
            dst_argb: *mut u8,
            dst_stride_argb: i32,
            dst_width: i32,
            dst_height: i32,
            filtering: i32,
        ) -> i32;
    }
}

#[cfg(target_os = "android")]
#[allow(non_snake_case)]
unsafe fn AndroidBitmap_getInfo(
    env: *mut jni::sys::JNIEnv,
    jbitmap: jni::sys::jobject,
    info: *mut AndroidBitmapInfo,
) -> i32 {
    android_bitmap_ffi::AndroidBitmap_getInfo(
        env as *mut c_void,
        jbitmap as *mut c_void,
        info as *mut c_void,
    )
}

#[cfg(target_os = "android")]
#[allow(non_snake_case)]
unsafe fn AndroidBitmap_lockPixels(
    env: *mut jni::sys::JNIEnv,
    jbitmap: jni::sys::jobject,
    addr_ptr: *mut *mut c_void,
) -> i32 {
    android_bitmap_ffi::AndroidBitmap_lockPixels(env as *mut c_void, jbitmap as *mut c_void, addr_ptr)
}

#[cfg(target_os = "android")]
#[allow(non_snake_case)]
unsafe fn AndroidBitmap_unlockPixels(
    env: *mut jni::sys::JNIEnv,
    jbitmap: jni::sys::jobject,
) -> i32 {
    android_bitmap_ffi::AndroidBitmap_unlockPixels(env as *mut c_void, jbitmap as *mut c_void)
}

#[cfg(target_os = "android")]
#[allow(non_snake_case)]
unsafe fn ARGBScale(
    src_argb: *const u8,
    src_stride_argb: i32,
    src_width: i32,
    src_height: i32,
    dst_argb: *mut u8,
    dst_stride_argb: i32,
    dst_width: i32,
    dst_height: i32,
    filtering: i32,
) -> i32 {
    android_bitmap_ffi::ARGBScale(
        src_argb,
        src_stride_argb,
        src_width,
        src_height,
        dst_argb,
        dst_stride_argb,
        dst_width,
        dst_height,
        filtering,
    )
}

#[cfg(not(target_os = "android"))]
#[allow(non_snake_case)]
unsafe fn AndroidBitmap_getInfo(
    _env: *mut jni::sys::JNIEnv,
    _jbitmap: jni::sys::jobject,
    _info: *mut AndroidBitmapInfo,
) -> i32 {
    -1
}

#[cfg(not(target_os = "android"))]
#[allow(non_snake_case)]
unsafe fn AndroidBitmap_lockPixels(
    _env: *mut jni::sys::JNIEnv,
    _jbitmap: jni::sys::jobject,
    _addr_ptr: *mut *mut c_void,
) -> i32 {
    -1
}

#[cfg(not(target_os = "android"))]
#[allow(non_snake_case)]
unsafe fn AndroidBitmap_unlockPixels(
    _env: *mut jni::sys::JNIEnv,
    _jbitmap: jni::sys::jobject,
) -> i32 {
    -1
}

#[cfg(not(target_os = "android"))]
#[allow(non_snake_case)]
unsafe fn ARGBScale(
    _src_argb: *const u8,
    _src_stride_argb: i32,
    _src_width: i32,
    _src_height: i32,
    _dst_argb: *mut u8,
    _dst_stride_argb: i32,
    _dst_width: i32,
    _dst_height: i32,
    _filtering: i32,
) -> i32 {
    -1
}

#[inline]
fn unpack_rgba(p: &[u8]) -> u64 {
    (p[0] as u64)
        | ((p[1] as u64) << 16)
        | ((p[2] as u64) << 32)
        | ((p[3] as u64) << 48)
}

#[inline]
fn unpack_rgb565(p: &[u8]) -> u64 {
    let ps = u16::from_ne_bytes([p[0], p[1]]) as u64;
    let r = (((ps & 0xF800) >> 11) * 255) / 31;
    let g = (((ps & 0x07E0) >> 5) * 255) / 63;
    let b = ((ps & 0x001F) * 255) / 31;
    r | (g << 16) | (b << 32)
}

#[inline]
fn write_pixel(pix: &mut [u8], offset: usize, res: i64, is_565: bool) {
    if is_565 {
        let r = ((res & 0xff) >> 3) as u16;
        let g = (((res >> 16) & 0xff) >> 2) as u16;
        let b = (((res >> 32) & 0xff) >> 3) as u16;
        let packed = (r << 11) | (g << 5) | b;
        let bytes = packed.to_ne_bytes();
        pix[offset] = bytes[0];
        pix[offset + 1] = bytes[1];
    } else {
        pix[offset] = res as u8;
        pix[offset + 1] = (res >> 16) as u8;
        pix[offset + 2] = (res >> 32) as u8;
        pix[offset + 3] = (res >> 48) as u8;
    }
}

pub fn fast_blur_impl(
    w: i32,
    h: i32,
    stride: i32,
    pix: &mut [u8],
    radius: i32,
    is_more: bool,
    is_565: bool,
) {
    if w <= 0 || h <= 0 || stride <= 0 {
        return;
    }
    let shift: u32 = if is_more {
        6
    } else {
        match radius {
            1 => 2,
            3 => 4,
            7 => 6,
            15 => 8,
            _ => return,
        }
    };

    let bpp = if is_565 { 2 } else { 4 };
    let r1 = radius + 1;
    let div = radius * 2 + 1;
    if radius > 15 || div >= w || div >= h || w * h > 150 * 150 || stride > w * bpp {
        return;
    }

    let wu = w as usize;
    let hu = h as usize;
    let su = stride as usize;
    let bpp_u = bpp as usize;
    let r1_u = r1 as usize;
    let rad_u = radius as usize;

    let mut rgb = vec![0u64; wu * hu];
    let we = wu - r1_u;
    let init_weight = ((r1 * (r1 + 1)) >> 1) as u64;

    let mut yw = 0usize;
    for y in 0..hu {
        let cur0 = if is_565 {
            unpack_rgb565(&pix[yw..])
        } else {
            unpack_rgba(&pix[yw..])
        };
        let mut rgballsum = (-(radius as i64) as u64).wrapping_mul(cur0);
        let mut rgbsum = cur0.wrapping_mul(init_weight);

        for i in 1..=rad_u {
            let cur = if is_565 {
                unpack_rgb565(&pix[yw + i * bpp_u..])
            } else {
                unpack_rgba(&pix[yw + i * bpp_u..])
            };
            rgbsum = rgbsum.wrapping_add(cur.wrapping_mul((r1_u - i) as u64));
            rgballsum = rgballsum.wrapping_add(cur);
        }

        let mut x = 0usize;
        let mut step_x = |start: usize, middle: usize, end: usize, x_idx: usize| {
            rgb[y * wu + x_idx] = (rgbsum >> shift) & 0x00FF_00FF_00FF_00FF;
            let c_start = if is_565 {
                unpack_rgb565(&pix[yw + start * bpp_u..])
            } else {
                unpack_rgba(&pix[yw + start * bpp_u..])
            };
            let c_mid = if is_565 {
                unpack_rgb565(&pix[yw + middle * bpp_u..])
            } else {
                unpack_rgba(&pix[yw + middle * bpp_u..])
            };
            let c_end = if is_565 {
                unpack_rgb565(&pix[yw + end * bpp_u..])
            } else {
                unpack_rgba(&pix[yw + end * bpp_u..])
            };
            rgballsum = rgballsum
                .wrapping_add(c_start)
                .wrapping_sub(c_mid.wrapping_mul(2))
                .wrapping_add(c_end);
            rgbsum = rgbsum.wrapping_add(rgballsum);
        };

        while x < r1_u {
            step_x(0, x, x + r1_u, x);
            x += 1;
        }
        while x < we {
            step_x(x - r1_u, x, x + r1_u, x);
            x += 1;
        }
        while x < wu {
            step_x(x - r1_u, x, wu - 1, x);
            x += 1;
        }

        yw += su;
    }

    let he = hu - r1_u;
    for x in 0..wu {
        let mut rgballsum = (-(radius as i64) as u64).wrapping_mul(rgb[x]);
        let mut rgbsum = rgb[x].wrapping_mul(init_weight);
        for i in 1..=rad_u {
            let v = rgb[i * wu + x];
            rgbsum = rgbsum.wrapping_add(v.wrapping_mul((r1_u - i) as u64));
            rgballsum = rgballsum.wrapping_add(v);
        }

        let mut y = 0usize;
        let mut yi = x * bpp_u;

        macro_rules! step_y {
            ($start:expr, $middle:expr, $end:expr) => {{
                let res = (rgbsum >> shift) as i64;
                write_pixel(pix, yi, res, is_565);
                rgballsum = rgballsum
                    .wrapping_add(rgb[x + ($start) * wu])
                    .wrapping_sub(rgb[x + ($middle) * wu].wrapping_mul(2))
                    .wrapping_add(rgb[x + ($end) * wu]);
                rgbsum = rgbsum.wrapping_add(rgballsum);
                y += 1;
                yi += su;
            }};
        }

        while y < r1_u {
            step_y!(0, y, y + r1_u);
        }
        while y < he {
            step_y!(y - r1_u, y, y + r1_u);
        }
        while y < hu {
            step_y!(y - r1_u, y, hu - 1);
        }
    }
}

pub fn need_invert_rgba(width: u32, height: u32, stride: u32, pix: &[u8]) -> i32 {
    if width == 0 || height == 0 || stride == 0 || stride != width * 4 || width * height > 150 * 150
    {
        return 0;
    }

    let mut has_alpha = false;
    let mut matching = 0.0f32;
    let mut total = 0.0f32;
    let su = stride as usize;

    for y in 0..height as usize {
        for x in 0..width as usize {
            let idx = y * su + x * 4;
            let a = pix[idx + 3];
            let alpha = a as f32 / 255.0;

            let r = (pix[idx] as f32 * alpha) as u8;
            let g = (pix[idx + 1] as f32 * alpha) as u8;
            let b = (pix[idx + 2] as f32 * alpha) as u8;

            let cmax = r.max(g).max(b);
            let cmin = r.min(g).min(b);

            let brightness = cmax as f32 / 255.0;
            let saturation = if cmax != 0 {
                (cmax - cmin) as f32 / cmax as f32
            } else {
                0.0
            };

            if alpha < 1.0 {
                has_alpha = true;
            }
            if alpha > 0.0 {
                total += 1.0;
                if saturation < 0.1 && brightness < 0.25 {
                    matching += 1.0;
                }
            }
        }
    }

    if has_alpha && total > 0.0 && (matching / total) > 0.85 {
        1
    } else {
        0
    }
}

pub fn calc_cdt_slices(
    bytes: &[u8],
    width: i32,
    height: i32,
    result: &mut [u8],
    calc_bytes: &mut [u32],
) {
    const BINS: usize = 256;
    const SEGMENTS: usize = 4;
    let total_segments = SEGMENTS * SEGMENTS;

    let image_width = width as f32;
    let image_height = height as f32;
    let clip_limit_f = 1.25f32;
    let tile_area =
        ((image_width / SEGMENTS as f32).floor() * (image_height / SEGMENTS as f32).floor()) as u32;
    let clip_limit =
        (clip_limit_f * tile_area as f32 / BINS as f32).max(1.0) as u32;
    let scale = 255.0f32 / tile_area as f32;

    let (cdfs_min, rest) = calc_bytes.split_at_mut(total_segments);
    let (cdfs_max, rest) = rest.split_at_mut(total_segments);
    let (cdfs, hist) = rest.split_at_mut(total_segments * BINS);
    let hist = &mut hist[..total_segments * BINS];
    hist.fill(0);

    let x_mul = SEGMENTS as f32 / image_width;
    let y_mul = SEGMENTS as f32 / image_height;
    let wu = width as usize;
    let hu = height as usize;

    for i in 0..hu {
        let y_offset = i * wu * 4;
        for j in 0..wu {
            let index = j * 4 + y_offset;
            let tx = (j as f32 * x_mul) as usize;
            let ty = (i as f32 * y_mul) as usize;
            let t = ty * SEGMENTS + tx;
            hist[t * BINS + bytes[index + 2] as usize] += 1;
        }
    }

    for i in 0..total_segments {
        let seg_off = i * BINS;
        if clip_limit > 0 {
            let mut clipped = 0u32;
            for j in 0..BINS {
                if hist[seg_off + j] > clip_limit {
                    clipped += hist[seg_off + j] - clip_limit;
                    hist[seg_off + j] = clip_limit;
                }
            }
            let redist_batch = clipped / BINS as u32;
            let residual = clipped - redist_batch * BINS as u32;
            for j in 0..BINS {
                hist[seg_off + j] += redist_batch;
                if (j as u32) < residual {
                    hist[seg_off + j] += 1;
                }
            }
        }
        cdfs[seg_off..seg_off + BINS].copy_from_slice(&hist[seg_off..seg_off + BINS]);

        let mut h_min = BINS - 1;
        for j in 0..h_min {
            if cdfs[seg_off + j] != 0 {
                h_min = j;
            }
        }

        let mut cdf = 0u32;
        for j in h_min..BINS {
            cdf += cdfs[seg_off + j];
            cdfs[seg_off + j] = (cdf as f32 * scale).min(255.0) as u8 as u32;
        }

        cdfs_min[i] = cdfs[seg_off + h_min];
        cdfs_max[i] = cdfs[seg_off + BINS - 1];
    }

    for j in 0..total_segments {
        let y_offset = j * BINS * 4;
        for i in 0..BINS {
            let index = i * 4 + y_offset;
            result[index] = cdfs[j * BINS + i] as u8;
            result[index + 1] = cdfs_min[j] as u8;
            result[index + 2] = cdfs_max[j] as u8;
            result[index + 3] = 255;
        }
    }
}

pub fn stack_blur_rgba(w: i32, h: i32, stride: i32, pixels: &mut [u8], radius: i32) {
    if radius < 1 || w <= 0 || h <= 0 || stride <= 0 {
        return;
    }

    let wm = w - 1;
    let hm = h - 1;
    let wh = (w * h) as usize;
    let div = radius + radius + 1;
    let r1 = radius + 1;
    let half_div = (div + 1) >> 1;
    let divsum = half_div * half_div;

    let mut stack = vec![0i32; (div * 4) as usize];
    let mut vmin = vec![0i32; w.max(h) as usize];

    let mut r = vec![0i32; wh];
    let mut g = vec![0i32; wh];
    let mut b = vec![0i32; wh];
    let mut a = vec![0i32; wh];

    let dvcount = 256 * divsum as usize;
    let mut dv = vec![0i32; dvcount];
    for (i, item) in dv.iter_mut().enumerate() {
        *item = (i as i32) / divsum;
    }

    let mut yi = 0usize;
    for y in 0..h {
        let mut ainsum = 0i32;
        let mut aoutsum = 0i32;
        let mut asum = 0i32;
        let mut rinsum = 0i32;
        let mut ginsum = 0i32;
        let mut binsum = 0i32;
        let mut routsum = 0i32;
        let mut goutsum = 0i32;
        let mut boutsum = 0i32;
        let mut rsum = 0i32;
        let mut gsum = 0i32;
        let mut bsum = 0i32;

        for i in -radius..=radius {
            let s_idx = ((i + radius) * 4) as usize;
            let offset = (y * stride + i.max(0).min(wm) * 4) as usize;
            stack[s_idx] = pixels[offset] as i32;
            stack[s_idx + 1] = pixels[offset + 1] as i32;
            stack[s_idx + 2] = pixels[offset + 2] as i32;
            stack[s_idx + 3] = pixels[offset + 3] as i32;

            let rbs = r1 - i.abs();
            rsum += stack[s_idx] * rbs;
            gsum += stack[s_idx + 1] * rbs;
            bsum += stack[s_idx + 2] * rbs;
            asum += stack[s_idx + 3] * rbs;
            if i > 0 {
                rinsum += stack[s_idx];
                ginsum += stack[s_idx + 1];
                binsum += stack[s_idx + 2];
                ainsum += stack[s_idx + 3];
            } else {
                routsum += stack[s_idx];
                goutsum += stack[s_idx + 1];
                boutsum += stack[s_idx + 2];
                aoutsum += stack[s_idx + 3];
            }
        }
        let mut stackpointer = radius;

        for x in 0..w {
            r[yi] = dv[rsum as usize];
            g[yi] = dv[gsum as usize];
            b[yi] = dv[bsum as usize];
            a[yi] = dv[asum as usize];

            rsum -= routsum;
            gsum -= goutsum;
            bsum -= boutsum;
            asum -= aoutsum;

            let stackstart = stackpointer - radius + div;
            let s_idx = ((stackstart % div) * 4) as usize;

            routsum -= stack[s_idx];
            goutsum -= stack[s_idx + 1];
            boutsum -= stack[s_idx + 2];
            aoutsum -= stack[s_idx + 3];

            if y == 0 {
                vmin[x as usize] = (x + radius + 1).min(wm);
            }

            let offset = (y * stride + vmin[x as usize] * 4) as usize;
            stack[s_idx] = pixels[offset] as i32;
            stack[s_idx + 1] = pixels[offset + 1] as i32;
            stack[s_idx + 2] = pixels[offset + 2] as i32;
            stack[s_idx + 3] = pixels[offset + 3] as i32;

            rinsum += stack[s_idx];
            ginsum += stack[s_idx + 1];
            binsum += stack[s_idx + 2];
            ainsum += stack[s_idx + 3];

            rsum += rinsum;
            gsum += ginsum;
            bsum += binsum;
            asum += ainsum;

            stackpointer = (stackpointer + 1) % div;
            let s_idx2 = ((stackpointer % div) * 4) as usize;

            routsum += stack[s_idx2];
            goutsum += stack[s_idx2 + 1];
            boutsum += stack[s_idx2 + 2];
            aoutsum += stack[s_idx2 + 3];

            rinsum -= stack[s_idx2];
            ginsum -= stack[s_idx2 + 1];
            binsum -= stack[s_idx2 + 2];
            ainsum -= stack[s_idx2 + 3];

            yi += 1;
        }
    }

    for x in 0..w {
        let mut ainsum = 0i32;
        let mut aoutsum = 0i32;
        let mut asum = 0i32;
        let mut rinsum = 0i32;
        let mut ginsum = 0i32;
        let mut binsum = 0i32;
        let mut routsum = 0i32;
        let mut goutsum = 0i32;
        let mut boutsum = 0i32;
        let mut rsum = 0i32;
        let mut gsum = 0i32;
        let mut bsum = 0i32;

        let mut yp = -radius * w;
        for i in -radius..=radius {
            let yi_i = (yp.max(0) + x) as usize;
            let s_idx = ((i + radius) * 4) as usize;

            stack[s_idx] = r[yi_i];
            stack[s_idx + 1] = g[yi_i];
            stack[s_idx + 2] = b[yi_i];
            stack[s_idx + 3] = a[yi_i];

            let rbs = r1 - i.abs();
            rsum += r[yi_i] * rbs;
            gsum += g[yi_i] * rbs;
            bsum += b[yi_i] * rbs;
            asum += a[yi_i] * rbs;

            if i > 0 {
                rinsum += stack[s_idx];
                ginsum += stack[s_idx + 1];
                binsum += stack[s_idx + 2];
                ainsum += stack[s_idx + 3];
            } else {
                routsum += stack[s_idx];
                goutsum += stack[s_idx + 1];
                boutsum += stack[s_idx + 2];
                aoutsum += stack[s_idx + 3];
            }

            if i < hm {
                yp += w;
            }
        }

        let mut stackpointer = radius;
        for y in 0..h {
            let offset = (stride * y + x * 4) as usize;
            pixels[offset] = dv[rsum as usize] as u8;
            pixels[offset + 1] = dv[gsum as usize] as u8;
            pixels[offset + 2] = dv[bsum as usize] as u8;
            pixels[offset + 3] = dv[asum as usize] as u8;

            rsum -= routsum;
            gsum -= goutsum;
            bsum -= boutsum;
            asum -= aoutsum;

            let stackstart = stackpointer - radius + div;
            let s_idx = ((stackstart % div) * 4) as usize;

            routsum -= stack[s_idx];
            goutsum -= stack[s_idx + 1];
            boutsum -= stack[s_idx + 2];
            aoutsum -= stack[s_idx + 3];

            if x == 0 {
                vmin[y as usize] = (y + r1).min(hm) * w;
            }
            let p = (x + vmin[y as usize]) as usize;

            stack[s_idx] = r[p];
            stack[s_idx + 1] = g[p];
            stack[s_idx + 2] = b[p];
            stack[s_idx + 3] = a[p];

            rinsum += stack[s_idx];
            ginsum += stack[s_idx + 1];
            binsum += stack[s_idx + 2];
            ainsum += stack[s_idx + 3];

            rsum += rinsum;
            gsum += ginsum;
            bsum += binsum;
            asum += ainsum;

            stackpointer = (stackpointer + 1) % div;
            let s_idx2 = (stackpointer * 4) as usize;

            routsum += stack[s_idx2];
            goutsum += stack[s_idx2 + 1];
            boutsum += stack[s_idx2 + 2];
            aoutsum += stack[s_idx2 + 3];

            rinsum -= stack[s_idx2];
            ginsum -= stack[s_idx2 + 1];
            binsum -= stack[s_idx2 + 2];
            ainsum -= stack[s_idx2 + 3];
        }
    }
}

pub fn draw_dithered_gradient_rgba(
    width: i32,
    height: i32,
    stride: i32,
    pixels: &mut [u8],
    colors_bytes: &[u8],
    start_x: i32,
    start_y: i32,
    end_x: i32,
    end_y: i32,
) {
    if width <= 0 || height <= 0 || stride <= 0 || colors_bytes.len() < 8 {
        return;
    }

    let mut colors_f = [[0.0f32; 2]; 4];
    for i in 0..4usize {
        let n = if i == 0 {
            2
        } else if i == 2 {
            0
        } else {
            i
        };
        for j in 0..2usize {
            colors_f[n][j] = colors_bytes[j * 4 + i] as f32 / 255.0;
        }
    }

    let vx = end_x - start_x;
    let vy = end_y - start_y;
    let v_squared_mag = (vx * vx + vy * vy) as f32;

    let hu = height as usize;
    let _wu = width as usize;
    let su = stride as usize;
    let mut pixels_f = vec![0.0f32; hu * su * 4];

    // Fast deterministic xorshift32 PRNG for triangular PDF dither noise
    let mut rng_state: u32 = 0x9E37_79B9 ^ ((width as u32) << 16) ^ (height as u32);
    let mut next_unit = || -> f32 {
        rng_state ^= rng_state << 13;
        rng_state ^= rng_state >> 17;
        rng_state ^= rng_state << 5;
        (rng_state >> 8) as f32 / 16_777_215.0
    };

    for y in 0..height {
        let offset = (y as usize) * su;
        for x in 0..width {
            let noise = (next_unit() - next_unit()) / 255.0;
            pixels[offset + (x as usize) * 4 + 3] = 255;

            let fraction = if v_squared_mag != 0.0 {
                (vx * (x - start_x) + vy * (y - start_y)) as f32 / v_squared_mag
            } else {
                0.0
            };

            for i in 0..3usize {
                let position = offset + (x as usize) * 4 + i;
                let val =
                    (pixels_f[position] + colors_f[i][0] + fraction * (colors_f[i][1] - colors_f[i][0]) + noise)
                        .clamp(0.0, 1.0);
                pixels_f[position] = val;

                let component_f = (val * 255.0).round();
                pixels[position] = component_f as u8;

                let error = val - component_f / 255.0;
                if x + 1 < width && position + 4 < pixels_f.len() {
                    pixels_f[position + 4] += error * 7.0 / 16.0;
                    if y + 1 < height && position + hu + 4 < pixels_f.len() {
                        pixels_f[position + hu + 4] += error * 1.0 / 16.0;
                    }
                }
                if y + 1 < height && position + hu < pixels_f.len() {
                    pixels_f[position + hu] += error * 5.0 / 16.0;
                    if x - 1 >= 0 && position + hu >= 4 && position + hu - 4 < pixels_f.len() {
                        pixels_f[position + hu - 4] += error * 3.0 / 16.0;
                    }
                }
            }
        }
    }
}

fn gather_positions(list: &[(f32, f32); 8], phase: i32) -> [(f32, f32); 4] {
    let mut result = [(0.0f32, 0.0f32); 4];
    for i in 0..4 {
        let mut pos = phase + (i as i32) * 2;
        while pos >= 8 {
            pos -= 8;
        }
        while pos < 0 {
            pos += 8;
        }
        let p = list[pos as usize];
        result[i] = (p.0, 1.0 - p.1);
    }
    result
}

thread_local! {
    static PIXEL_CACHE: RefCell<(usize, Vec<f32>)> = const { RefCell::new((0, Vec::new())) };
}

pub fn generate_gradient_rgba(
    width: u32,
    height: u32,
    stride: u32,
    pixels: &mut [u8],
    phase: i32,
    progress: f32,
    colors_array: &[u8],
) {
    if width == 0 || height == 0 || colors_array.len() < 16 {
        return;
    }

    const POSITIONS: [(f32, f32); 8] = [
        (0.80, 0.10),
        (0.60, 0.20),
        (0.35, 0.25),
        (0.25, 0.60),
        (0.20, 0.90),
        (0.40, 0.80),
        (0.65, 0.75),
        (0.75, 0.40),
    ];

    let mut previous_phase = phase + 1;
    if previous_phase > 7 {
        previous_phase = 0;
    }
    let previous = gather_positions(&POSITIONS, previous_phase);
    let current = gather_positions(&POSITIONS, phase);

    let colors_count =
        if colors_array[12] == 0 && colors_array[13] == 0 && colors_array[14] == 0 && colors_array[15] == 0 {
            3
        } else {
            4
        };

    let wu = width as usize;
    let hu = height as usize;
    let su = stride as usize;
    let expected_size = wu * hu;

    PIXEL_CACHE.with(|cell| {
        let mut guard = cell.borrow_mut();
        if guard.0 != expected_size {
            guard.0 = expected_size;
            guard.1.clear();
            guard.1.resize(expected_size * 2, 0.0);
            for y in 0..hu {
                let direct_y = y as f32 / height as f32;
                let center_dy = direct_y - 0.5;
                let center_dy2 = center_dy * center_dy;
                for x in 0..wu {
                    let direct_x = x as f32 / width as f32;
                    let center_dx = direct_x - 0.5;
                    let center_dist = (center_dx * center_dx + center_dy2).sqrt();
                    let swirl = 0.35 * center_dist;
                    let theta = swirl * swirl * 0.8 * 8.0;
                    let sin_t = theta.sin();
                    let cos_t = theta.cos();
                    let px = (0.5 + center_dx * cos_t - center_dy * sin_t).clamp(0.0, 1.0);
                    let py = (0.5 + center_dx * sin_t + center_dy * cos_t).clamp(0.0, 1.0);
                    let idx = (y * wu + x) * 2;
                    guard.1[idx] = px;
                    guard.1[idx + 1] = py;
                }
            }
        }

        let cache = &guard.1;
        for y in 0..hu {
            let offset = y * su;
            for x in 0..wu {
                let idx = (y * wu + x) * 2;
                let pixel_x = cache[idx];
                let pixel_y = cache[idx + 1];

                let mut distance_sum = 0.0f32;
                let mut r = 0.0f32;
                let mut g = 0.0f32;
                let mut b = 0.0f32;

                for i in 0..colors_count {
                    let color_x = previous[i].0 + (current[i].0 - previous[i].0) * progress;
                    let color_y = previous[i].1 + (current[i].1 - previous[i].1) * progress;
                    let dx = pixel_x - color_x;
                    let dy = pixel_y - color_y;
                    let mut dist = (0.9 - (dx * dx + dy * dy).sqrt()).max(0.0);
                    dist = dist * dist * dist * dist;
                    distance_sum += dist;

                    r += dist * (colors_array[i * 4] as f32 / 255.0);
                    g += dist * (colors_array[i * 4 + 1] as f32 / 255.0);
                    b += dist * (colors_array[i * 4 + 2] as f32 / 255.0);
                }

                if distance_sum > 0.0 {
                    pixels[offset + x * 4] = (b / distance_sum * 255.0) as u8;
                    pixels[offset + x * 4 + 1] = (g / distance_sum * 255.0) as u8;
                    pixels[offset + x * 4 + 2] = (r / distance_sum * 255.0) as u8;
                }
                pixels[offset + x * 4 + 3] = 0xff;
            }
        }
    });
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_needInvert<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bitmap: JObject<'local>,
) -> jint {
    if bitmap.is_null() {
        return 0;
    }
    let raw_env = env.get_raw();
    let raw_bmp = bitmap.as_raw();
    let mut info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, raw_bmp, &mut info) != ANDROID_BITMAP_RESULT_SUCCESS {
        return 0;
    }
    if info.width == 0
        || info.height == 0
        || info.stride == 0
        || info.stride != info.width * 4
        || info.width * info.height > 150 * 150
    {
        return 0;
    }

    let mut pixels_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, raw_bmp, &mut pixels_ptr) < 0 || pixels_ptr.is_null() {
        return 0;
    }
    let slice = std::slice::from_raw_parts(
        pixels_ptr as *const u8,
        (info.height * info.stride) as usize,
    );
    let res = need_invert_rgba(info.width, info.height, info.stride, slice);
    AndroidBitmap_unlockPixels(raw_env, raw_bmp);
    res
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_blurBitmap<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bitmap: JObject<'local>,
    radius: jint,
) {
    if bitmap.is_null() {
        return;
    }
    let raw_env = env.get_raw();
    let raw_bmp = bitmap.as_raw();
    let mut info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, raw_bmp, &mut info) != ANDROID_BITMAP_RESULT_SUCCESS {
        return;
    }
    if info.width == 0 || info.height == 0 || info.stride == 0 {
        return;
    }

    let mut pixels_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, raw_bmp, &mut pixels_ptr) < 0 || pixels_ptr.is_null() {
        return;
    }
    let slice = std::slice::from_raw_parts_mut(
        pixels_ptr as *mut u8,
        (info.height * info.stride) as usize,
    );
    let is_565 = info.stride == info.width * 2;
    let is_more = radius > 3;
    fast_blur_impl(
        info.width as i32,
        info.height as i32,
        info.stride as i32,
        slice,
        radius,
        is_more,
        is_565,
    );
    AndroidBitmap_unlockPixels(raw_env, raw_bmp);
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_calcCDT<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    hsv_buffer: JObject<'local>,
    width: jint,
    height: jint,
    buffer: JObject<'local>,
    calc_buffer: JObject<'local>,
) {
    if hsv_buffer.is_null() || buffer.is_null() || calc_buffer.is_null() || width <= 0 || height <= 0
    {
        return;
    }
    let Ok(bytes_ptr) = env.get_direct_buffer_address(&hsv_buffer.into()) else {
        return;
    };
    let Ok(calc_ptr) = env.get_direct_buffer_address(&calc_buffer.into()) else {
        return;
    };
    let Ok(result_ptr) = env.get_direct_buffer_address(&buffer.into()) else {
        return;
    };
    if bytes_ptr.is_null() || calc_ptr.is_null() || result_ptr.is_null() {
        return;
    }

    let bytes = std::slice::from_raw_parts(bytes_ptr, (width * height * 4) as usize);
    let result = std::slice::from_raw_parts_mut(result_ptr, 16 * 256 * 4);
    let calc_bytes =
        std::slice::from_raw_parts_mut(calc_ptr as *mut u32, 16 + 16 + 16 * 256 + 16 * 256);
    calc_cdt_slices(bytes, width, height, result, calc_bytes);
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_stackBlurBitmap<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bitmap: JObject<'local>,
    radius: jint,
) {
    if radius < 1 || bitmap.is_null() {
        return;
    }
    let raw_env = env.get_raw();
    let raw_bmp = bitmap.as_raw();
    let mut info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, raw_bmp, &mut info) != ANDROID_BITMAP_RESULT_SUCCESS {
        return;
    }
    if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width == 0 || info.height == 0 {
        return;
    }

    let mut pixels_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, raw_bmp, &mut pixels_ptr) < 0 || pixels_ptr.is_null() {
        return;
    }
    let slice = std::slice::from_raw_parts_mut(
        pixels_ptr as *mut u8,
        (info.height * info.stride) as usize,
    );
    stack_blur_rgba(
        info.width as i32,
        info.height as i32,
        info.stride as i32,
        slice,
        radius,
    );
    AndroidBitmap_unlockPixels(raw_env, raw_bmp);
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_drawDitheredGradient<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    bitmap: JObject<'local>,
    colors: JIntArray<'local>,
    start_x: jint,
    start_y: jint,
    end_x: jint,
    end_y: jint,
) -> jboolean {
    if bitmap.is_null() || colors.is_null() {
        return JNI_FALSE;
    }
    let raw_env = env.get_raw();
    let raw_bmp = bitmap.as_raw();
    let mut info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, raw_bmp, &mut info) != ANDROID_BITMAP_RESULT_SUCCESS {
        return JNI_FALSE;
    }
    if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 {
        return JNI_FALSE;
    }

    let mut pixels_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, raw_bmp, &mut pixels_ptr) != ANDROID_BITMAP_RESULT_SUCCESS
        || pixels_ptr.is_null()
    {
        return JNI_FALSE;
    }

    let Ok(colors_elems) = env.get_array_elements(&colors, jni::objects::ReleaseMode::NoCopyBack)
    else {
        AndroidBitmap_unlockPixels(raw_env, raw_bmp);
        return JNI_FALSE;
    };
    let colors_bytes = std::slice::from_raw_parts(
        colors_elems.as_ptr() as *const u8,
        colors_elems.len() * 4,
    );
    let pixels = std::slice::from_raw_parts_mut(
        pixels_ptr as *mut u8,
        (info.height * info.stride) as usize,
    );
    draw_dithered_gradient_rgba(
        info.width as i32,
        info.height as i32,
        info.stride as i32,
        pixels,
        colors_bytes,
        start_x,
        start_y,
        end_x,
        end_y,
    );
    drop(colors_elems);
    AndroidBitmap_unlockPixels(raw_env, raw_bmp);
    JNI_TRUE
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_generateGradient<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    bitmap: JObject<'local>,
    phase: jint,
    progress: jfloat,
    colors: JIntArray<'local>,
) {
    if bitmap.is_null() || colors.is_null() {
        return;
    }
    let raw_env = env.get_raw();
    let raw_bmp = bitmap.as_raw();
    let mut info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, raw_bmp, &mut info) != ANDROID_BITMAP_RESULT_SUCCESS {
        return;
    }
    if info.width == 0 || info.height == 0 {
        return;
    }

    let mut pixels_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, raw_bmp, &mut pixels_ptr) < 0 || pixels_ptr.is_null() {
        return;
    }

    let Ok(colors_elems) = env.get_array_elements(&colors, jni::objects::ReleaseMode::NoCopyBack)
    else {
        AndroidBitmap_unlockPixels(raw_env, raw_bmp);
        return;
    };
    let colors_bytes = std::slice::from_raw_parts(
        colors_elems.as_ptr() as *const u8,
        colors_elems.len() * 4,
    );
    let pixels = std::slice::from_raw_parts_mut(
        pixels_ptr as *mut u8,
        (info.height * info.stride) as usize,
    );
    generate_gradient_rgba(
        info.width,
        info.height,
        info.stride,
        pixels,
        phase,
        progress,
        colors_bytes,
    );
    drop(colors_elems);
    AndroidBitmap_unlockPixels(raw_env, raw_bmp);
}

#[derive(Default, Clone, Copy)]
struct QrScene {
    kind: i32,
    px: f32,
    py: f32,
    dx: f32,
    dy: f32,
    scale: f32,
    mid: f32,
    c: [[f32; 3]; 3],
}

impl QrScene {
    fn from_slices(g: &[f32], colors: &[i32]) -> Self {
        let mut c = [[0.0f32; 3]; 3];
        for i in 0..3 {
            let col = colors[i] as u32;
            c[i][0] = ((col >> 16) & 0xff) as f32;
            c[i][1] = ((col >> 8) & 0xff) as f32;
            c[i][2] = (col & 0xff) as f32;
        }
        Self {
            kind: g[0] as i32,
            px: g[1],
            py: g[2],
            dx: g[3],
            dy: g[4],
            scale: g[5],
            mid: g[6],
            c,
        }
    }

    #[inline]
    fn color_at(&self, x: f32, y: f32) -> [f32; 3] {
        let mut t = if self.kind == 1 {
            let ox = x - self.px;
            let oy = y - self.py;
            (ox * ox + oy * oy).sqrt() * self.scale
        } else {
            ((x - self.px) * self.dx + (y - self.py) * self.dy) * self.scale
        };
        t = t.clamp(0.0, 1.0);
        let (a, b, k) = if t < self.mid {
            (
                self.c[0],
                self.c[1],
                if self.mid > 0.0 { t / self.mid } else { 1.0 },
            )
        } else {
            (
                self.c[1],
                self.c[2],
                if self.mid < 1.0 {
                    (t - self.mid) / (1.0 - self.mid)
                } else {
                    1.0
                },
            )
        };
        [
            a[0] + (b[0] - a[0]) * k,
            a[1] + (b[1] - a[1]) * k,
            a[2] + (b[2] - a[2]) * k,
        ]
    }
}

#[inline]
fn qr_ring_alpha(pos: &[f32], alpha: &[f32], d: f32) -> f32 {
    if d <= pos[0] || d >= pos[5] {
        return 0.0;
    }
    for i in 1..6 {
        if d <= pos[i] {
            let span = pos[i] - pos[i - 1];
            let k = if span > 0.0 {
                (d - pos[i - 1]) / span
            } else {
                1.0
            };
            return alpha[i - 1] + (alpha[i] - alpha[i - 1]) * k;
        }
    }
    0.0
}

#[inline]
fn qr_byte(v: f32) -> u8 {
    (v + 0.5).clamp(0.0, 255.0) as u8
}

pub fn generate_qr_backdrop_rgba(
    width: u32,
    height: u32,
    stride: u32,
    pixels: &mut [u8],
    mut ring_pixels: Option<(u32, &mut [u8])>,
    cell: f32,
    count: i32,
    geom: &[f32],
    colors: &[i32],
    wave: Option<&[f32]>,
) {
    let waving = count > 1 && wave.is_some();
    let a = QrScene::from_slices(&geom[0..7], &colors[0..3]);
    let b = if waving {
        QrScene::from_slices(&geom[7..14], &colors[3..6])
    } else {
        QrScene::default()
    };
    let rc = if waving { colors[6] as u32 } else { 0 };
    let rr = ((rc >> 16) & 0xff) as f32;
    let rg = ((rc >> 8) & 0xff) as f32;
    let rb = (rc & 0xff) as f32;
    let h4 = cell * 0.25;

    for j in 0..height {
        let y = j as f32 * cell;
        let row_off = (j * stride) as usize;
        let ring_off = ring_pixels.as_ref().map(|(rs, _)| (j * *rs) as usize);
        for i in 0..width {
            let x = i as f32 * cell;
            let mut c0 = a.color_at(x, y);
            let mut ra = 0.0f32;
            if let Some(wv) = wave.filter(|_| waving) {
                let ox = x - wv[0];
                let oy = y - wv[1];
                let d = (ox * ox + oy * oy).sqrt();
                let k = ((wv[2] - d) / cell + 0.5).clamp(0.0, 1.0);
                if k > 0.0 {
                    let c1 = b.color_at(x, y);
                    c0[0] += (c1[0] - c0[0]) * k;
                    c0[1] += (c1[1] - c0[1]) * k;
                    c0[2] += (c1[2] - c0[2]) * k;
                }
                if ring_off.is_some() {
                    let pos = &wv[3..9];
                    let al = &wv[9..15];
                    ra = 0.25
                        * (qr_ring_alpha(pos, al, d - 1.5 * h4)
                            + qr_ring_alpha(pos, al, d - 0.5 * h4)
                            + qr_ring_alpha(pos, al, d + 0.5 * h4)
                            + qr_ring_alpha(pos, al, d + 1.5 * h4));
                }
            }
            let o = row_off + (i as usize) * 4;
            pixels[o] = qr_byte(c0[0]);
            pixels[o + 1] = qr_byte(c0[1]);
            pixels[o + 2] = qr_byte(c0[2]);
            pixels[o + 3] = 0xff;
            if let (Some(roff), Some((_, rpx))) = (ring_off, ring_pixels.as_mut()) {
                let q = roff + (i as usize) * 4;
                rpx[q] = qr_byte(rr * ra);
                rpx[q + 1] = qr_byte(rg * ra);
                rpx[q + 2] = qr_byte(rb * ra);
                rpx[q + 3] = qr_byte(255.0 * ra);
            }
        }
    }
}

#[inline]
fn bitmap_bytes_per_pixel(format: i32) -> usize {
    match format {
        ANDROID_BITMAP_FORMAT_A_8 => 1,
        ANDROID_BITMAP_FORMAT_RGB_565 | ANDROID_BITMAP_FORMAT_RGBA_4444 => 2,
        ANDROID_BITMAP_FORMAT_RGBA_8888 | ANDROID_BITMAP_FORMAT_RGBA_1010102 => 4,
        ANDROID_BITMAP_FORMAT_RGBA_F16 => 8,
        _ => 0,
    }
}

pub fn copy_bitmap_rows(
    src: &[u8],
    src_stride: usize,
    dst: &mut [u8],
    dst_stride: usize,
    row_bytes: usize,
    height: usize,
) {
    if src_stride == row_bytes && dst_stride == row_bytes {
        let total = row_bytes * height;
        dst[..total].copy_from_slice(&src[..total]);
    } else {
        for y in 0..height {
            let s_off = y * src_stride;
            let d_off = y * dst_stride;
            dst[d_off..d_off + row_bytes].copy_from_slice(&src[s_off..s_off + row_bytes]);
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_generateQrBackdrop<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    bitmap: JObject<'local>,
    ring_bitmap: JObject<'local>,
    cell: jfloat,
    count: jint,
    geom: JFloatArray<'local>,
    colors: JIntArray<'local>,
    wave: JFloatArray<'local>,
) {
    if bitmap.is_null() || count < 1 || geom.is_null() || colors.is_null() {
        return;
    }
    let raw_env = env.get_raw();
    let raw_bmp = bitmap.as_raw();
    let mut info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, raw_bmp, &mut info) != ANDROID_BITMAP_RESULT_SUCCESS
        || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || info.width == 0
        || info.height == 0
    {
        return;
    }

    let waving = count > 1 && !wave.is_null();
    let Ok(geom_len) = env.get_array_length(&geom) else { return };
    let Ok(colors_len) = env.get_array_length(&colors) else { return };
    if geom_len < (if count > 1 { 14 } else { 7 }) || colors_len < (if waving { 7 } else { 3 }) {
        return;
    }
    if waving {
        let Ok(wave_len) = env.get_array_length(&wave) else { return };
        if wave_len < 15 {
            return;
        }
    }

    let mut ring_info = AndroidBitmapInfo::default();
    let has_ring = waving
        && !ring_bitmap.is_null()
        && AndroidBitmap_getInfo(raw_env, ring_bitmap.as_raw(), &mut ring_info)
            == ANDROID_BITMAP_RESULT_SUCCESS
        && ring_info.format == ANDROID_BITMAP_FORMAT_RGBA_8888
        && ring_info.width == info.width
        && ring_info.height == info.height;

    let Ok(g_elems) = env.get_array_elements(&geom, jni::objects::ReleaseMode::NoCopyBack) else {
        return;
    };
    let Ok(c_elems) = env.get_array_elements(&colors, jni::objects::ReleaseMode::NoCopyBack) else {
        return;
    };
    let w_elems = if waving {
        env.get_array_elements(&wave, jni::objects::ReleaseMode::NoCopyBack).ok()
    } else {
        None
    };

    let mut px_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, raw_bmp, &mut px_ptr) >= 0 && !px_ptr.is_null() {
        let mut rpx_ptr: *mut c_void = std::ptr::null_mut();
        if has_ring
            && AndroidBitmap_lockPixels(raw_env, ring_bitmap.as_raw(), &mut rpx_ptr) < 0
        {
            rpx_ptr = std::ptr::null_mut();
        }

        let px_slice =
            std::slice::from_raw_parts_mut(px_ptr as *mut u8, (info.height * info.stride) as usize);
        let ring_opt = if !rpx_ptr.is_null() {
            Some((
                ring_info.stride,
                std::slice::from_raw_parts_mut(
                    rpx_ptr as *mut u8,
                    (ring_info.height * ring_info.stride) as usize,
                ),
            ))
        } else {
            None
        };

        let g_slice = std::slice::from_raw_parts(g_elems.as_ptr(), g_elems.len());
        let c_slice = std::slice::from_raw_parts(c_elems.as_ptr(), c_elems.len());
        let w_slice = w_elems
            .as_ref()
            .map(|we| std::slice::from_raw_parts(we.as_ptr(), we.len()));

        generate_qr_backdrop_rgba(
            info.width,
            info.height,
            info.stride,
            px_slice,
            ring_opt,
            cell,
            count,
            g_slice,
            c_slice,
            w_slice,
        );

        if !rpx_ptr.is_null() {
            AndroidBitmap_unlockPixels(raw_env, ring_bitmap.as_raw());
        }
        AndroidBitmap_unlockPixels(raw_env, raw_bmp);
    }

    drop(w_elems);
    drop(c_elems);
    drop(g_elems);
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_copyBitmaps<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    src: JObject<'local>,
    dst: JObject<'local>,
) -> jboolean {
    if src.is_null() || dst.is_null() {
        return JNI_FALSE;
    }
    if env.is_same_object(&src, &dst).unwrap_or(false) {
        return JNI_TRUE;
    }
    let raw_env = env.get_raw();
    let mut src_info = AndroidBitmapInfo::default();
    let mut dst_info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, src.as_raw(), &mut src_info) != ANDROID_BITMAP_RESULT_SUCCESS
        || AndroidBitmap_getInfo(raw_env, dst.as_raw(), &mut dst_info)
            != ANDROID_BITMAP_RESULT_SUCCESS
    {
        return JNI_FALSE;
    }
    if (src_info.flags & ANDROID_BITMAP_FLAGS_IS_HARDWARE) != 0
        || (dst_info.flags & ANDROID_BITMAP_FLAGS_IS_HARDWARE) != 0
        || src_info.width != dst_info.width
        || src_info.height != dst_info.height
        || src_info.format != dst_info.format
        || src_info.width == 0
        || src_info.height == 0
    {
        return JNI_FALSE;
    }
    let bpp = bitmap_bytes_per_pixel(src_info.format);
    if bpp == 0 {
        return JNI_FALSE;
    }
    let row_bytes = (src_info.width as usize) * bpp;
    if (src_info.stride as usize) < row_bytes || (dst_info.stride as usize) < row_bytes {
        return JNI_FALSE;
    }

    let mut src_ptr: *mut c_void = std::ptr::null_mut();
    let mut dst_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, src.as_raw(), &mut src_ptr) != ANDROID_BITMAP_RESULT_SUCCESS
        || src_ptr.is_null()
    {
        return JNI_FALSE;
    }
    if AndroidBitmap_lockPixels(raw_env, dst.as_raw(), &mut dst_ptr) != ANDROID_BITMAP_RESULT_SUCCESS
        || dst_ptr.is_null()
    {
        AndroidBitmap_unlockPixels(raw_env, src.as_raw());
        return JNI_FALSE;
    }

    let src_slice = std::slice::from_raw_parts(
        src_ptr as *const u8,
        (src_info.height as usize) * (src_info.stride as usize),
    );
    let dst_slice = std::slice::from_raw_parts_mut(
        dst_ptr as *mut u8,
        (dst_info.height as usize) * (dst_info.stride as usize),
    );
    copy_bitmap_rows(
        src_slice,
        src_info.stride as usize,
        dst_slice,
        dst_info.stride as usize,
        row_bytes,
        src_info.height as usize,
    );

    AndroidBitmap_unlockPixels(raw_env, dst.as_raw());
    AndroidBitmap_unlockPixels(raw_env, src.as_raw());
    JNI_TRUE
}

// ============================================================================
// SoftLight, AlphaInvert, ARGBScale, AverageColor, Alpha8<->RGBA, ReplyLine
// ============================================================================

struct SoftLightLuts {
    sl: [[u8; 256]; 256],
    lerp: [[u8; 256]; 256],
}

static SOFT_LIGHT_LUTS: OnceLock<Box<SoftLightLuts>> = OnceLock::new();

fn soft_light_luts() -> &'static SoftLightLuts {
    SOFT_LIGHT_LUTS.get_or_init(|| {
        let mut luts = Box::new(SoftLightLuts {
            sl: [[0u8; 256]; 256],
            lerp: [[0u8; 256]; 256],
        });
        for a in 0..256 {
            for v in 0..256 {
                luts.lerp[a][v] = ((a * v) / 255) as u8;
            }
        }
        for cs_i in 0..256 {
            let cs = cs_i as f32 / 255.0;
            for cb_i in 0..256 {
                let cb = cb_i as f32 / 255.0;
                let res = if cs <= 0.5 {
                    cb * (1.0 + (2.0 * cs - 1.0) * (1.0 - cb))
                } else {
                    let g = if cb <= 0.25 {
                        (16.0 * cb * cb + 4.0 * cb) * (cb - 1.0) + 7.0 * cb
                    } else {
                        cb.sqrt() - cb
                    };
                    cb + (2.0 * cs - 1.0) * g
                };
                luts.sl[cs_i][cb_i] = (res.clamp(0.0, 1.0) * 255.0 + 0.5) as u8;
            }
        }
        luts
    })
}

pub fn apply_soft_light_rgba(
    in_px: &[u8],
    out_px: &mut [u8],
    width: u32,
    height: u32,
    in_stride: u32,
    out_stride: u32,
    color: u32,
) {
    let luts = soft_light_luts();
    let color_a = ((color >> 24) & 0xff) as u8;
    let color_r = ((color >> 16) & 0xff) as usize;
    let color_g = ((color >> 8) & 0xff) as usize;
    let color_b = (color & 0xff) as usize;
    let wu = width as usize;
    let hu = height as usize;
    let si = in_stride as usize;
    let so = out_stride as usize;

    if color_a == 0xff {
        let sl_r = &luts.sl[color_r];
        let sl_g = &luts.sl[color_g];
        let sl_b = &luts.sl[color_b];
        for y in 0..hu {
            let src = &in_px[y * si..y * si + wu * 4];
            let dst = &mut out_px[y * so..y * so + wu * 4];
            for x in 0..wu {
                let o = x * 4;
                dst[o] = sl_r[src[o] as usize];
                dst[o + 1] = sl_g[src[o + 1] as usize];
                dst[o + 2] = sl_b[src[o + 2] as usize];
                dst[o + 3] = 0xff;
            }
        }
    } else if color_a == 0x00 {
        copy_bitmap_rows(in_px, si, out_px, so, wu * 4, hu);
    } else {
        let inv_a = 255 - color_a as usize;
        let sl_r = &luts.sl[color_r];
        let sl_g = &luts.sl[color_g];
        let sl_b = &luts.sl[color_b];
        let lerp_a = &luts.lerp[color_a as usize];
        let lerp_inv_a = &luts.lerp[inv_a];
        for y in 0..hu {
            let src = &in_px[y * si..y * si + wu * 4];
            let dst = &mut out_px[y * so..y * so + wu * 4];
            for x in 0..wu {
                let o = x * 4;
                let cbr = src[o] as usize;
                let cbg = src[o + 1] as usize;
                let cbb = src[o + 2] as usize;
                dst[o] = lerp_a[sl_r[cbr] as usize] + lerp_inv_a[cbr];
                dst[o + 1] = lerp_a[sl_g[cbg] as usize] + lerp_inv_a[cbg];
                dst[o + 2] = lerp_a[sl_b[cbb] as usize] + lerp_inv_a[cbb];
                dst[o + 3] = 0xff;
            }
        }
    }
}

pub fn apply_alpha_invert(
    in_px: &[u8],
    out_px: &mut [u8],
    width: u32,
    height: u32,
    in_stride: u32,
    out_stride: u32,
    in_is_rgba: bool,
    intensity: i32,
) {
    let mut lut = [0u32; 256];
    for (a, slot) in lut.iter_mut().enumerate() {
        let v = (255i64 - (a as i64 * intensity as i64) / 255).clamp(0, 255) as u32;
        *slot = v << 24;
    }
    let wu = width as usize;
    let hu = height as usize;
    let si = in_stride as usize;
    let so = out_stride as usize;
    for y in 0..hu {
        let src = &in_px[y * si..];
        let dst = &mut out_px[y * so..y * so + wu * 4];
        for x in 0..wu {
            let alpha = if in_is_rgba { src[x * 4 + 3] } else { src[x] };
            let px = lut[alpha as usize].to_le_bytes();
            dst[x * 4..x * 4 + 4].copy_from_slice(&px);
        }
    }
}

pub fn average_bitmap_color_rgba(
    pixels: &[u8],
    stride: u32,
    left: i32,
    top: i32,
    right: i32,
    bottom: i32,
) -> i32 {
    let mut sum_r = 0u64;
    let mut sum_g = 0u64;
    let mut sum_b = 0u64;
    let mut sum_a = 0u64;
    let su = stride as usize;
    for y in top..bottom {
        let row_off = (y as usize) * su + (left as usize) * 4;
        for x in 0..(right - left) as usize {
            let o = row_off + x * 4;
            sum_r += pixels[o] as u64;
            sum_g += pixels[o + 1] as u64;
            sum_b += pixels[o + 2] as u64;
            sum_a += pixels[o + 3] as u64;
        }
    }
    let count = ((right - left) as u64) * ((bottom - top) as u64);
    if count == 0 {
        return 0;
    }
    let avg_r = (sum_r / count) as u32;
    let avg_g = (sum_g / count) as u32;
    let avg_b = (sum_b / count) as u32;
    let avg_a = (sum_a / count) as u32;
    ((avg_a << 24) | (avg_r << 16) | (avg_g << 8) | avg_b) as i32
}

pub fn expand_alpha8_to_rgba8888(
    src_px: &[u8],
    dst_px: &mut [u8],
    width: u32,
    height: u32,
    src_stride: u32,
    dst_stride: u32,
) {
    let wu = width as usize;
    let hu = height as usize;
    let si = src_stride as usize;
    let so = dst_stride as usize;
    for y in 0..hu {
        let src = &src_px[y * si..y * si + wu];
        let dst = &mut dst_px[y * so..y * so + wu * 4];
        for x in 0..wu {
            let px = ((src[x] as u32) << 24).to_le_bytes();
            dst[x * 4..x * 4 + 4].copy_from_slice(&px);
        }
    }
}

pub fn extract_alpha_rgba_to_a8(
    src_px: &[u8],
    dst_px: &mut [u8],
    width: u32,
    height: u32,
    src_stride: u32,
    dst_stride: u32,
) {
    let wu = width as usize;
    let hu = height as usize;
    let si = src_stride as usize;
    let so = dst_stride as usize;
    for y in 0..hu {
        let src = &src_px[y * si..y * si + wu * 4];
        let dst = &mut dst_px[y * so..y * so + wu];
        for x in 0..wu {
            dst[x] = src[x * 4 + 3];
        }
    }
}

#[inline]
fn argb_to_native(argb: u32) -> u32 {
    (argb & 0xFF00_FF00) | ((argb >> 16) & 0xFF) | ((argb & 0xFF) << 16)
}

#[inline]
fn premultiply_rgba(rgba: u32) -> u32 {
    let a = rgba >> 24;
    if a == 0xFF {
        return rgba;
    }
    if a == 0x00 {
        return 0;
    }
    let r = (rgba & 0xFF) * a / 255;
    let g = ((rgba >> 8) & 0xFF) * a / 255;
    let b = ((rgba >> 16) & 0xFF) * a / 255;
    r | (g << 8) | (b << 16) | (a << 24)
}

#[inline]
fn avg_color_swar(p: u32, q: u32) -> u32 {
    (p & q) + (((p ^ q) >> 1) & 0x7F7F_7F7F)
}

pub fn draw_reply_line_pattern_rgba(
    pixels: &mut [u8],
    width: u32,
    height: u32,
    stride: u32,
    color1: i32,
    color2: i32,
    color3: i32,
    bar_height: u32,
    has_color3: bool,
) {
    let c1 = premultiply_rgba(argb_to_native(color1 as u32));
    let c2 = premultiply_rgba(argb_to_native(color2 as u32));
    let c3 = if has_color3 {
        premultiply_rgba(argb_to_native(color3 as u32))
    } else {
        0
    };
    let period = height as usize;
    let bars_total = if has_color3 {
        2 * bar_height as usize
    } else {
        bar_height as usize
    };
    let gap_size = period.saturating_sub(bars_total);
    let bar2_end = gap_size + bar_height as usize;

    let mut ref_col = [0u32; 256];
    for i in 0..period {
        let ci = if i < gap_size {
            c1
        } else if i < bar2_end {
            c2
        } else {
            c3
        };
        let ni = if i + 1 < period { i + 1 } else { 0 };
        let cn = if ni < gap_size {
            c1
        } else if ni < bar2_end {
            c2
        } else {
            c3
        };
        ref_col[i] = if ci != cn { avg_color_swar(ci, cn) } else { ci };
    }

    let wu = width as usize;
    let su = stride as usize;
    for y in 0..period {
        let row = &mut pixels[y * su..y * su + wu * 4];
        for x in 0..wu {
            let idx = (y + x) % period;
            row[x * 4..x * 4 + 4].copy_from_slice(&ref_col[idx].to_le_bytes());
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_applySoftLight<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    input_bitmap: JObject<'local>,
    output_bitmap: JObject<'local>,
    color: jint,
) -> jboolean {
    if input_bitmap.is_null()
        || output_bitmap.is_null()
        || env.is_same_object(&input_bitmap, &output_bitmap).unwrap_or(false)
    {
        return JNI_FALSE;
    }
    let raw_env = env.get_raw();
    let mut in_info = AndroidBitmapInfo::default();
    let mut out_info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, input_bitmap.as_raw(), &mut in_info)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || AndroidBitmap_getInfo(raw_env, output_bitmap.as_raw(), &mut out_info)
            != ANDROID_BITMAP_RESULT_SUCCESS
    {
        return JNI_FALSE;
    }
    if in_info.width != out_info.width
        || in_info.height != out_info.height
        || in_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || out_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || in_info.width == 0
        || in_info.height == 0
        || in_info.stride < in_info.width * 4
        || out_info.stride < out_info.width * 4
    {
        return JNI_FALSE;
    }

    let mut in_ptr: *mut c_void = std::ptr::null_mut();
    let mut out_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, input_bitmap.as_raw(), &mut in_ptr)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || in_ptr.is_null()
    {
        return JNI_FALSE;
    }
    if AndroidBitmap_lockPixels(raw_env, output_bitmap.as_raw(), &mut out_ptr)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || out_ptr.is_null()
    {
        AndroidBitmap_unlockPixels(raw_env, input_bitmap.as_raw());
        return JNI_FALSE;
    }

    let in_slice = std::slice::from_raw_parts(
        in_ptr as *const u8,
        (in_info.height * in_info.stride) as usize,
    );
    let out_slice = std::slice::from_raw_parts_mut(
        out_ptr as *mut u8,
        (out_info.height * out_info.stride) as usize,
    );
    apply_soft_light_rgba(
        in_slice,
        out_slice,
        in_info.width,
        in_info.height,
        in_info.stride,
        out_info.stride,
        color as u32,
    );

    AndroidBitmap_unlockPixels(raw_env, output_bitmap.as_raw());
    AndroidBitmap_unlockPixels(raw_env, input_bitmap.as_raw());
    JNI_TRUE
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_applyAlphaInvert<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    input_bitmap: JObject<'local>,
    output_bitmap: JObject<'local>,
    intensity: jint,
) -> jboolean {
    if input_bitmap.is_null()
        || output_bitmap.is_null()
        || env.is_same_object(&input_bitmap, &output_bitmap).unwrap_or(false)
    {
        return JNI_FALSE;
    }
    let raw_env = env.get_raw();
    let mut in_info = AndroidBitmapInfo::default();
    let mut out_info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, input_bitmap.as_raw(), &mut in_info)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || AndroidBitmap_getInfo(raw_env, output_bitmap.as_raw(), &mut out_info)
            != ANDROID_BITMAP_RESULT_SUCCESS
    {
        return JNI_FALSE;
    }
    let in_is_rgba = in_info.format == ANDROID_BITMAP_FORMAT_RGBA_8888;
    let in_is_a8 = in_info.format == ANDROID_BITMAP_FORMAT_A_8;
    let in_bpp = if in_is_rgba { 4 } else { 1 };
    if (!in_is_rgba && !in_is_a8)
        || out_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || in_info.width != out_info.width
        || in_info.height != out_info.height
        || in_info.width == 0
        || in_info.height == 0
        || in_info.stride < in_info.width * in_bpp
        || out_info.stride < out_info.width * 4
    {
        return JNI_FALSE;
    }

    let mut in_ptr: *mut c_void = std::ptr::null_mut();
    let mut out_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, input_bitmap.as_raw(), &mut in_ptr)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || in_ptr.is_null()
    {
        return JNI_FALSE;
    }
    if AndroidBitmap_lockPixels(raw_env, output_bitmap.as_raw(), &mut out_ptr)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || out_ptr.is_null()
    {
        AndroidBitmap_unlockPixels(raw_env, input_bitmap.as_raw());
        return JNI_FALSE;
    }

    let in_slice = std::slice::from_raw_parts(
        in_ptr as *const u8,
        (in_info.height * in_info.stride) as usize,
    );
    let out_slice = std::slice::from_raw_parts_mut(
        out_ptr as *mut u8,
        (out_info.height * out_info.stride) as usize,
    );
    apply_alpha_invert(
        in_slice,
        out_slice,
        in_info.width,
        in_info.height,
        in_info.stride,
        out_info.stride,
        in_is_rgba,
        intensity,
    );

    AndroidBitmap_unlockPixels(raw_env, output_bitmap.as_raw());
    AndroidBitmap_unlockPixels(raw_env, input_bitmap.as_raw());
    JNI_TRUE
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_nLibyuvARGBSaleBitmap<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    input_bitmap: JObject<'local>,
    output_bitmap: JObject<'local>,
    filter_mode: jint,
) -> jboolean {
    if input_bitmap.is_null() || output_bitmap.is_null() || !(0..=3).contains(&filter_mode) {
        return JNI_FALSE;
    }
    let raw_env = env.get_raw();
    let mut in_info = AndroidBitmapInfo::default();
    let mut out_info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, input_bitmap.as_raw(), &mut in_info)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || AndroidBitmap_getInfo(raw_env, output_bitmap.as_raw(), &mut out_info)
            != ANDROID_BITMAP_RESULT_SUCCESS
    {
        return JNI_FALSE;
    }
    if in_info.width == 0
        || in_info.height == 0
        || out_info.width == 0
        || out_info.height == 0
        || in_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || out_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || in_info.width > (i32::MAX as u32) / 4
        || out_info.width > (i32::MAX as u32) / 4
        || in_info.height > (i32::MAX as u32)
        || out_info.height > (i32::MAX as u32)
        || in_info.stride > (i32::MAX as u32)
        || out_info.stride > (i32::MAX as u32)
        || in_info.stride < in_info.width * 4
        || out_info.stride < out_info.width * 4
    {
        return JNI_FALSE;
    }

    let mut in_ptr: *mut c_void = std::ptr::null_mut();
    let mut out_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, input_bitmap.as_raw(), &mut in_ptr)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || in_ptr.is_null()
    {
        return JNI_FALSE;
    }
    if AndroidBitmap_lockPixels(raw_env, output_bitmap.as_raw(), &mut out_ptr)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || out_ptr.is_null()
    {
        AndroidBitmap_unlockPixels(raw_env, input_bitmap.as_raw());
        return JNI_FALSE;
    }

    let res = ARGBScale(
        in_ptr as *const u8,
        in_info.stride as i32,
        in_info.width as i32,
        in_info.height as i32,
        out_ptr as *mut u8,
        out_info.stride as i32,
        out_info.width as i32,
        out_info.height as i32,
        filter_mode,
    );

    AndroidBitmap_unlockPixels(raw_env, output_bitmap.as_raw());
    AndroidBitmap_unlockPixels(raw_env, input_bitmap.as_raw());
    if res == 0 {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_averageBitmapColor<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bitmap: JObject<'local>,
    left: jint,
    top: jint,
    right: jint,
    bottom: jint,
) -> jint {
    if bitmap.is_null() || left < 0 || top < 0 || right <= left || bottom <= top {
        return 0;
    }
    let raw_env = env.get_raw();
    let mut info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, bitmap.as_raw(), &mut info) != ANDROID_BITMAP_RESULT_SUCCESS
    {
        return 0;
    }
    if info.width == 0
        || info.height == 0
        || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || info.width > (i32::MAX as u32) / 4
        || info.height > (i32::MAX as u32)
        || info.stride > (i32::MAX as u32)
        || info.stride < info.width * 4
        || right > info.width as i32
        || bottom > info.height as i32
    {
        return 0;
    }

    let mut pixels_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, bitmap.as_raw(), &mut pixels_ptr)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || pixels_ptr.is_null()
    {
        return 0;
    }
    let slice = std::slice::from_raw_parts(
        pixels_ptr as *const u8,
        (info.height * info.stride) as usize,
    );
    let avg = average_bitmap_color_rgba(slice, info.stride, left, top, right, bottom);
    AndroidBitmap_unlockPixels(raw_env, bitmap.as_raw());
    avg
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_expandAlphaToBlack<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    src_bitmap: JObject<'local>,
    dst_bitmap: JObject<'local>,
) -> jboolean {
    if src_bitmap.is_null()
        || dst_bitmap.is_null()
        || env.is_same_object(&src_bitmap, &dst_bitmap).unwrap_or(false)
    {
        return JNI_FALSE;
    }
    let raw_env = env.get_raw();
    let mut src_info = AndroidBitmapInfo::default();
    let mut dst_info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, src_bitmap.as_raw(), &mut src_info)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || AndroidBitmap_getInfo(raw_env, dst_bitmap.as_raw(), &mut dst_info)
            != ANDROID_BITMAP_RESULT_SUCCESS
    {
        return JNI_FALSE;
    }
    if src_info.format != ANDROID_BITMAP_FORMAT_A_8
        || dst_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || src_info.width != dst_info.width
        || src_info.height != dst_info.height
        || src_info.width == 0
        || src_info.height == 0
        || src_info.stride < src_info.width
        || dst_info.stride < dst_info.width * 4
    {
        return JNI_FALSE;
    }

    let mut src_ptr: *mut c_void = std::ptr::null_mut();
    let mut dst_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, src_bitmap.as_raw(), &mut src_ptr)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || src_ptr.is_null()
    {
        return JNI_FALSE;
    }
    if AndroidBitmap_lockPixels(raw_env, dst_bitmap.as_raw(), &mut dst_ptr)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || dst_ptr.is_null()
    {
        AndroidBitmap_unlockPixels(raw_env, src_bitmap.as_raw());
        return JNI_FALSE;
    }

    let src_slice = std::slice::from_raw_parts(
        src_ptr as *const u8,
        (src_info.height * src_info.stride) as usize,
    );
    let dst_slice = std::slice::from_raw_parts_mut(
        dst_ptr as *mut u8,
        (dst_info.height * dst_info.stride) as usize,
    );
    expand_alpha8_to_rgba8888(
        src_slice,
        dst_slice,
        src_info.width,
        src_info.height,
        src_info.stride,
        dst_info.stride,
    );

    AndroidBitmap_unlockPixels(raw_env, dst_bitmap.as_raw());
    AndroidBitmap_unlockPixels(raw_env, src_bitmap.as_raw());
    JNI_TRUE
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_extractAlpha<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    src_bitmap: JObject<'local>,
    dst_bitmap: JObject<'local>,
) -> jboolean {
    if src_bitmap.is_null()
        || dst_bitmap.is_null()
        || env.is_same_object(&src_bitmap, &dst_bitmap).unwrap_or(false)
    {
        return JNI_FALSE;
    }
    let raw_env = env.get_raw();
    let mut src_info = AndroidBitmapInfo::default();
    let mut dst_info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, src_bitmap.as_raw(), &mut src_info)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || AndroidBitmap_getInfo(raw_env, dst_bitmap.as_raw(), &mut dst_info)
            != ANDROID_BITMAP_RESULT_SUCCESS
    {
        return JNI_FALSE;
    }
    if src_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || dst_info.format != ANDROID_BITMAP_FORMAT_A_8
        || src_info.width != dst_info.width
        || src_info.height != dst_info.height
        || src_info.width == 0
        || src_info.height == 0
        || src_info.stride < src_info.width * 4
        || dst_info.stride < dst_info.width
    {
        return JNI_FALSE;
    }

    let mut src_ptr: *mut c_void = std::ptr::null_mut();
    let mut dst_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, src_bitmap.as_raw(), &mut src_ptr)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || src_ptr.is_null()
    {
        return JNI_FALSE;
    }
    if AndroidBitmap_lockPixels(raw_env, dst_bitmap.as_raw(), &mut dst_ptr)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || dst_ptr.is_null()
    {
        AndroidBitmap_unlockPixels(raw_env, src_bitmap.as_raw());
        return JNI_FALSE;
    }

    let src_slice = std::slice::from_raw_parts(
        src_ptr as *const u8,
        (src_info.height * src_info.stride) as usize,
    );
    let dst_slice = std::slice::from_raw_parts_mut(
        dst_ptr as *mut u8,
        (dst_info.height * dst_info.stride) as usize,
    );
    extract_alpha_rgba_to_a8(
        src_slice,
        dst_slice,
        src_info.width,
        src_info.height,
        src_info.stride,
        dst_info.stride,
    );

    AndroidBitmap_unlockPixels(raw_env, dst_bitmap.as_raw());
    AndroidBitmap_unlockPixels(raw_env, src_bitmap.as_raw());
    JNI_TRUE
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_drawReplyLinePattern<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bitmap: JObject<'local>,
    color1: jint,
    color2: jint,
    color3: jint,
    bar_height: jint,
    has_color3: jboolean,
) -> jboolean {
    if bitmap.is_null() {
        return JNI_FALSE;
    }
    let raw_env = env.get_raw();
    let mut info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, bitmap.as_raw(), &mut info) != ANDROID_BITMAP_RESULT_SUCCESS
    {
        return JNI_FALSE;
    }
    if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || info.width == 0
        || info.height == 0
        || info.height > 256
        || info.width > info.height
        || info.stride < info.width * 4
        || bar_height <= 0
        || (bar_height as u32) > info.height
    {
        return JNI_FALSE;
    }

    let mut pixels_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, bitmap.as_raw(), &mut pixels_ptr)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || pixels_ptr.is_null()
    {
        return JNI_FALSE;
    }
    let slice = std::slice::from_raw_parts_mut(
        pixels_ptr as *mut u8,
        (info.height * info.stride) as usize,
    );
    draw_reply_line_pattern_rgba(
        slice,
        info.width,
        info.height,
        info.stride,
        color1,
        color2,
        color3,
        bar_height as u32,
        has_color3 != 0,
    );
    AndroidBitmap_unlockPixels(raw_env, bitmap.as_raw());
    JNI_TRUE
}

pub fn apply_multiply_rgba(
    src: &[u8],
    dst: &mut [u8],
    width: u32,
    height: u32,
    in_stride: u32,
    out_stride: u32,
    factor: f32,
) {
    let f = factor.clamp(0.0, 1.0);
    let mut lut = [0u8; 256];
    for (i, slot) in lut.iter_mut().enumerate() {
        *slot = (i as f32 * f + 0.5).min(255.0) as u8;
    }
    let w = width as usize;
    let in_s = in_stride as usize;
    let out_s = out_stride as usize;
    for y in 0..height as usize {
        let s_row = &src[y * in_s..y * in_s + w * 4];
        let d_row = &mut dst[y * out_s..y * out_s + w * 4];
        for x in 0..w {
            let off = x * 4;
            d_row[off] = lut[s_row[off] as usize];
            d_row[off + 1] = lut[s_row[off + 1] as usize];
            d_row[off + 2] = lut[s_row[off + 2] as usize];
            d_row[off + 3] = 0xFF;
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_telegram_messenger_Utilities_applyMultiply<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    input_bitmap: JObject<'local>,
    output_bitmap: JObject<'local>,
    factor: jni::sys::jfloat,
) -> jboolean {
    if input_bitmap.is_null()
        || output_bitmap.is_null()
        || env.is_same_object(&input_bitmap, &output_bitmap).unwrap_or(false)
    {
        return JNI_FALSE;
    }
    let raw_env = env.get_raw();
    let mut in_info = AndroidBitmapInfo::default();
    let mut out_info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(raw_env, input_bitmap.as_raw(), &mut in_info)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || AndroidBitmap_getInfo(raw_env, output_bitmap.as_raw(), &mut out_info)
            != ANDROID_BITMAP_RESULT_SUCCESS
    {
        return JNI_FALSE;
    }
    if in_info.width != out_info.width
        || in_info.height != out_info.height
        || in_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || out_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || in_info.width == 0
        || in_info.height == 0
        || in_info.stride < in_info.width * 4
        || out_info.stride < out_info.width * 4
    {
        return JNI_FALSE;
    }

    let mut in_ptr: *mut c_void = std::ptr::null_mut();
    let mut out_ptr: *mut c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(raw_env, input_bitmap.as_raw(), &mut in_ptr)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || in_ptr.is_null()
    {
        return JNI_FALSE;
    }
    if AndroidBitmap_lockPixels(raw_env, output_bitmap.as_raw(), &mut out_ptr)
        != ANDROID_BITMAP_RESULT_SUCCESS
        || out_ptr.is_null()
    {
        AndroidBitmap_unlockPixels(raw_env, input_bitmap.as_raw());
        return JNI_FALSE;
    }

    let in_slice = std::slice::from_raw_parts(
        in_ptr as *const u8,
        (in_info.height * in_info.stride) as usize,
    );
    let out_slice = std::slice::from_raw_parts_mut(
        out_ptr as *mut u8,
        (out_info.height * out_info.stride) as usize,
    );
    apply_multiply_rgba(
        in_slice,
        out_slice,
        in_info.width,
        in_info.height,
        in_info.stride,
        out_info.stride,
        factor,
    );

    AndroidBitmap_unlockPixels(raw_env, output_bitmap.as_raw());
    AndroidBitmap_unlockPixels(raw_env, input_bitmap.as_raw());
    JNI_TRUE
}

#[cfg(test)]
mod apply_multiply_tests {
    use super::apply_multiply_rgba;

    #[test]
    fn test_apply_multiply_clamps_and_sets_opaque_alpha() {
        let src = [200u8, 100, 10, 42, 255, 0, 50, 0];
        let mut dst = [0u8; 8];
        apply_multiply_rgba(&src, &mut dst, 2, 1, 8, 8, 0.5);
        assert_eq!(dst, [100, 50, 5, 255, 128, 0, 25, 255]);
        apply_multiply_rgba(&src, &mut dst, 2, 1, 8, 8, 2.0);
        assert_eq!(dst, [200, 100, 10, 255, 255, 0, 50, 255]);
        apply_multiply_rgba(&src, &mut dst, 2, 1, 8, 8, -1.0);
        assert_eq!(dst, [0, 0, 0, 255, 0, 0, 0, 255]);
    }
}
