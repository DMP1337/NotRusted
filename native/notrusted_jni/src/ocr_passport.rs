const LOOKUP_SIZE: usize = 4096;
const HIGH_THRESHOLD_PERCENTAGE: f64 = 0.10;
const LOW_THRESHOLD_PERCENTAGE: f64 = 0.8;

#[derive(Copy, Clone, Debug)]
pub struct HoughLine {
    pub theta: f64,
    pub r: f64,
}

#[inline]
fn calc_gradient_sobel(gray: &[u8], w: usize, h: usize) -> (Vec<i32>, Vec<u8>) {
    let mut g = vec![0i32; w * h];
    let mut dir = vec![0u8; w * h];
    if w <= 6 || h <= 6 {
        return (g, dir);
    }
    for y in 3..(h - 3) {
        let row = y * w;
        for x in 3..(w - 3) {
            let idx = row + x;
            let gx = 2 * gray[idx + 1] as i32
                + gray[idx - w + 1] as i32
                + gray[idx + w + 1] as i32
                - 2 * gray[idx - 1] as i32
                - gray[idx - w - 1] as i32
                - gray[idx + w - 1] as i32;
            let gy = 2 * gray[idx - w] as i32
                + gray[idx - w + 1] as i32
                + gray[idx - w - 1] as i32
                - 2 * gray[idx + w] as i32
                - gray[idx + w + 1] as i32
                - gray[idx + w - 1] as i32;
            g[idx] = ((gx * gx + gy * gy) as f64).sqrt() as i32;
            if gx == 0 {
                dir[idx] = 2;
            } else {
                let g_div = gy as f32 / gx as f32;
                if g_div < 0.0 {
                    if g_div < -2.41421356237 {
                        dir[idx] = 0;
                    } else if g_div < -0.414213562373 {
                        dir[idx] = 1;
                    } else {
                        dir[idx] = 2;
                    }
                } else if g_div > 2.41421356237 {
                    dir[idx] = 0;
                } else if g_div > 0.414213562373 {
                    dir[idx] = 3;
                } else {
                    dir[idx] = 2;
                }
            }
        }
    }
    (g, dir)
}

pub fn canny_edge_detect(gray: &[u8], w: usize, h: usize) -> Vec<u8> {
    if w <= 6 || h <= 6 || gray.len() < w * h {
        return vec![0u8; w * h];
    }
    let (g, dir) = calc_gradient_sobel(gray, w, h);
    let mut scratch = vec![0u8; w * h];

    for y in 1..(h - 1) {
        let row = y * w;
        for x in 1..(w - 1) {
            let idx = row + x;
            let is_max = match dir[idx] {
                0 => g[idx] > g[idx - w] && g[idx] > g[idx + w],
                1 => g[idx] > g[idx - w - 1] && g[idx] > g[idx + w + 1],
                2 => g[idx] > g[idx - 1] && g[idx] > g[idx + 1],
                _ => g[idx] > g[idx - w + 1] && g[idx] > g[idx + w - 1],
            };
            scratch[idx] = if is_max { g[idx].min(255).max(0) as u8 } else { 0 };
        }
    }

    let mut histogram = [0usize; 256];
    for &p in &scratch {
        histogram[p as usize] += 1;
    }
    let total = w * h;
    let pixels = ((total - histogram[0]) as f64 * HIGH_THRESHOLD_PERCENTAGE) as usize;
    let mut high_cutoff = 0usize;
    let mut i: isize = 255;
    while high_cutoff < pixels && i > 0 {
        high_cutoff += histogram[i as usize];
        i -= 1;
    }
    let high = i.max(1) as u8;
    let mut j = 1usize;
    while j < 255 && histogram[j] == 0 {
        j += 1;
    }
    let low = (((high as f64) + (j as f64)) * LOW_THRESHOLD_PERCENTAGE)
        .clamp(0.0, 255.0) as u8;

    let mut out = vec![0u8; total];
    let mut stack = Vec::new();
    for y in 0..h {
        for x in 0..w {
            let idx = y * w + x;
            if scratch[idx] >= high && out[idx] == 0 {
                out[idx] = 0xff;
                stack.push((x as isize, y as isize));
                while let Some((cx, cy)) = stack.pop() {
                    for dy in -1..=1 {
                        for dx in -1..=1 {
                            if dx == 0 && dy == 0 {
                                continue;
                            }
                            let nx = cx + dx;
                            let ny = cy + dy;
                            if nx >= 0 && nx < w as isize && ny >= 0 && ny < h as isize {
                                let nidx = ny as usize * w + nx as usize;
                                if out[nidx] == 0 && scratch[nidx] >= low {
                                    out[nidx] = 0xff;
                                    stack.push((nx, ny));
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    out
}

pub fn detect_lines(edges: &[u8], w: usize, h: usize, threshold: i32) -> Vec<HoughLine> {
    let neighbourhood = 4isize;
    let max_theta = 180isize;
    let theta_step = core::f64::consts::PI / max_theta as f64;
    let hough_height = ((2.0f64).sqrt() * (w.max(h) as f64) / 2.0) as isize;
    if hough_height <= 0 {
        return Vec::new();
    }
    let double_height = 2 * hough_height;
    let mut hough = vec![0i32; (max_theta * double_height) as usize];

    let cx = (w / 2) as f64;
    let cy = (h / 2) as f64;
    let mut sin_cache = [0.0f64; 180];
    let mut cos_cache = [0.0f64; 180];
    for t in 0..180 {
        let th = t as f64 * theta_step;
        sin_cache[t] = th.sin();
        cos_cache[t] = th.cos();
    }

    let mut num_points = 0usize;
    for y in 0..h {
        let row = y * w;
        let dy = y as f64 - cy;
        for x in 0..w {
            if edges[row + x] != 0 {
                let dx = x as f64 - cx;
                for t in 0..180 {
                    let r = (dx * cos_cache[t] + dy * sin_cache[t]) as isize + hough_height;
                    if r >= 0 && r < double_height {
                        hough[t * double_height as usize + r as usize] += 1;
                    }
                }
                num_points += 1;
            }
        }
    }
    if num_points == 0 {
        return Vec::new();
    }

    let mut lines = Vec::new();
    for t in 0..max_theta {
        for r in neighbourhood..(double_height - neighbourhood) {
            let peak = hough[t as usize * double_height as usize + r as usize];
            if peak > threshold {
                let mut is_max = true;
                'outer: for dx in -neighbourhood..=neighbourhood {
                    for dy in -neighbourhood..=neighbourhood {
                        let mut dt = t + dx;
                        let dr = r + dy;
                        if dt < 0 {
                            dt += max_theta;
                        } else if dt >= max_theta {
                            dt -= max_theta;
                        }
                        if hough[dt as usize * double_height as usize + dr as usize] > peak {
                            is_max = false;
                            break 'outer;
                        }
                    }
                }
                if is_max {
                    lines.push(HoughLine {
                        theta: t as f64 * theta_step,
                        r: (r - hough_height) as f64,
                    });
                }
            }
        }
    }
    lines
}

pub fn find_corner_points_gray(gray: &[u8], width: usize, height: usize) -> Option<[i32; 8]> {
    let edges = canny_edge_detect(gray, width, height);
    let lines = detect_lines(&edges, width, height, 100);

    let mut parallel_groups: Vec<Vec<HoughLine>> = vec![Vec::new(); 36];
    let mut left: Option<HoughLine> = None;
    let mut right: Option<HoughLine> = None;

    for l in lines {
        let is_horiz = l.theta > core::f64::consts::PI * 0.4 && l.theta < core::f64::consts::PI * 0.6;
        let is_vert = l.theta < core::f64::consts::PI * 0.1 || l.theta > core::f64::consts::PI * 0.9;
        if !is_horiz && !is_vert {
            continue;
        }
        if is_vert && (l.r as i32).abs() < (height as i32) / 4 {
            continue;
        }
        if is_vert {
            let rk = if l.theta < 0.5 { 1.0 } else { -1.0 };
            if left.map_or(true, |cur| cur.r > l.r * rk) {
                left = Some(l);
            }
            if right.map_or(true, |cur| cur.r < l.r * rk) {
                right = Some(l);
            }
        }
        let bucket = ((l.theta / core::f64::consts::PI * 36.0).floor() as usize).min(35);
        parallel_groups[bucket].push(l);
    }

    let largest_group = parallel_groups
        .iter()
        .max_by_key(|g| g.len())?;

    let mut top: Option<HoughLine> = None;
    let mut bottom: Option<HoughLine> = None;
    for &l in largest_group {
        if width > height {
            if top.map_or(true, |cur| cur.r > l.r) {
                top = Some(l);
            }
        } else if top.map_or(true, |cur| l.r.abs() < cur.r.abs()) {
            top = Some(l);
        }
        if bottom.map_or(true, |cur| cur.r < l.r) {
            bottom = Some(l);
        }
    }

    let (top, bottom, left, right) = (top?, bottom?, left?, right?);
    if bottom.theta <= 1.65 && bottom.theta >= 1.55 {
        return None;
    }

    let mut points = [0i32; 8];
    let (mut found_tl, mut found_tr, mut found_bl, mut found_br) = (false, false, false, false);
    let cx = width as f64 / 2.0;
    let cy = height as f64 / 2.0;
    let (ltsin, ltcos) = left.theta.sin_cos();
    let (rtsin, rtcos) = right.theta.sin_cos();
    let (ttsin, ttcos) = top.theta.sin_cos();
    let (btsin, btcos) = bottom.theta.sin_cos();

    for y in (-(height as i32) / 4)..(height as i32) {
        let yf = y as f64;
        let lx = (((left.r - ((yf - cy) * ltsin)) / ltcos) + cx) as i32;
        let ty_l = (((top.r - ((lx as f64 - cx) * ttcos)) / ttsin) + cy) as i32;
        if ty_l == y {
            points[0] = lx;
            points[1] = y;
            found_tl = true;
            if found_tr {
                break;
            }
        }
        let rx = (((right.r - ((yf - cy) * rtsin)) / rtcos) + cx) as i32;
        let ty_r = (((top.r - ((rx as f64 - cx) * ttcos)) / ttsin) + cy) as i32;
        if ty_r == y {
            points[2] = rx;
            points[3] = y;
            found_tr = true;
            if found_tl {
                break;
            }
        }
    }

    for y in (0..=(height as i32 + height as i32 / 3)).rev() {
        let yf = y as f64;
        let lx = (((left.r - ((yf - cy) * ltsin)) / ltcos) + cx) as i32;
        let by_l = (((bottom.r - ((lx as f64 - cx) * btcos)) / btsin) + cy) as i32;
        if by_l == y {
            points[4] = lx;
            points[5] = y;
            found_bl = true;
            if found_br {
                break;
            }
        }
        let rx = (((right.r - ((yf - cy) * rtsin)) / rtcos) + cx) as i32;
        let by_r = (((bottom.r - ((rx as f64 - cx) * btcos)) / btsin) + cy) as i32;
        if by_r == y {
            points[6] = rx;
            points[7] = y;
            found_br = true;
            if found_bl {
                break;
            }
        }
    }

    if found_tl && found_tr && found_bl && found_br {
        Some(points)
    } else {
        None
    }
}

pub fn binarize_bitmap_part(
    in_pixels: &[u32],
    out_pixels: &mut [u8],
    x0: usize,
    y0: usize,
    part_w: usize,
    part_h: usize,
    in_stride_u32: usize,
    out_stride: usize,
) {
    let mut histogram = [0u32; 256];
    let mut intensity_sum = 0u64;
    let total = (part_w * part_h) as f64;

    for y in 0..part_h {
        let in_row = (y0 + y) * in_stride_u32 + x0;
        for x in 0..part_w {
            let px = in_pixels[in_row + x];
            let l = (((px & 0xff) + ((px & 0xff00) >> 8) + ((px & 0xff0000) >> 16)) / 3) as usize;
            histogram[l] += 1;
            intensity_sum += l as u64;
        }
    }

    let mut threshold = 0usize;
    let mut best_sigma = 0.0f64;
    let mut first_count = 0u64;
    let mut first_sum = 0u64;

    for thresh in 0..255 {
        first_count += histogram[thresh] as u64;
        first_sum += thresh as u64 * histogram[thresh] as u64;
        let second_count = (part_w * part_h) as u64 - first_count;
        if first_count == 0 || second_count == 0 {
            continue;
        }
        let p1 = first_count as f64 / total;
        let p2 = 1.0 - p1;
        let m1 = first_sum as f64 / first_count as f64;
        let m2 = (intensity_sum - first_sum) as f64 / second_count as f64;
        let delta = m1 - m2;
        let sigma = p1 * p2 * delta * delta;
        if sigma > best_sigma {
            best_sigma = sigma;
            threshold = thresh;
        }
    }

    let thr = threshold as u32;
    for y in 0..part_h {
        let in_row = (y0 + y) * in_stride_u32 + x0;
        let out_row = (y0 + y) * out_stride + x0;
        for x in 0..part_w {
            let px = in_pixels[in_row + x];
            let dark = (px & 0xff) < thr && ((px & 0xff00) >> 8) < thr && ((px & 0xff0000) >> 16) < thr;
            out_pixels[out_row + x] = if dark { 255 } else { 0 };
        }
    }
}

pub struct GenAnn {
    inputs: usize,
    hidden_layers: usize,
    hidden: usize,
    outputs: usize,
    weights: Vec<f64>,
    output: Vec<f64>,
    lookup: Vec<f64>,
}

impl GenAnn {
    pub fn new(inputs: usize, hidden_layers: usize, hidden: usize, outputs: usize) -> Self {
        let hidden_weights = if hidden_layers > 0 {
            (inputs + 1) * hidden + (hidden_layers - 1) * (hidden + 1) * hidden
        } else {
            0
        };
        let output_weights = (if hidden_layers > 0 { hidden + 1 } else { inputs + 1 }) * outputs;
        let total_weights = hidden_weights + output_weights;
        let total_neurons = inputs + hidden * hidden_layers + outputs;

        let interval = 30.0 / LOOKUP_SIZE as f64;
        let mut lookup = Vec::with_capacity(LOOKUP_SIZE);
        for i in 0..LOOKUP_SIZE {
            let a = -15.0 + interval * i as f64;
            let v = if a < -45.0 {
                0.0
            } else if a > 45.0 {
                1.0
            } else {
                1.0 / (1.0 + (-a).exp())
            };
            lookup.push(v);
        }

        Self {
            inputs,
            hidden_layers,
            hidden,
            outputs,
            weights: vec![0.0; total_weights],
            output: vec![0.0; total_neurons],
            lookup,
        }
    }

    pub fn load_weights_le(&mut self, bytes: &[u8]) -> bool {
        if bytes.len() < self.weights.len() * 8 {
            return false;
        }
        for (i, w) in self.weights.iter_mut().enumerate() {
            let off = i * 8;
            *w = f64::from_le_bytes(bytes[off..off + 8].try_into().unwrap());
        }
        true
    }

    #[inline]
    fn act(&self, a: f64) -> f64 {
        let interval = 30.0 / LOOKUP_SIZE as f64;
        let idx = ((a + 15.0) / interval + 0.5) as isize;
        if idx <= 0 {
            self.lookup[0]
        } else if idx >= LOOKUP_SIZE as isize {
            self.lookup[LOOKUP_SIZE - 1]
        } else {
            self.lookup[idx as usize]
        }
    }

    pub fn run(&mut self, inputs: &[f64]) -> &[f64] {
        let n_in = self.inputs.min(inputs.len());
        self.output[..n_in].copy_from_slice(&inputs[..n_in]);

        let mut w_idx = 0usize;
        let mut o_idx = self.inputs;
        let mut i_idx = 0usize;

        for h in 0..self.hidden_layers {
            let prev_len = if h == 0 { self.inputs } else { self.hidden };
            for _ in 0..self.hidden {
                let mut sum = self.weights[w_idx] * -1.0;
                w_idx += 1;
                for k in 0..prev_len {
                    sum += self.weights[w_idx] * self.output[i_idx + k];
                    w_idx += 1;
                }
                self.output[o_idx] = self.act(sum);
                o_idx += 1;
            }
            i_idx += prev_len;
        }

        let ret_start = o_idx;
        let prev_len = if self.hidden_layers > 0 { self.hidden } else { self.inputs };
        for _ in 0..self.outputs {
            let mut sum = self.weights[w_idx] * -1.0;
            w_idx += 1;
            for k in 0..prev_len {
                sum += self.weights[w_idx] * self.output[i_idx + k];
                w_idx += 1;
            }
            self.output[o_idx] = self.act(sum);
            o_idx += 1;
        }
        &self.output[ret_start..ret_start + self.outputs]
    }
}

pub fn nv12_to_rgba(nv12: &[u8], width: usize, height: usize, out_rgba: &mut [u8], out_stride: usize) {
    let y_plane_len = width * height;
    if nv12.len() < y_plane_len + y_plane_len / 2 {
        return;
    }
    let uv_plane = &nv12[y_plane_len..];
    for y in 0..height {
        let y_row = y * width;
        let uv_row = (y / 2) * width;
        let dst_row = y * out_stride;
        if dst_row + width * 4 > out_rgba.len() {
            break;
        }
        for x in 0..width {
            let y_val = (nv12[y_row + x] as i32 - 16).max(0);
            let uv_idx = uv_row + (x & !1);
            let u_val = uv_plane[uv_idx] as i32 - 128;
            let v_val = uv_plane[uv_idx + 1] as i32 - 128;

            let c = 298 * y_val;
            let r = ((c + 409 * v_val + 128) >> 8).clamp(0, 255) as u8;
            let g = ((c - 100 * u_val - 208 * v_val + 128) >> 8).clamp(0, 255) as u8;
            let b = ((c + 516 * u_val + 128) >> 8).clamp(0, 255) as u8;

            let p = dst_row + x * 4;
            out_rgba[p] = r;
            out_rgba[p + 1] = g;
            out_rgba[p + 2] = b;
            out_rgba[p + 3] = 255;
        }
    }
}

#[cfg(not(test))]
mod jni_impl {
    use super::{binarize_bitmap_part, find_corner_points_gray, nv12_to_rgba, GenAnn};
    use core::ffi::{c_char, c_int, c_void};
    use jni::objects::{JByteArray, JClass, JObject};
    use jni::sys::{jint, jintArray, jobjectArray, jstring};
    use jni::JNIEnv;

    const ANDROID_BITMAP_RESULT_SUCCESS: c_int = 0;
    const ANDROID_BITMAP_FORMAT_RGBA_8888: i32 = 1;
    const ANDROID_BITMAP_FORMAT_A_8: i32 = 8;
    const AASSET_MODE_STREAMING: c_int = 2;

    #[repr(C)]
    #[derive(Default)]
    struct AndroidBitmapInfo {
        width: u32,
        height: u32,
        stride: u32,
        format: i32,
        flags: u32,
    }

    #[repr(C)]
    struct AAssetManager {
        _private: [u8; 0],
    }

    #[repr(C)]
    struct AAsset {
        _private: [u8; 0],
    }

    extern "C" {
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

        fn AAssetManager_fromJava(env: *mut c_void, asset_manager: *mut c_void) -> *mut AAssetManager;
        fn AAssetManager_open(
            mgr: *mut AAssetManager,
            filename: *const c_char,
            mode: c_int,
        ) -> *mut AAsset;
        fn AAsset_read(asset: *mut AAsset, buf: *mut c_void, count: usize) -> c_int;
        fn AAsset_close(asset: *mut AAsset);
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_messenger_MrzRecognizer_findCornerPoints(
        env: JNIEnv,
        _class: JClass,
        bitmap: JObject,
    ) -> jintArray {
        if bitmap.is_null() {
            return core::ptr::null_mut();
        }
        let raw_env = env.get_raw() as *mut c_void;
        let raw_bmp = bitmap.as_raw() as *mut c_void;
        let mut info = AndroidBitmapInfo::default();
        if AndroidBitmap_getInfo(raw_env, raw_bmp, &mut info as *mut _ as *mut c_void) != ANDROID_BITMAP_RESULT_SUCCESS
            || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        {
            return core::ptr::null_mut();
        }
        let mut raw_pixels: *mut c_void = core::ptr::null_mut();
        if AndroidBitmap_lockPixels(raw_env, raw_bmp, &mut raw_pixels) != ANDROID_BITMAP_RESULT_SUCCESS
            || raw_pixels.is_null()
        {
            return core::ptr::null_mut();
        }

        let w = info.width as usize;
        let h = info.height as usize;
        let stride_u32 = info.stride as usize / 4;
        let in_slice = core::slice::from_raw_parts(raw_pixels as *const u32, h * stride_u32);
        let mut gray = vec![0u8; w * h];
        for y in 0..h {
            for x in 0..w {
                let px = in_slice[y * stride_u32 + x];
                gray[y * w + x] =
                    (((px & 0xff) + ((px & 0xff00) >> 8) + ((px & 0xff0000) >> 16)) / 3) as u8;
            }
        }
        AndroidBitmap_unlockPixels(raw_env, raw_bmp);

        let Some(points) = find_corner_points_gray(&gray, w, h) else {
            return core::ptr::null_mut();
        };
        let Ok(arr) = env.new_int_array(8) else {
            return core::ptr::null_mut();
        };
        let _ = env.set_int_array_region(&arr, 0, &points);
        arr.into_raw()
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_messenger_MrzRecognizer_binarizeAndFindCharacters(
        mut env: JNIEnv,
        _class: JClass,
        in_bmp: JObject,
        out_bmp: JObject,
    ) -> jobjectArray {
        if in_bmp.is_null() || out_bmp.is_null() {
            return core::ptr::null_mut();
        }
        let raw_env = env.get_raw() as *mut c_void;
        let raw_in = in_bmp.as_raw() as *mut c_void;
        let raw_out = out_bmp.as_raw() as *mut c_void;
        let mut in_info = AndroidBitmapInfo::default();
        let mut out_info = AndroidBitmapInfo::default();
        if AndroidBitmap_getInfo(raw_env, raw_in, &mut in_info as *mut _ as *mut c_void) != ANDROID_BITMAP_RESULT_SUCCESS
            || AndroidBitmap_getInfo(raw_env, raw_out, &mut out_info as *mut _ as *mut c_void) != ANDROID_BITMAP_RESULT_SUCCESS
        {
            return core::ptr::null_mut();
        }
        if in_info.width != out_info.width
            || in_info.height != out_info.height
            || in_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
            || out_info.format != ANDROID_BITMAP_FORMAT_A_8
        {
            return core::ptr::null_mut();
        }
        let mut in_ptr: *mut c_void = core::ptr::null_mut();
        if AndroidBitmap_lockPixels(raw_env, raw_in, &mut in_ptr) != ANDROID_BITMAP_RESULT_SUCCESS
            || in_ptr.is_null()
        {
            return core::ptr::null_mut();
        }
        let mut out_ptr: *mut c_void = core::ptr::null_mut();
        if AndroidBitmap_lockPixels(raw_env, raw_out, &mut out_ptr) != ANDROID_BITMAP_RESULT_SUCCESS
            || out_ptr.is_null()
        {
            AndroidBitmap_unlockPixels(raw_env, raw_in);
            return core::ptr::null_mut();
        }

        let w = in_info.width as usize;
        let h = in_info.height as usize;
        let in_stride_u32 = in_info.stride as usize / 4;
        let out_stride = out_info.stride as usize;
        let in_pixels = core::slice::from_raw_parts(in_ptr as *const u32, h * in_stride_u32);
        let out_pixels = core::slice::from_raw_parts_mut(out_ptr as *mut u8, h * out_stride);

        let mut y = 0usize;
        while y < h {
            let mut x = 0usize;
            while x < w {
                let pw = 120usize.min(w - x);
                let ph = 120usize.min(h - y);
                binarize_bitmap_part(in_pixels, out_pixels, x, y, pw, ph, in_stride_u32, out_stride);
                x += 120;
            }
            y += 120;
        }

        for yy in (h / 2)..(h.saturating_sub(1)) {
            let prev = (yy - 1) * out_stride;
            let cur = yy * out_stride;
            let next = (yy + 1) * out_stride;
            for xx in 1..(w.saturating_sub(1)) {
                let mut count = 0u8;
                for row in [prev, cur, next] {
                    if out_pixels[row + xx - 1] != 0 { count += 1; }
                    if out_pixels[row + xx] != 0 { count += 1; }
                    if out_pixels[row + xx + 1] != 0 { count += 1; }
                }
                if count < 3 {
                    out_pixels[cur + xx] = 0;
                }
            }
        }

        let mut empty_rows = 0usize;
        let mut empty_ys: Vec<(usize, usize)> = Vec::new();
        for yy in ((h / 2)..h).rev() {
            let mut consec = 0usize;
            let mut max_consec = 0usize;
            for xx in 0..w {
                if out_pixels[yy * out_stride + xx] == 0 {
                    consec += 1;
                } else {
                    max_consec = max_consec.max(consec);
                    consec = 0;
                }
            }
            max_consec = max_consec.max(consec);
            if max_consec > (w / 10) * 8 {
                empty_rows += 1;
            } else if empty_rows > 0 {
                empty_ys.push((yy, yy + empty_rows));
                empty_rows = 0;
            }
        }

        let mut lines_rects: Vec<Vec<[i32; 4]>> = Vec::new();
        for pair in empty_ys.windows(2) {
            let p = pair[0];
            let next = pair[1];
            if p.0 <= next.1 {
                continue;
            }
            let line_h = p.0 - next.1;
            if line_h < 10 {
                continue;
            }
            let mut consec_cols = 0usize;
            let mut empty_xs: Vec<(usize, usize)> = Vec::new();
            for xx in 0..w {
                let mut consec_px = 0usize;
                let mut bottom_filled = 0usize;
                for yy in next.1..p.0 {
                    if out_pixels[yy * out_stride + xx] == 0 {
                        consec_px += 1;
                    } else {
                        consec_px = 0;
                        if yy > p.0.saturating_sub(3) {
                            bottom_filled += 1;
                        }
                    }
                }
                if line_h.saturating_sub(consec_px) <= line_h / 15 && bottom_filled == 0 {
                    consec_cols += 1;
                } else if consec_cols > 0 {
                    empty_xs.push((xx - consec_cols, xx));
                    consec_cols = 0;
                }
            }
            if consec_cols > 0 {
                empty_xs.push((w - consec_cols, w));
            }
            if empty_xs.len() > 30 {
                let mut found_pad = false;
                let mut rects: Vec<[i32; 4]> = Vec::new();
                for win in empty_xs.windows(2) {
                    let cur = win[0];
                    let nxt = win[1];
                    if !found_pad && cur.1 - cur.0 > w / 35 {
                        found_pad = true;
                    } else if found_pad && cur.1 - cur.0 > w / 30 {
                        if rects.len() >= 30 {
                            break;
                        } else {
                            rects.clear();
                        }
                    }
                    if found_pad {
                        let mut top = next.1;
                        let mut bottom = p.0;
                        for yy in top..bottom {
                            if (cur.1..nxt.0).any(|xx| out_pixels[yy * out_stride + xx] != 0) {
                                top = yy;
                                break;
                            }
                        }
                        for yy in (top..=bottom).rev() {
                            if yy < h && (cur.1..nxt.0).any(|xx| out_pixels[yy * out_stride + xx] != 0) {
                                bottom = yy;
                                break;
                            }
                        }
                        if bottom.saturating_sub(top) < line_h / 4 {
                            continue;
                        }
                        if rects.len() < 44 {
                            rects.push([cur.1 as i32, top as i32, nxt.0 as i32, bottom as i32]);
                        }
                    }
                }
                let r_len = rects.len();
                lines_rects.push(rects);
                if (r_len >= 44 && lines_rects.len() == 2) || (r_len >= 30 && lines_rects.len() == 3) {
                    break;
                }
            }
        }

        AndroidBitmap_unlockPixels(raw_env, raw_in);
        AndroidBitmap_unlockPixels(raw_env, raw_out);

        if lines_rects.is_empty() {
            return core::ptr::null_mut();
        }
        let Ok(rect_class) = env.find_class("android/graphics/Rect") else {
            return core::ptr::null_mut();
        };
        let Ok(rect_arr_class) = env.find_class("[Landroid/graphics/Rect;") else {
            return core::ptr::null_mut();
        };
        let Ok(outer) = env.new_object_array(lines_rects.len() as jint, &rect_arr_class, JObject::null()) else {
            return core::ptr::null_mut();
        };
        let total_lines = lines_rects.len();
        for (i, line) in lines_rects.into_iter().enumerate() {
            let Ok(inner) = env.new_object_array(line.len() as jint, &rect_class, JObject::null()) else {
                return core::ptr::null_mut();
            };
            for (j, r) in line.into_iter().enumerate() {
                if let Ok(rect_obj) = env.new_object(
                    &rect_class,
                    "(IIII)V",
                    &[
                        jni::objects::JValue::Int(r[0]),
                        jni::objects::JValue::Int(r[1]),
                        jni::objects::JValue::Int(r[2]),
                        jni::objects::JValue::Int(r[3]),
                    ],
                ) {
                    let _ = env.set_object_array_element(&inner, j as jint, rect_obj);
                }
            }
            let _ = env.set_object_array_element(&outer, (total_lines - i - 1) as jint, inner);
        }
        outer.into_raw()
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_messenger_MrzRecognizer_performRecognition(
        env: JNIEnv,
        _class: JClass,
        bitmap: JObject,
        num_rows: jint,
        num_cols: jint,
        j_asset_manager: JObject,
    ) -> jstring {
        if bitmap.is_null() || j_asset_manager.is_null() || num_rows <= 0 || num_cols <= 0 {
            return core::ptr::null_mut();
        }
        let raw_env = env.get_raw() as *mut c_void;
        let mgr = AAssetManager_fromJava(raw_env, j_asset_manager.as_raw() as *mut c_void);
        if mgr.is_null() {
            return core::ptr::null_mut();
        }
        let asset = AAssetManager_open(
            mgr,
            b"secureid_ocr_nn.dat\0".as_ptr() as *const c_char,
            AASSET_MODE_STREAMING,
        );
        if asset.is_null() {
            return core::ptr::null_mut();
        }

        let mut ann = GenAnn::new(150, 1, 90, 37);
        let mut weight_bytes = vec![0u8; ann.weights.len() * 8];
        let mut read_total = 0usize;
        while read_total < weight_bytes.len() {
            let n = AAsset_read(
                asset,
                weight_bytes[read_total..].as_mut_ptr() as *mut c_void,
                weight_bytes.len() - read_total,
            );
            if n <= 0 {
                break;
            }
            read_total += n as usize;
        }
        AAsset_close(asset);
        if !ann.load_weights_le(&weight_bytes[..read_total]) {
            return core::ptr::null_mut();
        }

        let raw_bmp = bitmap.as_raw() as *mut c_void;
        let mut info = AndroidBitmapInfo::default();
        if AndroidBitmap_getInfo(raw_env, raw_bmp, &mut info as *mut _ as *mut c_void) != ANDROID_BITMAP_RESULT_SUCCESS {
            return core::ptr::null_mut();
        }
        let mut pixels_ptr: *mut c_void = core::ptr::null_mut();
        if AndroidBitmap_lockPixels(raw_env, raw_bmp, &mut pixels_ptr) != ANDROID_BITMAP_RESULT_SUCCESS
            || pixels_ptr.is_null()
        {
            return core::ptr::null_mut();
        }

        let stride = info.stride as usize;
        let pixels = core::slice::from_raw_parts(pixels_ptr as *const u8, info.height as usize * stride);
        const ALPHABET: &[u8; 37] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZ1234567890<";
        let mut res = String::new();
        let mut nn_input = [0.0f64; 150];

        for row in 0..(num_rows as usize) {
            for col in 0..(num_cols as usize) {
                let off_x = col * 10;
                let off_y = row * 15;
                for y in 0..15 {
                    for x in 0..10 {
                        nn_input[y * 10 + x] = pixels[(off_y + y) * stride + off_x + x] as f64 / 255.0;
                    }
                }
                let nn_out = ann.run(&nn_input);
                let mut best_idx = 0usize;
                for i in 1..37 {
                    if nn_out[i] > nn_out[best_idx] {
                        best_idx = i;
                    }
                }
                res.push(ALPHABET[best_idx] as char);
            }
            if row + 1 != num_rows as usize {
                res.push('\n');
            }
        }
        AndroidBitmap_unlockPixels(raw_env, raw_bmp);

        env.new_string(&res)
            .map(|js| js.into_raw())
            .unwrap_or(core::ptr::null_mut())
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_messenger_MrzRecognizer_setYuvBitmapPixels(
        env: JNIEnv,
        _class: JClass,
        bitmap: JObject,
        jpixels: JByteArray,
    ) {
        if bitmap.is_null() || jpixels.is_null() {
            return;
        }
        let Ok(yuv) = env.convert_byte_array(&jpixels) else {
            return;
        };
        let raw_env = env.get_raw() as *mut c_void;
        let raw_bmp = bitmap.as_raw() as *mut c_void;
        let mut info = AndroidBitmapInfo::default();
        if AndroidBitmap_getInfo(raw_env, raw_bmp, &mut info as *mut _ as *mut c_void) != ANDROID_BITMAP_RESULT_SUCCESS
            || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        {
            return;
        }
        let mut bpixels: *mut c_void = core::ptr::null_mut();
        if AndroidBitmap_lockPixels(raw_env, raw_bmp, &mut bpixels) != ANDROID_BITMAP_RESULT_SUCCESS
            || bpixels.is_null()
        {
            return;
        }
        let w = info.width as usize;
        let h = info.height as usize;
        let stride = info.stride as usize;
        let out_slice = core::slice::from_raw_parts_mut(bpixels as *mut u8, h * stride);
        nv12_to_rgba(&yuv, w, h, out_slice, stride);
        AndroidBitmap_unlockPixels(raw_env, raw_bmp);
    }
}
