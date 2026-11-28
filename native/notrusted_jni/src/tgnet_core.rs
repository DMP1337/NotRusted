use flate2::read::GzDecoder;
use flate2::write::GzEncoder;
use flate2::Compression;
use std::ffi::{c_char, c_void, CStr};
use std::fs;
use std::io::{Read, Write};
use std::path::Path;
use std::sync::Mutex;

// ============================================================================
// UTF-8 validation FFI (TgNetWrapper.cpp)
// ============================================================================

#[no_mangle]
pub unsafe extern "C" fn notrusted_check_utf8(data: *const u8, len: usize) -> bool {
    if data.is_null() || len == 0 {
        return true;
    }
    let slice = std::slice::from_raw_parts(data, len);
    std::str::from_utf8(slice).is_ok()
}

// ============================================================================
// Atomic Config I/O FFI (tgnet/Config.cpp)
// ============================================================================

unsafe fn cstr_to_path<'a>(ptr: *const c_char) -> Option<&'a Path> {
    if ptr.is_null() {
        return None;
    }
    CStr::from_ptr(ptr).to_str().ok().map(Path::new)
}

pub fn config_recover_backup_path(config_path: &Path, backup_path: &Path) -> bool {
    if backup_path.exists() {
        let _ = fs::remove_file(config_path);
        return fs::rename(backup_path, config_path).is_ok();
    }
    false
}

pub fn config_read_path(config_path: &Path) -> Option<Vec<u8>> {
    let mut file = fs::File::open(config_path).ok()?;
    let file_size = file.metadata().ok()?.len();
    let mut len_buf = [0u8; 4];
    file.read_exact(&mut len_buf).ok()?;
    let size = u32::from_le_bytes(len_buf);
    if size == 0 || (size as u64) >= file_size {
        return None;
    }
    let mut data = vec![0u8; size as usize];
    file.read_exact(&mut data).ok()?;
    Some(data)
}

pub fn config_write_path(config_path: &Path, backup_path: &Path, data: &[u8]) -> bool {
    let mut has_backup_file = false;
    if config_path.exists() {
        if !backup_path.exists() {
            if fs::rename(config_path, backup_path).is_err() {
                return false;
            }
            has_backup_file = true;
        } else {
            let _ = fs::remove_file(config_path);
        }
    }

    let write_ok = (|| -> std::io::Result<()> {
        let mut file = fs::File::create(config_path)?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(config_path, fs::Permissions::from_mode(0o660));
        }
        let len_le = (data.len() as u32).to_le_bytes();
        file.write_all(&len_le)?;
        file.write_all(data)?;
        file.flush()?;
        file.sync_all()?;
        Ok(())
    })()
    .is_ok();

    if write_ok {
        if has_backup_file {
            let _ = fs::remove_file(backup_path);
        }
        true
    } else {
        let _ = fs::remove_file(config_path);
        false
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_config_recover_backup(
    config_path: *const c_char,
    backup_path: *const c_char,
) -> i32 {
    let (Some(cfg), Some(bak)) = (cstr_to_path(config_path), cstr_to_path(backup_path)) else {
        return 0;
    };
    if config_recover_backup_path(cfg, bak) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_config_read(
    config_path: *const c_char,
    out_data: *mut *mut u8,
    out_len: *mut u32,
) -> i32 {
    if out_data.is_null() || out_len.is_null() {
        return 0;
    }
    *out_data = std::ptr::null_mut();
    *out_len = 0;

    let Some(cfg) = cstr_to_path(config_path) else {
        return 0;
    };
    let Some(data) = config_read_path(cfg) else {
        return 0;
    };

    let len = data.len() as u32;
    let boxed = data.into_boxed_slice();
    *out_data = Box::into_raw(boxed) as *mut u8;
    *out_len = len;
    1
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_config_free(ptr: *mut u8, len: u32) {
    if ptr.is_null() || len == 0 {
        return;
    }
    let slice_ptr = std::ptr::slice_from_raw_parts_mut(ptr, len as usize);
    drop(Box::from_raw(slice_ptr));
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_config_write(
    config_path: *const c_char,
    backup_path: *const c_char,
    data: *const u8,
    len: u32,
) -> i32 {
    let (Some(cfg), Some(bak)) = (cstr_to_path(config_path), cstr_to_path(backup_path)) else {
        return 0;
    };
    let slice = if data.is_null() || len == 0 {
        &[]
    } else {
        std::slice::from_raw_parts(data, len as usize)
    };
    if config_write_path(cfg, bak, slice) {
        1
    } else {
        0
    }
}

// ============================================================================
// TL Binary Serialization Codec & Hot TL Types (Priority #1)
// ============================================================================

pub const TL_BOOL_TRUE: u32 = 0x9972_75b5;
pub const TL_BOOL_FALSE: u32 = 0xbc79_9737;
pub const TL_PEER_USER: u32 = 0x5951_1722;
pub const TL_PEER_CHAT: u32 = 0x36c6_019a;
pub const TL_PEER_CHANNEL: u32 = 0xa2a5_371e;
pub const TL_GZIP_PACKED: u32 = 0x3072_cfa1;
pub const TL_MSG_CONTAINER: u32 = 0x73f1_f8dc;
pub const TL_RPC_RESULT: u32 = 0xf35c_6d01;

#[inline]
pub fn calc_bytes_serialized_len(length: u32) -> u32 {
    let header = if length <= 253 { 1 } else { 4 };
    let rem = (length + header) % 4;
    let padding = if rem == 0 { 0 } else { 4 - rem };
    header + length + padding
}

pub struct TlReader<'a> {
    data: &'a [u8],
    pos: usize,
}

impl<'a> TlReader<'a> {
    pub fn new(data: &'a [u8]) -> Self {
        Self { data, pos: 0 }
    }

    pub fn position(&self) -> usize {
        self.pos
    }

    pub fn remaining(&self) -> usize {
        self.data.len().saturating_sub(self.pos)
    }

    pub fn read_u32(&mut self) -> Option<u32> {
        if self.remaining() < 4 {
            return None;
        }
        let v = u32::from_le_bytes(self.data[self.pos..self.pos + 4].try_into().ok()?);
        self.pos += 4;
        Some(v)
    }

    pub fn read_i32(&mut self) -> Option<i32> {
        self.read_u32().map(|v| v as i32)
    }

    pub fn read_u64(&mut self) -> Option<u64> {
        if self.remaining() < 8 {
            return None;
        }
        let v = u64::from_le_bytes(self.data[self.pos..self.pos + 8].try_into().ok()?);
        self.pos += 8;
        Some(v)
    }

    pub fn read_i64(&mut self) -> Option<i64> {
        self.read_u64().map(|v| v as i64)
    }

    pub fn read_f64(&mut self) -> Option<f64> {
        self.read_u64().map(f64::from_bits)
    }

    pub fn read_bool(&mut self) -> Option<bool> {
        match self.read_u32()? {
            TL_BOOL_TRUE => Some(true),
            TL_BOOL_FALSE => Some(false),
            _ => None,
        }
    }

    pub fn read_raw(&mut self, len: usize) -> Option<&'a [u8]> {
        if self.remaining() < len {
            return None;
        }
        let s = &self.data[self.pos..self.pos + len];
        self.pos += len;
        Some(s)
    }

    pub fn read_bytes(&mut self) -> Option<&'a [u8]> {
        if self.remaining() < 1 {
            return None;
        }
        let first = self.data[self.pos];
        let (len, header_len) = if first < 254 {
            self.pos += 1;
            (first as usize, 1usize)
        } else {
            if self.remaining() < 4 {
                return None;
            }
            let l = (self.data[self.pos + 1] as usize)
                | ((self.data[self.pos + 2] as usize) << 8)
                | ((self.data[self.pos + 3] as usize) << 16);
            self.pos += 4;
            (l, 4usize)
        };
        let rem = (len + header_len) % 4;
        let padding = if rem == 0 { 0 } else { 4 - rem };
        if self.remaining() < len + padding {
            return None;
        }
        let slice = &self.data[self.pos..self.pos + len];
        self.pos += len + padding;
        Some(slice)
    }

    pub fn read_string(&mut self) -> Option<&'a str> {
        let bytes = self.read_bytes()?;
        std::str::from_utf8(bytes).ok()
    }
}

pub struct TlWriter {
    buf: Vec<u8>,
}

impl TlWriter {
    pub fn new() -> Self {
        Self { buf: Vec::new() }
    }

    pub fn with_capacity(cap: usize) -> Self {
        Self {
            buf: Vec::with_capacity(cap),
        }
    }

    pub fn into_vec(self) -> Vec<u8> {
        self.buf
    }

    pub fn as_slice(&self) -> &[u8] {
        &self.buf
    }

    pub fn write_u32(&mut self, v: u32) {
        self.buf.extend_from_slice(&v.to_le_bytes());
    }

    pub fn write_i32(&mut self, v: i32) {
        self.write_u32(v as u32);
    }

    pub fn write_u64(&mut self, v: u64) {
        self.buf.extend_from_slice(&v.to_le_bytes());
    }

    pub fn write_i64(&mut self, v: i64) {
        self.write_u64(v as u64);
    }

    pub fn write_f64(&mut self, v: f64) {
        self.write_u64(v.to_bits());
    }

    pub fn write_bool(&mut self, v: bool) {
        self.write_u32(if v { TL_BOOL_TRUE } else { TL_BOOL_FALSE });
    }

    pub fn write_bytes(&mut self, data: &[u8]) {
        let len = data.len();
        let header_len = if len <= 253 {
            self.buf.push(len as u8);
            1usize
        } else {
            self.buf.push(254);
            self.buf.push((len & 0xff) as u8);
            self.buf.push(((len >> 8) & 0xff) as u8);
            self.buf.push(((len >> 16) & 0xff) as u8);
            4usize
        };
        self.buf.extend_from_slice(data);
        let rem = (len + header_len) % 4;
        let padding = if rem == 0 { 0 } else { 4 - rem };
        for _ in 0..padding {
            self.buf.push(0);
        }
    }

    pub fn write_string(&mut self, s: &str) {
        self.write_bytes(s.as_bytes());
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TlPeer {
    User(i64),
    Chat(i64),
    Channel(i64),
}

impl TlPeer {
    pub fn read(reader: &mut TlReader<'_>) -> Option<Self> {
        match reader.read_u32()? {
            TL_PEER_USER => Some(Self::User(reader.read_i64()?)),
            TL_PEER_CHAT => Some(Self::Chat(reader.read_i64()?)),
            TL_PEER_CHANNEL => Some(Self::Channel(reader.read_i64()?)),
            _ => None,
        }
    }

    pub fn write(&self, writer: &mut TlWriter) {
        match *self {
            Self::User(id) => {
                writer.write_u32(TL_PEER_USER);
                writer.write_i64(id);
            }
            Self::Chat(id) => {
                writer.write_u32(TL_PEER_CHAT);
                writer.write_i64(id);
            }
            Self::Channel(id) => {
                writer.write_u32(TL_PEER_CHANNEL);
                writer.write_i64(id);
            }
        }
    }
}

pub fn tl_gunzip_payload(compressed: &[u8]) -> Option<Vec<u8>> {
    let mut decoder = GzDecoder::new(compressed);
    let mut out = Vec::new();
    decoder.read_to_end(&mut out).ok()?;
    Some(out)
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TlContainerMessage<'a> {
    pub msg_id: i64,
    pub seqno: i32,
    pub body: &'a [u8],
}

pub fn parse_msg_container<'a>(reader: &mut TlReader<'a>) -> Option<Vec<TlContainerMessage<'a>>> {
    if reader.read_u32()? != TL_MSG_CONTAINER {
        return None;
    }
    let count = reader.read_u32()? as usize;
    if count > 1024 {
        return None;
    }
    let mut items = Vec::with_capacity(count);
    for _ in 0..count {
        let msg_id = reader.read_i64()?;
        let seqno = reader.read_i32()?;
        let bytes_len = reader.read_u32()? as usize;
        let body = reader.read_raw(bytes_len)?;
        items.push(TlContainerMessage {
            msg_id,
            seqno,
            body,
        });
    }
    Some(items)
}

pub fn parse_rpc_result<'a>(reader: &mut TlReader<'a>) -> Option<(i64, &'a [u8])> {
    if reader.read_u32()? != TL_RPC_RESULT {
        return None;
    }
    let req_msg_id = reader.read_i64()?;
    let payload = reader.read_raw(reader.remaining())?;
    Some((req_msg_id, payload))
}

// ============================================================================
// C FFI helpers for tgnet/NativeByteBuffer.cpp
// ============================================================================

#[no_mangle]
pub extern "C" fn notrusted_tl_calc_bytes_size(length: u32) -> u32 {
    calc_bytes_serialized_len(length)
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_tl_write_bytes_header(
    dst: *mut u8,
    dst_cap: u32,
    length: u32,
    out_header_len: *mut u32,
    out_padding: *mut u32,
) -> i32 {
    if dst.is_null() || out_header_len.is_null() || out_padding.is_null() {
        return 0;
    }
    let header_len = if length <= 253 { 1u32 } else { 4u32 };
    if dst_cap < header_len {
        return 0;
    }
    let slice = std::slice::from_raw_parts_mut(dst, dst_cap as usize);
    if length <= 253 {
        slice[0] = length as u8;
    } else {
        slice[0] = 254;
        slice[1] = (length & 0xff) as u8;
        slice[2] = ((length >> 8) & 0xff) as u8;
        slice[3] = ((length >> 16) & 0xff) as u8;
    }
    let rem = (length + header_len) % 4;
    let padding = if rem == 0 { 0 } else { 4 - rem };
    *out_header_len = header_len;
    *out_padding = padding;
    1
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_tl_read_bytes_header(
    src: *const u8,
    src_rem: u32,
    out_length: *mut u32,
    out_header_len: *mut u32,
    out_padding: *mut u32,
) -> i32 {
    if src.is_null()
        || src_rem < 1
        || out_length.is_null()
        || out_header_len.is_null()
        || out_padding.is_null()
    {
        return 0;
    }
    let slice = std::slice::from_raw_parts(src, src_rem as usize);
    let first = slice[0] as u32;
    let (length, header_len) = if first < 254 {
        (first, 1u32)
    } else {
        if src_rem < 4 {
            return 0;
        }
        let l = (slice[1] as u32) | ((slice[2] as u32) << 8) | ((slice[3] as u32) << 16);
        (l, 4u32)
    };
    let rem = (length + header_len) % 4;
    let padding = if rem == 0 { 0 } else { 4 - rem };
    if (src_rem as u64) < (header_len as u64) + (length as u64) + (padding as u64) {
        return 0;
    }
    *out_length = length;
    *out_header_len = header_len;
    *out_padding = padding;
    1
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_tl_gunzip(
    src: *const u8,
    src_len: u32,
    out_data: *mut *mut u8,
    out_len: *mut u32,
) -> i32 {
    if src.is_null() || src_len == 0 || out_data.is_null() || out_len.is_null() {
        return 0;
    }
    *out_data = std::ptr::null_mut();
    *out_len = 0;
    let slice = std::slice::from_raw_parts(src, src_len as usize);
    let Some(decompressed) = tl_gunzip_payload(slice) else {
        return 0;
    };
    let len = decompressed.len() as u32;
    if len == 0 {
        return 1;
    }
    let boxed = decompressed.into_boxed_slice();
    *out_data = Box::into_raw(boxed) as *mut u8;
    *out_len = len;
    1
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_tl_gzip(
    src: *const u8,
    src_len: u32,
    out_data: *mut *mut u8,
    out_len: *mut u32,
) -> i32 {
    if src.is_null() || src_len <= 4 || out_data.is_null() || out_len.is_null() {
        return 0;
    }
    *out_data = std::ptr::null_mut();
    *out_len = 0;
    let slice = std::slice::from_raw_parts(src, src_len as usize);
    let mut encoder = GzEncoder::new(Vec::new(), Compression::best());
    if encoder.write_all(slice).is_err() {
        return 0;
    }
    let Ok(compressed) = encoder.finish() else {
        return 0;
    };
    if compressed.len() >= (src_len as usize) - 4 || compressed.is_empty() {
        return 0;
    }
    let len = compressed.len() as u32;
    let boxed = compressed.into_boxed_slice();
    *out_data = Box::into_raw(boxed) as *mut u8;
    *out_len = len;
    1
}

// ============================================================================
// ByteArray FFI (tgnet/ByteArray.cpp)
// ============================================================================

#[no_mangle]
pub unsafe extern "C" fn notrusted_bytearray_alloc(len: u32) -> *mut u8 {
    if len == 0 {
        return std::ptr::null_mut();
    }
    let boxed = vec![0u8; len as usize].into_boxed_slice();
    Box::into_raw(boxed) as *mut u8
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_bytearray_copy(src: *const u8, len: u32) -> *mut u8 {
    if src.is_null() || len == 0 {
        return std::ptr::null_mut();
    }
    let slice = std::slice::from_raw_parts(src, len as usize);
    let boxed = slice.to_vec().into_boxed_slice();
    Box::into_raw(boxed) as *mut u8
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_bytearray_free(ptr: *mut u8, len: u32) {
    notrusted_config_free(ptr, len);
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_bytearray_eq(
    a: *const u8,
    a_len: u32,
    b: *const u8,
    b_len: u32,
) -> bool {
    if a_len != b_len {
        return false;
    }
    if a_len == 0 {
        return true;
    }
    if a.is_null() || b.is_null() {
        return false;
    }
    std::slice::from_raw_parts(a, a_len as usize) == std::slice::from_raw_parts(b, b_len as usize)
}

// ============================================================================
// BuffersStorage Pool FFI (tgnet/BuffersStorage.cpp)
// ============================================================================

struct BufferPoolInner {
    b8: Vec<usize>,
    b128: Vec<usize>,
    b1024: Vec<usize>,
    b4096: Vec<usize>,
    b16384: Vec<usize>,
    b32768: Vec<usize>,
    bbig: Vec<usize>,
}

impl BufferPoolInner {
    fn new() -> Self {
        Self {
            b8: Vec::with_capacity(80),
            b128: Vec::with_capacity(80),
            b1024: Vec::with_capacity(80),
            b4096: Vec::with_capacity(10),
            b16384: Vec::with_capacity(10),
            b32768: Vec::with_capacity(10),
            bbig: Vec::with_capacity(10),
        }
    }

    fn bucket_for_size(&mut self, size: u32) -> Option<(u32, usize, &mut Vec<usize>)> {
        if size <= 8 {
            Some((8, 80, &mut self.b8))
        } else if size <= 128 {
            Some((128, 80, &mut self.b128))
        } else if size <= 1024 + 200 {
            Some((1024 + 200, 80, &mut self.b1024))
        } else if size <= 4096 + 200 {
            Some((4096 + 200, 10, &mut self.b4096))
        } else if size <= 16384 + 200 {
            Some((16384 + 200, 10, &mut self.b16384))
        } else if size <= 40000 {
            Some((40000, 10, &mut self.b32768))
        } else if size <= 160000 {
            Some((160000, 10, &mut self.bbig))
        } else {
            None
        }
    }

    fn bucket_for_cap(&mut self, cap: u32) -> Option<(usize, &mut Vec<usize>)> {
        match cap {
            8 => Some((80, &mut self.b8)),
            128 => Some((80, &mut self.b128)),
            1224 => Some((80, &mut self.b1024)),
            4296 => Some((10, &mut self.b4096)),
            16584 => Some((10, &mut self.b16384)),
            40000 => Some((10, &mut self.b32768)),
            160000 => Some((10, &mut self.bbig)),
            _ => None,
        }
    }
}

pub struct BufferPool {
    inner: Mutex<BufferPoolInner>,
}

impl BufferPool {
    pub fn new() -> Self {
        Self {
            inner: Mutex::new(BufferPoolInner::new()),
        }
    }

    pub fn bucket_size(size: u32) -> u32 {
        if size <= 8 {
            8
        } else if size <= 128 {
            128
        } else if size <= 1024 + 200 {
            1024 + 200
        } else if size <= 4096 + 200 {
            4096 + 200
        } else if size <= 16384 + 200 {
            16384 + 200
        } else if size <= 40000 {
            40000
        } else if size <= 160000 {
            160000
        } else {
            0
        }
    }

    pub fn pop(&self, size: u32) -> (u32, *mut c_void) {
        let Ok(mut guard) = self.inner.lock() else {
            return (0, std::ptr::null_mut());
        };
        let Some((cap, _max, vec)) = guard.bucket_for_size(size) else {
            return (0, std::ptr::null_mut());
        };
        let ptr = if vec.is_empty() {
            std::ptr::null_mut()
        } else {
            vec.remove(0) as *mut c_void
        };
        (cap, ptr)
    }

    pub fn push(&self, capacity: u32, buf: *mut c_void) -> bool {
        if buf.is_null() {
            return true;
        }
        let Ok(mut guard) = self.inner.lock() else {
            return false;
        };
        let Some((max_count, vec)) = guard.bucket_for_cap(capacity) else {
            return false;
        };
        if vec.len() < max_count {
            vec.push(buf as usize);
            true
        } else {
            false
        }
    }
}

#[no_mangle]
pub extern "C" fn notrusted_pool_create() -> *mut c_void {
    Box::into_raw(Box::new(BufferPool::new())) as *mut c_void
}

#[no_mangle]
pub extern "C" fn notrusted_pool_bucket_size(size: u32) -> u32 {
    BufferPool::bucket_size(size)
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_pool_pop(
    pool: *mut c_void,
    size: u32,
    out_bucket_cap: *mut u32,
) -> *mut c_void {
    if pool.is_null() {
        if !out_bucket_cap.is_null() {
            *out_bucket_cap = BufferPool::bucket_size(size);
        }
        return std::ptr::null_mut();
    }
    let pool_ref = &*(pool as *const BufferPool);
    let (cap, ptr) = pool_ref.pop(size);
    if !out_bucket_cap.is_null() {
        *out_bucket_cap = cap;
    }
    ptr
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_pool_push(
    pool: *mut c_void,
    capacity: u32,
    buf: *mut c_void,
) -> i32 {
    if pool.is_null() {
        return 0;
    }
    let pool_ref = &*(pool as *const BufferPool);
    if pool_ref.push(capacity, buf) {
        1
    } else {
        0
    }
}

// ============================================================================
// ConnectionSession State (tgnet/ConnectionSession.cpp)
// ============================================================================

pub struct SessionState {
    pub session_id: i64,
    pub next_seq_no: u32,
    pub min_processed_msg_id: i64,
    pub processed_msg_ids: Vec<i64>,
    pub msgs_to_confirm: Vec<i64>,
    pub processed_sessions: Vec<i64>,
}

impl SessionState {
    pub fn new() -> Self {
        Self {
            session_id: 0,
            next_seq_no: 0,
            min_processed_msg_id: 0,
            processed_msg_ids: Vec::new(),
            msgs_to_confirm: Vec::new(),
            processed_sessions: Vec::new(),
        }
    }

    pub fn recreate(&mut self, new_session_id: i64) {
        self.processed_msg_ids.clear();
        self.msgs_to_confirm.clear();
        self.processed_sessions.clear();
        self.next_seq_no = 0;
        self.session_id = new_session_id;
    }

    pub fn generate_seqno(&mut self, increment: bool) -> u32 {
        let value = self.next_seq_no;
        if increment {
            self.next_seq_no = self.next_seq_no.wrapping_add(1);
        }
        value * 2 + if increment { 1 } else { 0 }
    }

    pub fn is_msg_processed(&self, msg_id: i64) -> i32 {
        if (msg_id & 1) == 0 {
            return 1;
        }
        if self.min_processed_msg_id != 0 && msg_id < self.min_processed_msg_id {
            return 2;
        }
        if self.processed_msg_ids.contains(&msg_id) {
            return 1;
        }
        0
    }

    pub fn add_processed_msg(&mut self, msg_id: i64) {
        if self.processed_msg_ids.len() > 300 {
            self.processed_msg_ids.sort_unstable();
            self.processed_msg_ids.drain(0..100);
            if let Some(&min_id) = self.processed_msg_ids.first() {
                self.min_processed_msg_id = min_id;
            }
        }
        self.processed_msg_ids.push(msg_id);
    }

    pub fn add_to_confirm(&mut self, msg_id: i64) {
        if !self.msgs_to_confirm.contains(&msg_id) {
            self.msgs_to_confirm.push(msg_id);
        }
    }

    pub fn drain_to_confirm(&mut self) -> Vec<i64> {
        std::mem::take(&mut self.msgs_to_confirm)
    }

    pub fn is_session_processed(&self, sid: i64) -> bool {
        self.processed_sessions.contains(&sid)
    }

    pub fn add_processed_session(&mut self, sid: i64) {
        self.processed_sessions.push(sid);
    }
}

#[no_mangle]
pub extern "C" fn notrusted_session_create() -> *mut c_void {
    Box::into_raw(Box::new(SessionState::new())) as *mut c_void
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_session_free(ptr: *mut c_void) {
    if !ptr.is_null() {
        drop(Box::from_raw(ptr as *mut SessionState));
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_session_recreate(ptr: *mut c_void, new_session_id: i64) {
    if !ptr.is_null() {
        (&mut *(ptr as *mut SessionState)).recreate(new_session_id);
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_session_set_id(ptr: *mut c_void, id: i64) {
    if !ptr.is_null() {
        (&mut *(ptr as *mut SessionState)).session_id = id;
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_session_get_id(ptr: *mut c_void) -> i64 {
    if ptr.is_null() {
        0
    } else {
        (&*(ptr as *const SessionState)).session_id
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_session_next_seqno(ptr: *mut c_void, increment: bool) -> u32 {
    if ptr.is_null() {
        0
    } else {
        (&mut *(ptr as *mut SessionState)).generate_seqno(increment)
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_session_is_msg_processed(
    ptr: *mut c_void,
    msg_id: i64,
) -> i32 {
    if ptr.is_null() {
        0
    } else {
        (&*(ptr as *const SessionState)).is_msg_processed(msg_id)
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_session_add_processed_msg(ptr: *mut c_void, msg_id: i64) {
    if !ptr.is_null() {
        (&mut *(ptr as *mut SessionState)).add_processed_msg(msg_id);
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_session_has_to_confirm(ptr: *mut c_void) -> bool {
    if ptr.is_null() {
        false
    } else {
        !(&*(ptr as *const SessionState)).msgs_to_confirm.is_empty()
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_session_add_to_confirm(ptr: *mut c_void, msg_id: i64) {
    if !ptr.is_null() {
        (&mut *(ptr as *mut SessionState)).add_to_confirm(msg_id);
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_session_drain_to_confirm(
    ptr: *mut c_void,
    out_ptr: *mut *mut i64,
    out_len: *mut u32,
) {
    if ptr.is_null() || out_ptr.is_null() || out_len.is_null() {
        return;
    }
    let items = (&mut *(ptr as *mut SessionState)).drain_to_confirm();
    let len = items.len() as u32;
    if len == 0 {
        *out_ptr = std::ptr::null_mut();
        *out_len = 0;
        return;
    }
    let boxed = items.into_boxed_slice();
    *out_ptr = Box::into_raw(boxed) as *mut i64;
    *out_len = len;
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_session_free_i64_slice(ptr: *mut i64, len: u32) {
    if !ptr.is_null() && len > 0 {
        let slice_ptr = std::ptr::slice_from_raw_parts_mut(ptr, len as usize);
        drop(Box::from_raw(slice_ptr));
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_session_is_session_processed(
    ptr: *mut c_void,
    sid: i64,
) -> bool {
    if ptr.is_null() {
        false
    } else {
        (&*(ptr as *const SessionState)).is_session_processed(sid)
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_session_add_processed_session(ptr: *mut c_void, sid: i64) {
    if !ptr.is_null() {
        (&mut *(ptr as *mut SessionState)).add_processed_session(sid);
    }
}

// ============================================================================
// Base64URL Decode (tgnet/ConnectionsManager.cpp)
// ============================================================================

#[inline]
fn b64url_val(b: u8) -> u8 {
    match b {
        b'A'..=b'Z' => b - b'A',
        b'a'..=b'z' => b - b'a' + 26,
        b'0'..=b'9' => b - b'0' + 52,
        b'-' => 62,
        b'_' => 63,
        _ => 64,
    }
}

pub fn base64url_decode(input: &str) -> Option<Vec<u8>> {
    let mut bytes = input.as_bytes();
    let mut padding_length = 0usize;
    while bytes.last() == Some(&b'=') {
        bytes = &bytes[..bytes.len() - 1];
        padding_length += 1;
    }
    if padding_length >= 3 || (padding_length > 0 && ((bytes.len() + padding_length) & 3) != 0) {
        return None;
    }
    if (bytes.len() & 3) == 1 {
        return None;
    }

    let mut out = Vec::with_capacity(((bytes.len() + 3) >> 2) * 3);
    let mut i = 0usize;
    while i < bytes.len() {
        let left = (bytes.len() - i).min(4);
        let mut c: u32 = 0;
        for t in 0..left {
            let v = b64url_val(bytes[i]);
            i += 1;
            if v == 64 {
                return None;
            }
            c |= (v as u32) << ((3 - t) * 6);
        }
        out.push((c >> 16) as u8);
        if left == 2 {
            if (c & ((1 << 16) - 1)) != 0 {
                return None;
            }
        } else {
            out.push((c >> 8) as u8);
            if left == 3 {
                if (c & ((1 << 8) - 1)) != 0 {
                    return None;
                }
            } else {
                out.push(c as u8);
            }
        }
    }
    Some(out)
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_base64url_decode(
    src: *const u8,
    src_len: u32,
    out_data: *mut *mut u8,
    out_len: *mut u32,
) -> i32 {
    if out_data.is_null() || out_len.is_null() {
        return 0;
    }
    *out_data = std::ptr::null_mut();
    *out_len = 0;
    if src.is_null() || src_len == 0 {
        return 1;
    }
    let Ok(s) = std::str::from_utf8(std::slice::from_raw_parts(src, src_len as usize)) else {
        return 0;
    };
    let Some(decoded) = base64url_decode(s) else {
        return 0;
    };
    let len = decoded.len() as u32;
    if len == 0 {
        return 1;
    }
    let boxed = decoded.into_boxed_slice();
    *out_data = Box::into_raw(boxed) as *mut u8;
    *out_len = len;
    1
}

// ============================================================================
// ByteStream Queue FFI (tgnet/ByteStream.cpp)
// ============================================================================

pub struct ByteStreamQueue {
    items: std::collections::VecDeque<usize>,
}

#[no_mangle]
pub extern "C" fn notrusted_bytestream_create() -> *mut c_void {
    Box::into_raw(Box::new(ByteStreamQueue {
        items: std::collections::VecDeque::new(),
    })) as *mut c_void
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_bytestream_free(ptr: *mut c_void) {
    if !ptr.is_null() {
        drop(Box::from_raw(ptr as *mut ByteStreamQueue));
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_bytestream_append(ptr: *mut c_void, buf: *mut c_void) {
    if !ptr.is_null() && !buf.is_null() {
        (&mut *(ptr as *mut ByteStreamQueue)).items.push_back(buf as usize);
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_bytestream_len(ptr: *mut c_void) -> u32 {
    if ptr.is_null() {
        0
    } else {
        (&*(ptr as *const ByteStreamQueue)).items.len() as u32
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_bytestream_get_at(ptr: *mut c_void, idx: u32) -> *mut c_void {
    if ptr.is_null() {
        return std::ptr::null_mut();
    }
    (&*(ptr as *const ByteStreamQueue))
        .items
        .get(idx as usize)
        .copied()
        .map(|v| v as *mut c_void)
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_bytestream_pop_front(ptr: *mut c_void) -> *mut c_void {
    if ptr.is_null() {
        return std::ptr::null_mut();
    }
    (&mut *(ptr as *mut ByteStreamQueue))
        .items
        .pop_front()
        .map(|v| v as *mut c_void)
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_bytestream_clear(ptr: *mut c_void) {
    if !ptr.is_null() {
        (&mut *(ptr as *mut ByteStreamQueue)).items.clear();
    }
}

// ============================================================================
// DownloadRequestBudget FFI (tgnet/DownloadRequestBudget.h)
// ============================================================================

pub struct DownloadBudget {
    limit: u64,
    used: Vec<((u32, bool), u64)>,
}

impl DownloadBudget {
    pub fn new(premium: bool) -> Self {
        Self {
            limit: (if premium { 16u64 } else { 2u64 }) * 1024 * 1024,
            used: Vec::with_capacity(8),
        }
    }

    pub fn account(&mut self, dc: u32, small: bool, bytes: u32) {
        let key = (dc, small);
        if let Some(entry) = self.used.iter_mut().find(|(k, _)| *k == key) {
            entry.1 = entry.1.saturating_add(bytes as u64);
        } else {
            self.used.push((key, bytes as u64));
        }
    }

    pub fn acquire(&mut self, dc: u32, small: bool, bytes: u32) -> bool {
        if bytes == 0 {
            return true;
        }
        let b = bytes as u64;
        if b > self.limit {
            return false;
        }
        let key = (dc, small);
        if let Some(entry) = self.used.iter_mut().find(|(k, _)| *k == key) {
            if entry.1 > self.limit - b {
                return false;
            }
            entry.1 += b;
        } else {
            self.used.push((key, b));
        }
        true
    }
}

#[no_mangle]
pub extern "C" fn notrusted_budget_create(premium: bool) -> *mut c_void {
    Box::into_raw(Box::new(DownloadBudget::new(premium))) as *mut c_void
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_budget_free(ptr: *mut c_void) {
    if !ptr.is_null() {
        drop(Box::from_raw(ptr as *mut DownloadBudget));
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_budget_account(
    ptr: *mut c_void,
    dc: u32,
    small: bool,
    bytes: u32,
) {
    if !ptr.is_null() {
        (&mut *(ptr as *mut DownloadBudget)).account(dc, small, bytes);
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_budget_acquire(
    ptr: *mut c_void,
    dc: u32,
    small: bool,
    bytes: u32,
) -> bool {
    if ptr.is_null() {
        false
    } else {
        (&mut *(ptr as *mut DownloadBudget)).acquire(dc, small, bytes)
    }
}

// ============================================================================
// Pipe / EventFD Drain FFI (tgnet/EventObject.cpp)
// ============================================================================

#[no_mangle]
pub unsafe extern "C" fn notrusted_drain_pipe(fd: i32) {
    #[cfg(unix)]
    {
        let mut ch: u8 = 0;
        while libc::read(fd, &mut ch as *mut u8 as *mut c_void, 1) > 0 {}
    }
    #[cfg(not(unix))]
    let _ = fd;
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_drain_eventfd(fd: i32) {
    #[cfg(unix)]
    {
        let mut count: u64 = 0;
        let _ = libc::read(fd, &mut count as *mut u64 as *mut c_void, 8);
    }
    #[cfg(not(unix))]
    let _ = fd;
}

// ============================================================================
// Obfuscated2 Init & CTR Stream Setup (tgnet/Connection.cpp)
// ============================================================================

pub(crate) fn fill_os_random(buf: &mut [u8]) -> bool {
    #[cfg(unix)]
    {
        static URANDOM_FD: std::sync::OnceLock<i32> = std::sync::OnceLock::new();
        let fd = *URANDOM_FD.get_or_init(|| unsafe {
            libc::open(
                b"/dev/urandom\0".as_ptr() as *const libc::c_char,
                libc::O_RDONLY | libc::O_CLOEXEC,
            )
        });
        if fd < 0 {
            return false;
        }
        let mut offset = 0usize;
        while offset < buf.len() {
            let n = unsafe {
                libc::read(
                    fd,
                    buf[offset..].as_mut_ptr() as *mut c_void,
                    buf.len() - offset,
                )
            };
            if n > 0 {
                offset += n as usize;
            } else if n < 0 && std::io::Error::last_os_error().raw_os_error() == Some(libc::EINTR) {
                continue;
            } else {
                return false;
            }
        }
        true
    }
    #[cfg(not(unix))]
    {
        use std::sync::atomic::{AtomicU64, Ordering};
        static COUNTER: AtomicU64 = AtomicU64::new(0x9e37_79b9_7f4a_7c15);
        let t = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_nanos() as u64)
            .unwrap_or(0x1234_5678_9abc_def0);
        let mut x = t ^ COUNTER.fetch_add(0x9e37_79b9_7f4a_7c15, Ordering::Relaxed);
        for chunk in buf.chunks_mut(8) {
            x ^= x >> 12;
            x ^= x << 25;
            x ^= x >> 27;
            let bytes = x.wrapping_mul(0x2545_f491_4f6c_dd1d).to_le_bytes();
            let n = chunk.len().min(8);
            chunk[..n].copy_from_slice(&bytes[..n]);
        }
        true
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_obfuscated2_init(
    out_64: *mut u8,
    proto_tag: u8,
    is_tls: bool,
    use_secret: bool,
    dc_id: i16,
    secret: *const u8,
    secret_len: u32,
    out_enc_ctr: *mut *mut c_void,
    out_dec_ctr: *mut *mut c_void,
) -> bool {
    if out_64.is_null() || out_enc_ctr.is_null() || out_dec_ctr.is_null() {
        return false;
    }

    let mut bytes = [0u8; 64];
    loop {
        if !fill_os_random(&mut bytes) {
            return false;
        }
        let val = u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]);
        let val2 = u32::from_le_bytes([bytes[4], bytes[5], bytes[6], bytes[7]]);
        if is_tls
            || (bytes[0] != 0xef
                && val != 0x44414548
                && val != 0x54534f50
                && val != 0x20544547
                && val != 0x4954504f
                && val != 0xeeeeeeee
                && val != 0xdddddddd
                && val != 0x02010316
                && val2 != 0x00000000)
        {
            bytes[56] = proto_tag;
            bytes[57] = proto_tag;
            bytes[58] = proto_tag;
            bytes[59] = proto_tag;
            if use_secret {
                let dc_bytes = dc_id.to_le_bytes();
                bytes[60] = dc_bytes[0];
                bytes[61] = dc_bytes[1];
            }
            break;
        }
    }

    let sec = if use_secret && !secret.is_null() && secret_len > 0 {
        std::slice::from_raw_parts(secret, secret_len as usize)
    } else {
        &[]
    };

    let mut fwd = [0u8; 48];
    fwd.copy_from_slice(&bytes[8..56]);
    if use_secret && !sec.is_empty() {
        let mut key: [u8; 32] = fwd[0..32].try_into().unwrap();
        crate::tgnet_crypto::obfuscated_key_with_secret(&mut key, sec);
        fwd[0..32].copy_from_slice(&key);
    }
    let mut enc_ctr = Box::new(crate::tgnet_crypto::Aes256CtrStream::new(
        &fwd[0..32].try_into().unwrap(),
        &fwd[32..48].try_into().unwrap(),
    ));

    let mut rev = [0u8; 48];
    for a in 0..48 {
        rev[a] = bytes[55 - a];
    }
    if use_secret && !sec.is_empty() {
        let mut key: [u8; 32] = rev[0..32].try_into().unwrap();
        crate::tgnet_crypto::obfuscated_key_with_secret(&mut key, sec);
        rev[0..32].copy_from_slice(&key);
    }
    let dec_ctr = Box::new(crate::tgnet_crypto::Aes256CtrStream::new(
        &rev[0..32].try_into().unwrap(),
        &rev[32..48].try_into().unwrap(),
    ));

    let mut tmp = [0u8; 64];
    enc_ctr.process(&bytes, &mut tmp);
    bytes[56..64].copy_from_slice(&tmp[56..64]);
    std::ptr::copy_nonoverlapping(bytes.as_ptr(), out_64, 64);

    *out_enc_ctr = Box::into_raw(enc_ctr) as *mut c_void;
    *out_dec_ctr = Box::into_raw(dec_ctr) as *mut c_void;
    true
}

// ============================================================================
// SOCKS5 Handshake Packet Builders (tgnet/ConnectionSocket.cpp)
// ============================================================================

#[no_mangle]
pub unsafe extern "C" fn notrusted_socks5_build_auth(
    user: *const u8,
    user_len: u8,
    pass: *const u8,
    pass_len: u8,
    out: *mut u8,
) -> u32 {
    if out.is_null() {
        return 0;
    }
    let ul = user_len as usize;
    let pl = pass_len as usize;
    let slice = std::slice::from_raw_parts_mut(out, 3 + ul + pl);
    slice[0] = 0x01;
    slice[1] = user_len;
    if ul > 0 && !user.is_null() {
        std::ptr::copy_nonoverlapping(user, slice[2..].as_mut_ptr(), ul);
    }
    slice[2 + ul] = pass_len;
    if pl > 0 && !pass.is_null() {
        std::ptr::copy_nonoverlapping(pass, slice[3 + ul..].as_mut_ptr(), pl);
    }
    (3 + ul + pl) as u32
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_socks5_build_connect(
    is_ipv6: bool,
    ip_bytes: *const u8,
    port_host: u16,
    out: *mut u8,
) -> u32 {
    if ip_bytes.is_null() || out.is_null() {
        return 0;
    }
    let ip_len = if is_ipv6 { 16usize } else { 4usize };
    let slice = std::slice::from_raw_parts_mut(out, 4 + ip_len + 2);
    slice[0] = 0x05;
    slice[1] = 0x01;
    slice[2] = 0x00;
    slice[3] = if is_ipv6 { 0x04 } else { 0x01 };
    std::ptr::copy_nonoverlapping(ip_bytes, slice[4..].as_mut_ptr(), ip_len);
    let port_be = port_host.to_be_bytes();
    slice[4 + ip_len] = port_be[0];
    slice[4 + ip_len + 1] = port_be[1];
    (4 + ip_len + 2) as u32
}

// ============================================================================
// OS CSPRNG & FileLog Backend (tgnet/*)
// ============================================================================

#[no_mangle]
pub unsafe extern "C" fn notrusted_random_bytes(buf: *mut u8, len: u32) -> bool {
    if len == 0 {
        return true;
    }
    if buf.is_null() {
        return false;
    }
    fill_os_random(std::slice::from_raw_parts_mut(buf, len as usize))
}

static FILELOG_FILE: std::sync::Mutex<Option<std::fs::File>> = std::sync::Mutex::new(None);

pub fn filelog_init_path(path: &str) {
    if path.is_empty() {
        return;
    }
    if let Ok(mut guard) = FILELOG_FILE.lock() {
        if guard.is_none() {
            if let Ok(f) = std::fs::File::create(path) {
                *guard = Some(f);
            }
        }
    }
}

pub fn filelog_write_msg(level: i32, msg: &str) {
    #[cfg(target_os = "android")]
    {
        extern "C" {
            fn __android_log_write(
                prio: i32,
                tag: *const std::os::raw::c_char,
                text: *const std::os::raw::c_char,
            ) -> i32;
        }
        let prio = match level {
            3 => 7, // ANDROID_LOG_FATAL
            2 => 6, // ANDROID_LOG_ERROR
            1 => 5, // ANDROID_LOG_WARN
            _ => 3, // ANDROID_LOG_DEBUG
        };
        if let Ok(c_msg) = std::ffi::CString::new(msg) {
            unsafe {
                __android_log_write(prio, b"tgnet\0".as_ptr() as *const _, c_msg.as_ptr());
            }
        }
    }
    if let Ok(mut guard) = FILELOG_FILE.lock() {
        if let Some(ref mut f) = *guard {
            use std::io::Write;
            let label = match level {
                3 => "FATAL ERROR",
                2 => "error",
                1 => "warning",
                _ => "debug",
            };
            let ts = std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .map(|d| d.as_millis())
                .unwrap_or(0);
            let _ = writeln!(f, "{ts} {label}: {msg}");
            let _ = f.flush();
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_filelog_init(path: *const std::os::raw::c_char) {
    if path.is_null() {
        return;
    }
    if let Ok(s) = std::ffi::CStr::from_ptr(path).to_str() {
        filelog_init_path(s);
    }
}

#[no_mangle]
pub unsafe extern "C" fn notrusted_filelog_write(
    level: i32,
    msg: *const std::os::raw::c_char,
) {
    if msg.is_null() {
        return;
    }
    let s = std::ffi::CStr::from_ptr(msg).to_string_lossy();
    filelog_write_msg(level, &s);
}
