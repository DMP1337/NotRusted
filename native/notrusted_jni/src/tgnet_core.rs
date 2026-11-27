use flate2::read::GzDecoder;
use std::ffi::{c_char, CStr};
use std::fs;
use std::io::{Read, Write};
use std::path::Path;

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
