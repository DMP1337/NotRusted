use once_cell::sync::Lazy;
use parking_lot::RwLock;
use std::collections::{HashMap, VecDeque};
use std::io;
use std::pin::Pin;
use std::sync::atomic::Ordering;
use std::task::{Context, Poll};
use std::time::{Duration, Instant};
use tokio::io::{AsyncRead, AsyncWrite, ReadBuf};
use tokio::net::TcpStream;

use crate::config::ZAPRET_DESYNC_ENABLED;
use crate::ws::WsError;

const DESYNC_CACHE_TTL: Duration = Duration::from_secs(30 * 60);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum DesyncMode {
    None,
    TlsRecSplitSni,
    TlsRecAndMultiSplit,
    TcpSplitSni,
}

/// Parses a TLS ClientHello record (`0x16 0x03 ...`) and returns
/// `(sni_start_in_record, sni_len)` for the first `host_name` (type 0x00).
pub fn find_tls_sni_offset(record: &[u8]) -> Option<(usize, usize)> {
    if record.len() < 9 || record[0] != 0x16 || record[1] != 0x03 {
        return None;
    }
    let rec_len = u16::from_be_bytes([record[3], record[4]]) as usize;
    let rec_end = (5 + rec_len).min(record.len());
    let mut pos = 5;

    // Handshake type must be ClientHello (0x01)
    if pos + 4 > rec_end || record[pos] != 0x01 {
        return None;
    }
    // Skip handshake header (4) + client_version (2) + random (32)
    pos += 4 + 2 + 32;
    if pos >= rec_end {
        return None;
    }

    // session_id
    let sid_len = record[pos] as usize;
    pos += 1 + sid_len;
    if pos + 2 > rec_end {
        return None;
    }

    // cipher_suites
    let cs_len = u16::from_be_bytes([record[pos], record[pos + 1]]) as usize;
    pos += 2 + cs_len;
    if pos + 1 > rec_end {
        return None;
    }

    // compression_methods
    let cm_len = record[pos] as usize;
    pos += 1 + cm_len;
    if pos + 2 > rec_end {
        return None;
    }

    // extensions
    let ext_total = u16::from_be_bytes([record[pos], record[pos + 1]]) as usize;
    pos += 2;
    let ext_end = (pos + ext_total).min(rec_end);

    while pos + 4 <= ext_end {
        let ext_type = u16::from_be_bytes([record[pos], record[pos + 1]]);
        let ext_len = u16::from_be_bytes([record[pos + 2], record[pos + 3]]) as usize;
        pos += 4;
        if pos + ext_len > ext_end {
            break;
        }
        if ext_type == 0x0000 && ext_len >= 5 {
            let list_len = u16::from_be_bytes([record[pos], record[pos + 1]]) as usize;
            let mut sni_pos = pos + 2;
            let list_end = (sni_pos + list_len).min(pos + ext_len);
            while sni_pos + 3 <= list_end {
                let name_type = record[sni_pos];
                let name_len = u16::from_be_bytes([record[sni_pos + 1], record[sni_pos + 2]]) as usize;
                sni_pos += 3;
                if sni_pos + name_len > list_end {
                    break;
                }
                if name_type == 0x00 && name_len > 0 {
                    return Some((sni_pos, name_len));
                }
                sni_pos += name_len;
            }
        }
        pos += ext_len;
    }
    None
}

/// Splits a TLS handshake record into two RFC-valid TLS records, cutting inside
/// the SNI hostname when present (analogous to zapret `tpws --tlsrec=sni`).
pub fn split_tls_client_hello_record(record: &[u8]) -> Option<(Vec<u8>, Vec<u8>)> {
    if record.len() < 7 || record[0] != 0x16 || record[1] != 0x03 {
        return None;
    }
    let rec_len = u16::from_be_bytes([record[3], record[4]]) as usize;
    if rec_len < 2 || record.len() < 5 + rec_len {
        return None;
    }

    let split_in_payload = if let Some((sni_start, sni_len)) = find_tls_sni_offset(record) {
        if sni_len >= 2 && sni_start >= 5 {
            (sni_start - 5) + (sni_len / 2)
        } else {
            rec_len.min(6).max(1)
        }
    } else {
        rec_len.min(6).max(1)
    };
    let p1_len = split_in_payload.clamp(1, rec_len - 1);
    let p2_len = rec_len - p1_len;
    let payload = &record[5..5 + rec_len];
    let trailing = &record[5 + rec_len..];

    let mut rec1 = Vec::with_capacity(5 + p1_len);
    rec1.extend_from_slice(&record[0..3]);
    rec1.extend_from_slice(&(p1_len as u16).to_be_bytes());
    rec1.extend_from_slice(&payload[..p1_len]);

    let mut rec2 = Vec::with_capacity(5 + p2_len + trailing.len());
    rec2.extend_from_slice(&record[0..3]);
    rec2.extend_from_slice(&(p2_len as u16).to_be_bytes());
    rec2.extend_from_slice(&payload[p1_len..]);
    rec2.extend_from_slice(trailing);

    Some((rec1, rec2))
}

fn build_desync_chunks(buf: &[u8], mode: DesyncMode) -> VecDeque<Vec<u8>> {
    let mut chunks = VecDeque::with_capacity(3);
    if buf.len() <= 2 {
        chunks.push_back(buf.to_vec());
        return chunks;
    }

    match mode {
        DesyncMode::None => {
            chunks.push_back(buf.to_vec());
        }
        DesyncMode::TlsRecSplitSni => {
            if let Some((r1, r2)) = split_tls_client_hello_record(buf) {
                chunks.push_back(r1);
                chunks.push_back(r2);
            } else {
                let split = buf.len().min(2).max(1);
                chunks.push_back(buf[..split].to_vec());
                chunks.push_back(buf[split..].to_vec());
            }
        }
        DesyncMode::TlsRecAndMultiSplit => {
            if let Some((r1, r2)) = split_tls_client_hello_record(buf) {
                if r1.len() > 7 {
                    chunks.push_back(r1[..7].to_vec());
                    chunks.push_back(r1[7..].to_vec());
                } else {
                    chunks.push_back(r1);
                }
                chunks.push_back(r2);
            } else if buf.len() > 3 {
                chunks.push_back(buf[..1].to_vec());
                chunks.push_back(buf[1..2].to_vec());
                chunks.push_back(buf[2..].to_vec());
            } else {
                chunks.push_back(buf.to_vec());
            }
        }
        DesyncMode::TcpSplitSni => {
            let split = if let Some((sni_start, sni_len)) = find_tls_sni_offset(buf) {
                if sni_len >= 2 {
                    (sni_start + sni_len / 2).clamp(1, buf.len() - 1)
                } else {
                    buf.len().min(2).max(1)
                }
            } else {
                buf.len().min(2).max(1)
            };
            chunks.push_back(buf[..split].to_vec());
            chunks.push_back(buf[split..].to_vec());
        }
    }
    chunks
}

pub struct DesyncTcpStream {
    inner: TcpStream,
    mode: DesyncMode,
    first_write_done: bool,
    pending_chunks: VecDeque<Vec<u8>>,
    pending_offset: usize,
}

impl DesyncTcpStream {
    pub fn new(inner: TcpStream, mode: DesyncMode) -> Self {
        Self {
            inner,
            mode,
            first_write_done: false,
            pending_chunks: VecDeque::new(),
            pending_offset: 0,
        }
    }

    fn poll_drain_pending(&mut self, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        while let Some(front) = self.pending_chunks.front() {
            let remaining = &front[self.pending_offset..];
            if remaining.is_empty() {
                self.pending_chunks.pop_front();
                self.pending_offset = 0;
                continue;
            }
            match Pin::new(&mut self.inner).poll_write(cx, remaining) {
                Poll::Ready(Ok(0)) => {
                    return Poll::Ready(Err(io::Error::new(
                        io::ErrorKind::WriteZero,
                        "failed to write desync chunk",
                    )));
                }
                Poll::Ready(Ok(n)) => {
                    self.pending_offset += n;
                    if self.pending_offset >= front.len() {
                        self.pending_chunks.pop_front();
                        self.pending_offset = 0;
                        // Flush boundary between desynced segments so TCP_NODELAY emits separate packets.
                        let _ = Pin::new(&mut self.inner).poll_flush(cx);
                    }
                }
                Poll::Ready(Err(e)) => return Poll::Ready(Err(e)),
                Poll::Pending => return Poll::Pending,
            }
        }
        Poll::Ready(Ok(()))
    }
}

impl AsyncRead for DesyncTcpStream {
    fn poll_read(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<io::Result<()>> {
        Pin::new(&mut self.inner).poll_read(cx, buf)
    }
}

impl AsyncWrite for DesyncTcpStream {
    fn poll_write(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &[u8],
    ) -> Poll<io::Result<usize>> {
        if !self.pending_chunks.is_empty() {
            match self.poll_drain_pending(cx) {
                Poll::Ready(Ok(())) => {}
                Poll::Ready(Err(e)) => return Poll::Ready(Err(e)),
                Poll::Pending => return Poll::Pending,
            }
        }

        if self.first_write_done || self.mode == DesyncMode::None || buf.is_empty() {
            return Pin::new(&mut self.inner).poll_write(cx, buf);
        }

        self.first_write_done = true;
        self.pending_chunks = build_desync_chunks(buf, self.mode);
        self.pending_offset = 0;
        let _ = self.poll_drain_pending(cx);
        Poll::Ready(Ok(buf.len()))
    }

    fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        if !self.pending_chunks.is_empty() {
            match self.poll_drain_pending(cx) {
                Poll::Ready(Ok(())) => {}
                Poll::Ready(Err(e)) => return Poll::Ready(Err(e)),
                Poll::Pending => return Poll::Pending,
            }
        }
        Pin::new(&mut self.inner).poll_flush(cx)
    }

    fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        if !self.pending_chunks.is_empty() {
            match self.poll_drain_pending(cx) {
                Poll::Ready(Ok(())) => {}
                Poll::Ready(Err(e)) => return Poll::Ready(Err(e)),
                Poll::Pending => return Poll::Pending,
            }
        }
        Pin::new(&mut self.inner).poll_shutdown(cx)
    }
}

// ---------------------------------------------------------------------------
// Adaptive per-target desync strategy cache
// ---------------------------------------------------------------------------

static DESYNC_CACHE: Lazy<RwLock<HashMap<String, (DesyncMode, Instant)>>> =
    Lazy::new(|| RwLock::new(HashMap::new()));

pub fn select_mode(key: &str) -> DesyncMode {
    if !ZAPRET_DESYNC_ENABLED.load(Ordering::Relaxed) {
        return DesyncMode::None;
    }
    let cache = DESYNC_CACHE.read();
    if let Some(&(mode, ts)) = cache.get(key) {
        if ts.elapsed() < DESYNC_CACHE_TTL {
            return mode;
        }
    }
    DesyncMode::TlsRecSplitSni
}

pub fn record_success(key: &str, mode: DesyncMode) {
    let mut cache = DESYNC_CACHE.write();
    cache.insert(key.to_string(), (mode, Instant::now()));
}

pub fn next_escalation(current: DesyncMode) -> Option<DesyncMode> {
    match current {
        DesyncMode::TlsRecSplitSni => Some(DesyncMode::TlsRecAndMultiSplit),
        DesyncMode::TlsRecAndMultiSplit => Some(DesyncMode::TcpSplitSni),
        DesyncMode::TcpSplitSni => Some(DesyncMode::None),
        DesyncMode::None => None,
    }
}

pub fn is_dpi_error(err: &WsError) -> bool {
    match err {
        WsError::Timeout => true,
        WsError::Io(e) => matches!(
            e.kind(),
            io::ErrorKind::ConnectionReset
                | io::ErrorKind::UnexpectedEof
                | io::ErrorKind::TimedOut
                | io::ErrorKind::BrokenPipe
                | io::ErrorKind::ConnectionAborted
        ),
        _ => false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn build_sample_client_hello(sni: &str) -> Vec<u8> {
        let sni_bytes = sni.as_bytes();
        let mut sni_ext = Vec::new();
        let list_len = 3 + sni_bytes.len();
        sni_ext.extend_from_slice(&0x0000u16.to_be_bytes());
        sni_ext.extend_from_slice(&((2 + list_len) as u16).to_be_bytes());
        sni_ext.extend_from_slice(&(list_len as u16).to_be_bytes());
        sni_ext.push(0x00);
        sni_ext.extend_from_slice(&(sni_bytes.len() as u16).to_be_bytes());
        sni_ext.extend_from_slice(sni_bytes);

        let mut body = Vec::new();
        body.extend_from_slice(&[0x03, 0x03]); // TLS 1.2 legacy version
        body.extend_from_slice(&[0xAA; 32]); // random
        body.push(0); // session id len
        body.extend_from_slice(&[0x00, 0x02, 0x13, 0x01]); // cipher suites
        body.extend_from_slice(&[0x01, 0x00]); // compression methods
        body.extend_from_slice(&(sni_ext.len() as u16).to_be_bytes());
        body.extend_from_slice(&sni_ext);

        let mut handshake = Vec::new();
        handshake.push(0x01); // ClientHello
        let hs_len = body.len();
        handshake.push(((hs_len >> 16) & 0xff) as u8);
        handshake.push(((hs_len >> 8) & 0xff) as u8);
        handshake.push((hs_len & 0xff) as u8);
        handshake.extend_from_slice(&body);

        let mut record = Vec::new();
        record.extend_from_slice(&[0x16, 0x03, 0x01]);
        record.extend_from_slice(&(handshake.len() as u16).to_be_bytes());
        record.extend_from_slice(&handshake);
        record
    }

    #[test]
    fn test_find_tls_sni_and_split_record() {
        let host = "kws2.web.telegram.org";
        let ch = build_sample_client_hello(host);
        let (start, len) = find_tls_sni_offset(&ch).expect("SNI not found");
        assert_eq!(&ch[start..start + len], host.as_bytes());

        let (r1, r2) = split_tls_client_hello_record(&ch).expect("split failed");
        assert_eq!(&r1[0..3], &[0x16, 0x03, 0x01]);
        assert_eq!(&r2[0..3], &[0x16, 0x03, 0x01]);

        let l1 = u16::from_be_bytes([r1[3], r1[4]]) as usize;
        let l2 = u16::from_be_bytes([r2[3], r2[4]]) as usize;
        assert_eq!(l1 + 5, r1.len());
        assert_eq!(l2 + 5, r2.len());

        let mut reassembled = Vec::new();
        reassembled.extend_from_slice(&r1[5..]);
        reassembled.extend_from_slice(&r2[5..]);
        assert_eq!(reassembled, &ch[5..]);

        // Hostname must be split across the two records
        assert!(!r1[5..].windows(host.len()).any(|w| w == host.as_bytes()));
        assert!(!r2[5..].windows(host.len()).any(|w| w == host.as_bytes()));
    }

    #[test]
    fn test_adaptive_desync_cache_escalation_and_win() {
        let key = "149.154.167.51:kws2.web.telegram.org";
        assert_eq!(select_mode(key), DesyncMode::TlsRecSplitSni);
        assert_eq!(
            next_escalation(DesyncMode::TlsRecSplitSni),
            Some(DesyncMode::TlsRecAndMultiSplit)
        );
        assert_eq!(
            next_escalation(DesyncMode::TlsRecAndMultiSplit),
            Some(DesyncMode::TcpSplitSni)
        );
        assert_eq!(next_escalation(DesyncMode::TcpSplitSni), Some(DesyncMode::None));
        assert_eq!(next_escalation(DesyncMode::None), None);

        record_success(key, DesyncMode::TlsRecAndMultiSplit);
        assert_eq!(select_mode(key), DesyncMode::TlsRecAndMultiSplit);
        assert!(is_dpi_error(&WsError::Timeout));
        assert!(is_dpi_error(&WsError::Io(io::Error::new(
            io::ErrorKind::ConnectionReset,
            "reset"
        ))));
    }
}
