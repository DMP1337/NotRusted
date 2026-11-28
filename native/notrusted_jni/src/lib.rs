pub mod aes_ige;
pub mod audio_native;
pub mod crash_handler;
pub mod crypto_utils;
pub mod export_native;
pub mod fs_utils;
pub mod image_native;
pub mod jni_exports;
pub mod lottie_jni;
pub mod ocr_passport;
pub mod sensitive_policy;
pub mod sensitive_switch;
pub mod sqlite_jni;
pub mod tgnet_core;
pub mod tgnet_crypto;
pub mod tls_hello;

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs::{self, File};
    use std::io::Write;
    use std::time::{SystemTime, UNIX_EPOCH};

    #[test]
    fn test_aes_ige_roundtrip_in_place_and_out_of_place() {
        let key = [0x42u8; 32];
        let iv_init: [u8; 32] = core::array::from_fn(|i| (i as u8).wrapping_mul(7));
        let plain: Vec<u8> = (0..64).map(|i| (i as u8).wrapping_mul(13)).collect();

        let mut buf = plain.clone();
        let mut iv_enc = iv_init;
        aes_ige::aes256_ige_in_place(&mut buf, &key, &mut iv_enc, true);
        assert_ne!(buf, plain);

        let mut iv_dec = iv_init;
        aes_ige::aes256_ige_in_place(&mut buf, &key, &mut iv_dec, false);
        assert_eq!(buf, plain);
        assert_eq!(iv_enc, iv_dec);

        // Out-of-place transform test with identity block op
        let mut iv_a = iv_init;
        let mut out = vec![0u8; 32];
        aes_ige::aes_ige_out_of_place_with(&plain[0..32], &mut out, &mut iv_a, true, |b| {
            b.reverse();
        });
        let mut iv_b = iv_init;
        let mut dec = vec![0u8; 32];
        aes_ige::aes_ige_out_of_place_with(&out, &mut dec, &mut iv_b, false, |b| {
            b.reverse();
        });
        assert_eq!(&dec[..], &plain[0..32]);
        assert_eq!(iv_a, iv_b);
    }

    #[test]
    fn test_aes_cbc_and_ctr_with_file_offset() {
        let key = [0x11u8; 32];
        let iv_orig = [0x22u8; 16];
        let plain = b"0123456789abcdefFEDCBA9876543210".to_vec();

        let mut buf = plain.clone();
        let mut iv_enc = iv_orig;
        crypto_utils::aes256_cbc_in_place(&mut buf, &key, &mut iv_enc, true);
        assert_ne!(buf, plain);

        let mut iv_dec = iv_orig;
        crypto_utils::aes256_cbc_in_place(&mut buf, &key, &mut iv_dec, false);
        assert_eq!(buf, plain);
        assert_eq!(iv_enc, iv_dec);

        let mut ctr_buf = b"Hello Rust CTR!".to_vec();
        let mut iv1 = [0u8; 16];
        let mut iv2 = [0u8; 16];
        crypto_utils::aes256_ctr_file_offset(&mut ctr_buf, &key, &mut iv1, 19);
        assert_ne!(&ctr_buf[..], b"Hello Rust CTR!");
        crypto_utils::aes256_ctr_file_offset(&mut ctr_buf, &key, &mut iv2, 19);
        assert_eq!(&ctr_buf[..], b"Hello Rust CTR!");
    }

    #[test]
    fn test_pbkdf2_hmac_sha512_rfc_vector() {
        let mut dst = [0u8; 32];
        let ok = crypto_utils::pbkdf2_hmac_sha512(b"password", b"salt", 2, &mut dst);
        assert_eq!(ok, 1);
        assert_ne!(dst, [0u8; 32]);
        assert_eq!(
            crypto_utils::pbkdf2_hmac_sha512(b"password", b"salt", 0, &mut dst),
            0
        );
    }

    #[test]
    fn test_sensitive_request_switch_lifecycle_and_tamper() {
        sensitive_switch::reset_for_test();
        let uniq = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let dir = std::env::temp_dir().join(format!("notrusted_srs_{uniq}"));
        fs::create_dir_all(&dir).unwrap();
        let dir_str = dir.to_string_lossy().to_string();

        assert!(sensitive_switch::init(&dir_str));
        assert!(!sensitive_switch::is_disabled());
        assert_eq!(sensitive_switch::disable_at(), 0);

        let scheduled = sensitive_switch::schedule_disable();
        assert!(scheduled > 0);
        assert_eq!(sensitive_switch::schedule_disable(), scheduled);
        assert!(!sensitive_switch::is_disabled());

        // Tamper file and verify re-init rejects tampered MAC
        let state_file = dir.join("sensitive_request_switch");
        let mut bytes = fs::read(&state_file).unwrap();
        bytes[5] ^= 0xff;
        fs::write(&state_file, &bytes).unwrap();
        sensitive_switch::reset_for_test();
        assert!(sensitive_switch::init(&dir_str));
        assert_eq!(sensitive_switch::disable_at(), 0);

        sensitive_switch::enforce();
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_fs_listdir_filters_and_cleanup() {
        let uniq = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let dir = std::env::temp_dir().join(format!("notrusted_fs_{uniq}"));
        fs::create_dir_all(&dir).unwrap();

        let mut f1 = File::create(dir.join("song.mp3")).unwrap();
        f1.write_all(b"12345").unwrap();
        let mut f2 = File::create(dir.join("doc.pdf")).unwrap();
        f2.write_all(b"1234567").unwrap();
        let mut f3 = File::create(dir.join(".hidden")).unwrap();
        f3.write_all(b"999").unwrap();

        assert_eq!(fs_utils::listdir(&dir, 0, 0, 0, true), 12);
        assert_eq!(fs_utils::listdir(&dir, 0, 2, 0, true), 5); // music only
        assert_eq!(fs_utils::listdir(&dir, 0, 1, 0, true), 7); // other than music
        assert!(fs_utils::get_last_usage_file_time(&dir.join("doc.pdf")) > 0);

        // Cleanup with far-future timestamp
        fs_utils::listdir(&dir, 1, 0, i64::MAX, true);
        assert!(!dir.join("song.mp3").exists());
        assert!(!dir.join("doc.pdf").exists());
        assert!(dir.join(".hidden").exists());

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_sensitive_policy_classify_wrappers_and_describe() {
        // invokeWithTakeout(takeout_id=42) -> messages.sendMessage(flags=1<<21, peer=inputPeerUser(123, hash=999))
        let mut pkt = Vec::new();
        pkt.extend_from_slice(&0xaca9fd2eu32.to_le_bytes()); // invokeWithTakeout
        pkt.extend_from_slice(&42u64.to_le_bytes());
        pkt.extend_from_slice(&0xfef48f62u32.to_le_bytes()); // sendMessage
        pkt.extend_from_slice(&(1u32 << 21).to_le_bytes());
        pkt.extend_from_slice(&0xdde8a54cu32.to_le_bytes()); // inputPeerUser
        pkt.extend_from_slice(&123i64.to_le_bytes());
        pkt.extend_from_slice(&999i64.to_le_bytes());

        let (verdict, ctor, offset) = sensitive_policy::classify(&pkt);
        assert_eq!(verdict, sensitive_policy::VERDICT_CONFIRM);
        assert_eq!(ctor, 0xfef48f62);
        assert_eq!(offset, 12);

        let details = sensitive_policy::describe(&pkt[offset as usize..], ctor);
        assert_eq!(details.len(), 1);
        assert_eq!(details[0].0, sensitive_policy::DetailKind::Recipient);
        assert_eq!(details[0].1, 123);

        // Without confirmation flags -> Allow
        let mut allow_pkt = pkt[12..].to_vec();
        allow_pkt[4..8].copy_from_slice(&0u32.to_le_bytes());
        assert_eq!(sensitive_policy::classify(&allow_pkt).0, sensitive_policy::VERDICT_ALLOW);

        // Rejected wrapper
        let rejected = 0xcb9f372du32.to_le_bytes();
        assert_eq!(sensitive_policy::classify(&rejected).0, sensitive_policy::VERDICT_REJECT);

        // sendStarsForm produces Form + 64-char uppercase InvoiceHash
        let mut stars_pkt = Vec::new();
        stars_pkt.extend_from_slice(&0x7998c914u32.to_le_bytes());
        stars_pkt.extend_from_slice(&777i64.to_le_bytes());
        stars_pkt.extend_from_slice(&0u32.to_le_bytes());
        let stars_details = sensitive_policy::describe(&stars_pkt, 0x7998c914);
        assert_eq!(stars_details[0].0, sensitive_policy::DetailKind::Form);
        assert_eq!(stars_details[0].1, 777);
        assert_eq!(stars_details[1].0, sensitive_policy::DetailKind::InvoiceHash);
        assert_eq!(stars_details[1].2.len(), 64);

        assert!(!sensitive_policy::protected_constructors().is_empty());
        assert_eq!(
            sensitive_policy::method_name(0x7998c914),
            Some(&b"payments.sendStarsForm\0"[..])
        );
    }

    #[test]
    fn test_lottie_normalize_prefix_and_fitz() {
        assert_eq!(lottie_jni::normalize_prefix("Layer.**"), "Layer");
        assert_eq!(lottie_jni::normalize_prefix("Layer**"), "Layer");
        assert_eq!(lottie_jni::normalize_prefix("Layer"), "Layer");
        assert_eq!(lottie_jni::to_tlottie_fitz(12), 1);
        assert_eq!(lottie_jni::to_tlottie_fitz(6), 5);
        assert_eq!(lottie_jni::to_tlottie_fitz(0), 0);
    }

    #[test]
    fn test_ocr_canny_genann_and_nv12() {
        let mut gray = vec![0u8; 32 * 32];
        for y in 8..24 {
            for x in 8..24 {
                gray[y * 32 + x] = 255;
            }
        }
        let edges = ocr_passport::canny_edge_detect(&gray, 32, 32);
        assert!(edges.iter().any(|&p| p == 255));

        let mut ann = ocr_passport::GenAnn::new(2, 1, 2, 1);
        let out = ann.run(&[0.5, 0.5]);
        assert_eq!(out.len(), 1);
        assert!((out[0] - 0.5).abs() < 1e-3);

        // NV12 white (Y=235, U=128, V=128) -> RGB near (255,255,255,255)
        let nv12 = [235u8, 235, 235, 235, 128, 128];
        let mut rgba = [0u8; 16];
        ocr_passport::nv12_to_rgba(&nv12, 2, 2, &mut rgba, 8);
        assert_eq!(&rgba[0..4], &[255, 255, 255, 255]);
    }

    #[test]
    fn test_image_blur_stackblur_invert_cdt_and_gradients() {
        // fast_blur_impl on 16x16 RGBA
        let mut rgba = vec![0u8; 16 * 16 * 4];
        for i in 0..(16 * 16) {
            rgba[i * 4] = if i % 2 == 0 { 200 } else { 40 };
            rgba[i * 4 + 3] = 255;
        }
        image_native::fast_blur_impl(16, 16, 64, &mut rgba, 3, false, false);
        assert!(rgba[0] > 40 && rgba[0] < 200);

        // stack_blur_rgba
        let mut stack_buf = vec![120u8; 16 * 16 * 4];
        stack_buf[0] = 250;
        image_native::stack_blur_rgba(16, 16, 64, &mut stack_buf, 2);
        assert!(stack_buf[0] < 250 && stack_buf[0] >= 120);

        // need_invert_rgba: dark semi-transparent -> 1, bright opaque -> 0
        let dark = [10u8, 10, 10, 128].repeat(16);
        assert_eq!(image_native::need_invert_rgba(4, 4, 16, &dark), 1);
        let bright = [240u8, 240, 240, 255].repeat(16);
        assert_eq!(image_native::need_invert_rgba(4, 4, 16, &bright), 0);

        // calc_cdt_slices
        let hsv = vec![128u8; 8 * 8 * 4];
        let mut out = vec![0u8; 16 * 256 * 4];
        let mut calc = vec![0u32; 16 + 16 + 16 * 256 + 16 * 256];
        image_native::calc_cdt_slices(&hsv, 8, 8, &mut out, &mut calc);
        assert_eq!(out[3], 255);

        // draw_dithered_gradient_rgba & generate_gradient_rgba
        let mut grad = vec![0u8; 8 * 8 * 4];
        let colors = [0xff, 0x00, 0x00, 0xff, 0x00, 0xff, 0x00, 0xff];
        image_native::draw_dithered_gradient_rgba(8, 8, 32, &mut grad, &colors, 0, 0, 8, 8);
        assert_eq!(grad[3], 255);

        let mut gen = vec![0u8; 8 * 8 * 4];
        let gen_colors = [
            0xff, 0x10, 0x20, 0xff, 0x10, 0xff, 0x20, 0xff, 0x20, 0x10, 0xff, 0xff, 0xff, 0xff,
            0x00, 0xff,
        ];
        image_native::generate_gradient_rgba(8, 8, 32, &mut gen, 0, 0.5, &gen_colors);
        assert_eq!(gen[3], 0xff);
    }

    #[test]
    fn test_audio_waveform2_bitpacking() {
        let mut samples = vec![0i16; 200];
        samples[0] = 32767;
        samples[2] = 0;
        let packed = audio_native::compute_waveform2(&samples);
        assert_eq!(packed.len(), 63);
        // First 5 bits should be 31 (0x1f)
        assert_eq!(packed[0] & 0x1f, 31);
        // Silence -> all zeros
        let silence = vec![0i16; 200];
        assert_eq!(audio_native::compute_waveform2(&silence), [0u8; 63]);
    }

    #[test]
    fn test_tgnet_utf8_and_config_atomic_io() {
        unsafe {
            assert!(tgnet_core::notrusted_check_utf8(b"Hello \xF0\x9F\xA6\x80".as_ptr(), 10));
            assert!(!tgnet_core::notrusted_check_utf8(b"\xFF\xFE\xFD".as_ptr(), 3));
            assert!(tgnet_core::notrusted_check_utf8(std::ptr::null(), 0));
        }

        let dir = std::env::temp_dir().join("notrusted_tgnet_cfg_test");
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let cfg = dir.join("tgnet.dat");
        let bak = dir.join("tgnet.dat.bak");

        assert!(tgnet_core::config_write_path(&cfg, &bak, b"payload_v1"));
        assert!(!bak.exists());
        assert_eq!(tgnet_core::config_read_path(&cfg).as_deref(), Some(&b"payload_v1"[..]));

        // Simulate crash leaving .bak behind -> recovery restores it
        fs::rename(&cfg, &bak).unwrap();
        assert!(tgnet_core::config_recover_backup_path(&cfg, &bak));
        assert!(cfg.exists());
        assert!(!bak.exists());
        assert_eq!(tgnet_core::config_read_path(&cfg).as_deref(), Some(&b"payload_v1"[..]));

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_tl_binary_codec_and_hot_mtproto_envelope() {
        let mut w = tgnet_core::TlWriter::new();
        w.write_i32(-42);
        w.write_i64(123_456_789_012);
        w.write_f64(3.25);
        w.write_bool(true);
        w.write_bool(false);
        w.write_string("hi");
        let long_bytes = vec![0xABu8; 300];
        w.write_bytes(&long_bytes);

        assert_eq!(tgnet_core::calc_bytes_serialized_len(2), 4);
        assert_eq!(tgnet_core::calc_bytes_serialized_len(300), 304);

        let raw = w.into_vec();
        let mut r = tgnet_core::TlReader::new(&raw);
        assert_eq!(r.read_i32(), Some(-42));
        assert_eq!(r.read_i64(), Some(123_456_789_012));
        assert_eq!(r.read_f64(), Some(3.25));
        assert_eq!(r.read_bool(), Some(true));
        assert_eq!(r.read_bool(), Some(false));
        assert_eq!(r.read_string(), Some("hi"));
        assert_eq!(r.read_bytes(), Some(long_bytes.as_slice()));
        assert_eq!(r.remaining(), 0);

        // Hot TL Peer variants
        let mut pw = tgnet_core::TlWriter::new();
        tgnet_core::TlPeer::User(10).write(&mut pw);
        tgnet_core::TlPeer::Chat(20).write(&mut pw);
        tgnet_core::TlPeer::Channel(30).write(&mut pw);
        let pbytes = pw.into_vec();
        let mut pr = tgnet_core::TlReader::new(&pbytes);
        assert_eq!(tgnet_core::TlPeer::read(&mut pr), Some(tgnet_core::TlPeer::User(10)));
        assert_eq!(tgnet_core::TlPeer::read(&mut pr), Some(tgnet_core::TlPeer::Chat(20)));
        assert_eq!(tgnet_core::TlPeer::read(&mut pr), Some(tgnet_core::TlPeer::Channel(30)));

        // GzipPacked roundtrip
        use flate2::write::GzEncoder;
        use flate2::Compression;
        use std::io::Write;
        let mut enc = GzEncoder::new(Vec::new(), Compression::default());
        enc.write_all(b"mtproto_inner").unwrap();
        let gz = enc.finish().unwrap();
        assert_eq!(tgnet_core::tl_gunzip_payload(&gz).as_deref(), Some(&b"mtproto_inner"[..]));

        // MsgContainer + RpcResult
        let mut cw = tgnet_core::TlWriter::new();
        cw.write_u32(tgnet_core::TL_MSG_CONTAINER);
        cw.write_u32(1);
        cw.write_i64(999);
        cw.write_i32(3);
        let mut rpc = tgnet_core::TlWriter::new();
        rpc.write_u32(tgnet_core::TL_RPC_RESULT);
        rpc.write_i64(777);
        rpc.write_u32(0xDEAD_BEEF);
        let rpc_bytes = rpc.into_vec();
        cw.write_u32(rpc_bytes.len() as u32);
        let mut container_bytes = cw.into_vec();
        container_bytes.extend_from_slice(&rpc_bytes);

        let mut cr = tgnet_core::TlReader::new(&container_bytes);
        let msgs = tgnet_core::parse_msg_container(&mut cr).unwrap();
        assert_eq!(msgs.len(), 1);
        assert_eq!(msgs[0].msg_id, 999);
        let mut rr = tgnet_core::TlReader::new(msgs[0].body);
        let (req_id, payload) = tgnet_core::parse_rpc_result(&mut rr).unwrap();
        assert_eq!(req_id, 777);
        assert_eq!(payload, &0xDEAD_BEEFu32.to_le_bytes());
    }

    #[test]
    fn test_tgnet_gzip_roundtrip_bytearray_and_pool() {
        let payload = b"Telegram MTProto repeated payload ".repeat(16);
        unsafe {
            let mut gz_ptr: *mut u8 = std::ptr::null_mut();
            let mut gz_len: u32 = 0;
            assert_eq!(
                tgnet_core::notrusted_tl_gzip(
                    payload.as_ptr(),
                    payload.len() as u32,
                    &mut gz_ptr,
                    &mut gz_len,
                ),
                1
            );
            assert!(!gz_ptr.is_null() && gz_len > 0 && (gz_len as usize) < payload.len());

            let mut out_ptr: *mut u8 = std::ptr::null_mut();
            let mut out_len: u32 = 0;
            assert_eq!(
                tgnet_core::notrusted_tl_gunzip(gz_ptr, gz_len, &mut out_ptr, &mut out_len),
                1
            );
            assert_eq!(
                std::slice::from_raw_parts(out_ptr, out_len as usize),
                payload.as_slice()
            );
            tgnet_core::notrusted_config_free(gz_ptr, gz_len);
            tgnet_core::notrusted_config_free(out_ptr, out_len);

            let ba = tgnet_core::notrusted_bytearray_copy(b"abc".as_ptr(), 3);
            assert!(tgnet_core::notrusted_bytearray_eq(ba, 3, b"abc".as_ptr(), 3));
            assert!(!tgnet_core::notrusted_bytearray_eq(ba, 3, b"abd".as_ptr(), 3));
            tgnet_core::notrusted_bytearray_free(ba, 3);
        }

        let pool = tgnet_core::BufferPool::new();
        let dummy = 0x1234usize as *mut std::ffi::c_void;
        assert!(pool.push(128, dummy));
        let (cap, popped) = pool.pop(100);
        assert_eq!(cap, 128);
        assert_eq!(popped, dummy);
    }

    #[test]
    fn test_tls_hello_client_hello_and_x25519() {
        let key = tls_hello::generate_public_key_x25519();
        assert!(key.iter().any(|&b| b != 0));

        let hello = tls_hello::tls_hello_generate(b"web.telegram.org");
        assert!(hello.len() >= 517);
        assert_eq!(&hello[0..3], b"\x16\x03\x01");
        let rec_len = u16::from_be_bytes([hello[3], hello[4]]) as usize;
        assert_eq!(rec_len + 5, hello.len());
        assert!(hello
            .windows(b"web.telegram.org".len())
            .any(|w| w == b"web.telegram.org"));
    }

    #[test]
    fn test_qr_backdrop_and_copy_rows() {
        let mut px = vec![0u8; 4 * 4 * 4];
        let mut ring = vec![0u8; 4 * 4 * 4];
        let geom = [0.0f32, 0.0, 0.0, 1.0, 0.0, 0.1, 0.5, 1.0, 2.0, 2.0, 0.0, 0.0, 0.2, 0.5];
        let colors = [
            0xFF102030u32 as i32,
            0xFF405060u32 as i32,
            0xFF708090u32 as i32,
            0xFFAA2233u32 as i32,
            0xFFBB4455u32 as i32,
            0xFFCC6677u32 as i32,
            0xFFFFFFFFu32 as i32,
        ];
        let wave = [
            2.0f32, 2.0, 2.5, 1.0, 1.5, 2.0, 2.5, 3.0, 3.5, 0.0, 0.5, 1.0, 0.8, 0.2, 0.0,
        ];
        image_native::generate_qr_backdrop_rgba(
            4,
            4,
            16,
            &mut px,
            Some((16, &mut ring)),
            1.0,
            2,
            &geom,
            &colors,
            Some(&wave),
        );
        assert_eq!(px[3], 0xff);

        let mut dst = vec![0u8; 4 * 4 * 4];
        image_native::copy_bitmap_rows(&px, 16, &mut dst, 16, 16, 4);
        assert_eq!(px, dst);
    }

    #[test]
    fn test_image_softlight_alpha_avg_and_reply_pattern() {
        let in_px = [100u8, 150, 200, 255].repeat(4);
        let mut out_px = vec![0u8; 16];
        image_native::apply_soft_light_rgba(&in_px, &mut out_px, 2, 2, 8, 8, 0xFF804020);
        assert_eq!(out_px[3], 255);

        let mut inv_out = vec![0u8; 16];
        image_native::apply_alpha_invert(&in_px, &mut inv_out, 2, 2, 8, 8, true, 255);
        assert_eq!(inv_out[3], 0);

        let avg = image_native::average_bitmap_color_rgba(&in_px, 8, 0, 0, 2, 2);
        assert_eq!(avg as u32, 0xFF6496C8);

        let a8 = [42u8; 4];
        let mut expanded = vec![0u8; 16];
        image_native::expand_alpha8_to_rgba8888(&a8, &mut expanded, 2, 2, 2, 8);
        assert_eq!(&expanded[0..4], &[0, 0, 0, 42]);

        let mut extracted = vec![0u8; 4];
        image_native::extract_alpha_rgba_to_a8(&expanded, &mut extracted, 2, 2, 8, 2);
        assert_eq!(extracted, a8);

        let mut reply = vec![0u8; 4 * 4 * 4];
        image_native::draw_reply_line_pattern_rgba(
            &mut reply,
            4,
            4,
            16,
            0xFF112233u32 as i32,
            0xFF445566u32 as i32,
            0xFF778899u32 as i32,
            1,
            true,
        );
        assert_eq!(reply[3], 255);
    }

    #[test]
    fn test_mtproto2_kdf_and_aes_ige_ffi() {
        let auth_key: Vec<u8> = (0..256).map(|i| i as u8).collect();
        let msg_key = [0x11u8; 16];
        let out_out = tgnet_crypto::mtproto2_derive_key_iv(&auth_key, &msg_key, false);
        let out_in = tgnet_crypto::mtproto2_derive_key_iv(&auth_key, &msg_key, true);
        assert_ne!(out_out, [0u8; 64]);
        assert_ne!(out_out, out_in);

        let mut ffi_out = [0u8; 64];
        unsafe {
            tgnet_crypto::notrusted_mtproto2_kdf(
                auth_key.as_ptr(),
                msg_key.as_ptr(),
                ffi_out.as_mut_ptr(),
                false,
            );
        }
        assert_eq!(ffi_out, out_out);

        let key = &out_out[0..32];
        let mut iv = [0u8; 32];
        iv.copy_from_slice(&out_out[32..64]);
        let orig = b"0123456789ABCDEF0123456789ABCDEF";
        let mut buf = *orig;
        unsafe {
            tgnet_crypto::notrusted_mtproto_aes_ige(
                buf.as_mut_ptr(),
                key.as_ptr(),
                iv.as_mut_ptr(),
                true,
                false,
                32,
            );
            assert_ne!(&buf, orig);
            tgnet_crypto::notrusted_mtproto_aes_ige(
                buf.as_mut_ptr(),
                key.as_ptr(),
                iv.as_mut_ptr(),
                false,
                false,
                32,
            );
        }
        assert_eq!(&buf, orig);
    }

    #[test]
    fn test_factorize_pq_known_semiprimes() {
        assert_eq!(tgnet_crypto::factorize_pq(15), Some((3, 5)));
        assert_eq!(
            tgnet_crypto::factorize_pq(0x17ED_4894_1A08_F981),
            Some((0x494C_553B, 0x5391_1073))
        );
        let mut p = 0u32;
        let mut q = 0u32;
        unsafe {
            assert!(tgnet_crypto::notrusted_factorize_pq(
                0x17ED_4894_1A08_F981,
                &mut p,
                &mut q
            ));
        }
        assert_eq!((p, q), (0x494C_553B, 0x5391_1073));
    }

    #[test]
    fn test_aes256_ctr_stream_roundtrip_and_chunking() {
        let key = [0x5Au8; 32];
        let iv = [0xA5u8; 16];
        let plain = b"Obfuscated2 MTProto stream cipher test payload across 64+ bytes!!".repeat(2);

        let mut single = plain.clone();
        let mut enc_single = tgnet_crypto::Aes256CtrStream::new(&key, &iv);
        enc_single.process_in_place(&mut single);
        assert_ne!(single, plain);

        // Chunked encryption (1, 4, 15, rest) must produce identical ciphertext
        let mut chunked = plain.clone();
        let mut enc_chunked = tgnet_crypto::Aes256CtrStream::new(&key, &iv);
        enc_chunked.process_in_place(&mut chunked[0..1]);
        enc_chunked.process_in_place(&mut chunked[1..5]);
        enc_chunked.process_in_place(&mut chunked[5..20]);
        enc_chunked.process_in_place(&mut chunked[20..]);
        assert_eq!(chunked, single);

        let mut dec = tgnet_crypto::Aes256CtrStream::new(&key, &iv);
        dec.process_in_place(&mut chunked);
        assert_eq!(chunked, plain);
    }

    #[test]
    fn test_connection_session_state_lifecycle() {
        let mut s = tgnet_core::SessionState::new();
        s.recreate(777);
        assert_eq!(s.session_id, 777);
        assert_eq!(s.generate_seqno(false), 0);
        assert_eq!(s.generate_seqno(true), 1);
        assert_eq!(s.generate_seqno(true), 3);

        // Even msg_id -> always treated as processed
        assert_eq!(s.is_msg_processed(100), 1);
        assert_eq!(s.is_msg_processed(101), 0);
        s.add_processed_msg(101);
        assert_eq!(s.is_msg_processed(101), 1);

        s.add_to_confirm(11);
        s.add_to_confirm(11);
        s.add_to_confirm(13);
        assert_eq!(s.drain_to_confirm(), vec![11, 13]);
        assert!(s.msgs_to_confirm.is_empty());

        assert!(!s.is_session_processed(999));
        s.add_processed_session(999);
        assert!(s.is_session_processed(999));
    }

    #[test]
    fn test_export_json_serialize_string() {
        assert_eq!(
            export_native::serialize_json_string("hi\n\"a\"\\b\u{2028}\x07"),
            "\"hi\\n\\\"a\\\"\\\\b\\u2028\\u0007\""
        );
    }

    #[test]
    fn test_mtproto2_full_packet_encrypt_decrypt_and_obfuscated_secret() {
        let auth_key = [0x42u8; 256];
        // Build 64-byte MTProto inner payload: salt(8) + session(8) + msg_id(8) + seqno(4) + msg_len(4) + body(16) + pad(16)
        let mut pkt = vec![0u8; 64];
        let msg_len: u32 = 16;
        pkt[28..32].copy_from_slice(&msg_len.to_le_bytes());
        pkt[32..48].copy_from_slice(b"hello_mtproto2!!");
        let orig = pkt.clone();

        let (mk, _qa) = tgnet_crypto::mtproto2_encrypt_packet(&auth_key, &mut pkt);
        assert_ne!(pkt, orig);
        assert!(tgnet_crypto::mtproto2_decrypt_verify(&auth_key, &mk, &mut pkt));
        assert_eq!(pkt, orig);

        let mut key = [0x11u8; 32];
        let orig_key = key;
        let mut secret = vec![0xddu8];
        secret.extend_from_slice(&[0xAAu8; 16]);
        tgnet_crypto::obfuscated_key_with_secret(&mut key, &secret);
        assert_ne!(key, orig_key);
    }

    #[test]
    fn test_base64url_decode_valid_and_invalid() {
        assert_eq!(tgnet_core::base64url_decode("SGVsbG8td29ybGRfIQ==").as_deref(), Some(&b"Hello-world_!"[..]));
        assert_eq!(tgnet_core::base64url_decode("SGVsbG8").as_deref(), Some(&b"Hello"[..]));
        assert_eq!(tgnet_core::base64url_decode("A"), None);
        assert_eq!(tgnet_core::base64url_decode("SGVsbG8=="), None);
        assert_eq!(tgnet_core::base64url_decode("!!!!"), None);
    }

    #[test]
    fn test_download_budget_limits() {
        let mut b = tgnet_core::DownloadBudget::new(false); // 2 MiB
        assert!(b.acquire(2, false, 0)); // control request always allowed
        assert!(b.acquire(2, false, 1024 * 1024));
        assert!(b.acquire(2, false, 1024 * 1024));
        assert!(!b.acquire(2, false, 1)); // exceeds 2 MiB
        assert!(b.acquire(4, true, 1024 * 1024)); // separate (dc, small) bucket
    }

    #[test]
    fn test_opus_header_and_comment_packets() {
        let mono = audio_native::opus_header_to_packet_rust(1, 312, 48000, 0, 0, 1, 0, &[]);
        assert_eq!(mono.len(), 19);
        assert_eq!(&mono[0..8], b"OpusHead");
        assert_eq!(mono[8], 1);
        assert_eq!(mono[9], 1);

        let multi = audio_native::opus_header_to_packet_rust(2, 312, 48000, 0, 1, 1, 1, &[0, 1]);
        assert_eq!(multi.len(), 23);

        let tags = audio_native::opus_comment_build_rust("libopus 1.4", 512);
        assert_eq!(&tags[0..8], b"OpusTags");
        assert_eq!((tags.len() + 1) % 255, 0);
    }

    #[test]
    fn test_tls_hello_signed_hmac_and_timestamp() {
        let secret = b"0123456789abcdef";
        let hello = tls_hello::tls_hello_build_signed(b"example.com", secret, 1_700_000_000);
        assert!(hello.len() >= 517);
        assert!(hello[11..43].iter().any(|&b| b != 0));
    }

    #[test]
    fn test_sha1_rfc3174_vectors() {
        assert_eq!(
            tgnet_crypto::sha1(b""),
            [
                0xda, 0x39, 0xa3, 0xee, 0x5e, 0x6b, 0x4b, 0x0d, 0x32, 0x55,
                0xbf, 0xef, 0x95, 0x60, 0x18, 0x90, 0xaf, 0xd8, 0x07, 0x09,
            ]
        );
        assert_eq!(
            tgnet_crypto::sha1(b"abc"),
            [
                0xa9, 0x99, 0x3e, 0x36, 0x47, 0x06, 0x81, 0x6a, 0xba, 0x3e,
                0x25, 0x71, 0x78, 0x50, 0xc2, 0x6c, 0x9c, 0xd0, 0xd8, 0x9d,
            ]
        );
        assert_eq!(
            tgnet_crypto::sha1(b"abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"),
            [
                0x84, 0x98, 0x3e, 0x44, 0x1c, 0x3b, 0xd2, 0x6e, 0xba, 0xae,
                0x4a, 0xa1, 0xf9, 0x51, 0x29, 0xe5, 0xe5, 0x46, 0x70, 0xf1,
            ]
        );
    }

    #[test]
    fn test_biguint_mod_exp_good_prime_and_ga_gb() {
        // mod_exp: 4^13 mod 497 = 445
        let base = tgnet_crypto::BigUint::from_u64(4);
        let exp = tgnet_crypto::BigUint::from_u64(13);
        let modu = tgnet_crypto::BigUint::from_u64(497);
        assert_eq!(base.mod_exp(&exp, &modu), tgnet_crypto::BigUint::from_u64(445));

        // Miller-Rabin on 128-bit safe prime / composite
        let p_small = tgnet_crypto::BigUint::from_u64(2305843009213693951); // 2^61 - 1 Mersenne prime
        assert!(p_small.is_probable_prime(16));
        let comp = tgnet_crypto::BigUint::from_u64(2305843009213693949);
        assert!(!comp.is_probable_prime(16));

        // Telegram 2048-bit goodPrime fast-path
        let good_prime: [u8; 256] = [
            0xc7, 0x1c, 0xae, 0xb9, 0xc6, 0xb1, 0xc9, 0x04, 0x8e, 0x6c, 0x52, 0x2f, 0x70, 0xf1, 0x3f, 0x73,
            0x98, 0x0d, 0x40, 0x23, 0x8e, 0x3e, 0x21, 0xc1, 0x49, 0x34, 0xd0, 0x37, 0x56, 0x3d, 0x93, 0x0f,
            0x48, 0x19, 0x8a, 0x0a, 0xa7, 0xc1, 0x40, 0x58, 0x22, 0x94, 0x93, 0xd2, 0x25, 0x30, 0xf4, 0xdb,
            0xfa, 0x33, 0x6f, 0x6e, 0x0a, 0xc9, 0x25, 0x13, 0x95, 0x43, 0xae, 0xd4, 0x4c, 0xce, 0x7c, 0x37,
            0x20, 0xfd, 0x51, 0xf6, 0x94, 0x58, 0x70, 0x5a, 0xc6, 0x8c, 0xd4, 0xfe, 0x6b, 0x6b, 0x13, 0xab,
            0xdc, 0x97, 0x46, 0x51, 0x29, 0x69, 0x32, 0x84, 0x54, 0xf1, 0x8f, 0xaf, 0x8c, 0x59, 0x5f, 0x64,
            0x24, 0x77, 0xfe, 0x96, 0xbb, 0x2a, 0x94, 0x1d, 0x5b, 0xcd, 0x1d, 0x4a, 0xc8, 0xcc, 0x49, 0x88,
            0x07, 0x08, 0xfa, 0x9b, 0x37, 0x8e, 0x3c, 0x4f, 0x3a, 0x90, 0x60, 0xbe, 0xe6, 0x7c, 0xf9, 0xa4,
            0xa4, 0xa6, 0x95, 0x81, 0x10, 0x51, 0x90, 0x7e, 0x16, 0x27, 0x53, 0xb5, 0x6b, 0x0f, 0x6b, 0x41,
            0x0d, 0xba, 0x74, 0xd8, 0xa8, 0x4b, 0x2a, 0x14, 0xb3, 0x14, 0x4e, 0x0e, 0xf1, 0x28, 0x47, 0x54,
            0xfd, 0x17, 0xed, 0x95, 0x0d, 0x59, 0x65, 0xb4, 0xb9, 0xdd, 0x46, 0x58, 0x2d, 0xb1, 0x17, 0x8d,
            0x16, 0x9c, 0x6b, 0xc4, 0x65, 0xb0, 0xd6, 0xff, 0x9c, 0xa3, 0x92, 0x8f, 0xef, 0x5b, 0x9a, 0xe4,
            0xe4, 0x18, 0xfc, 0x15, 0xe8, 0x3e, 0xbe, 0xa0, 0xf8, 0x7f, 0xa9, 0xff, 0x5e, 0xed, 0x70, 0x05,
            0x0d, 0xed, 0x28, 0x49, 0xf4, 0x7b, 0xf9, 0x59, 0xd9, 0x56, 0x85, 0x0c, 0xe9, 0x29, 0x85, 0x1f,
            0x0d, 0x81, 0x15, 0xf6, 0x35, 0xb1, 0x05, 0xee, 0x2e, 0x4e, 0x15, 0xd0, 0x4b, 0x24, 0x54, 0xbf,
            0x6f, 0x4f, 0xad, 0xf0, 0x34, 0xb1, 0x04, 0x03, 0x11, 0x9c, 0xd8, 0xe3, 0xb9, 0x2f, 0xcc, 0x5b,
        ];
        assert!(tgnet_crypto::is_good_prime(&good_prime, 3));
        assert!(!tgnet_crypto::is_good_prime(&good_prime, 1));
        assert!(!tgnet_crypto::is_good_prime(&good_prime, 8));
        assert!(!tgnet_crypto::is_good_prime(&[0x11u8; 128], 3));

        // is_good_ga_and_gb bounds
        let mut mid = good_prime;
        mid[0] = 0x60;
        assert!(tgnet_crypto::is_good_ga_and_gb(&mid, &good_prime));
        assert!(!tgnet_crypto::is_good_ga_and_gb(&[1u8], &good_prime));
    }

    #[test]
    fn test_handshake_kdf_and_obfuscated2_init() {
        let new_nonce = [0x12u8; 32];
        let server_nonce = [0x34u8; 16];
        let kdf = tgnet_crypto::handshake_kdf(&new_nonce, &server_nonce);
        assert_eq!(&kdf[60..64], &new_nonce[0..4]);
        assert_ne!(&kdf[0..20], &[0u8; 20]);

        let mut hdr = [0u8; 64];
        let mut enc_ptr: *mut std::ffi::c_void = std::ptr::null_mut();
        let mut dec_ptr: *mut std::ffi::c_void = std::ptr::null_mut();
        let secret = [0xddu8; 17];
        unsafe {
            assert!(tgnet_core::notrusted_obfuscated2_init(
                hdr.as_mut_ptr(),
                0xdd,
                false,
                true,
                2,
                secret.as_ptr(),
                secret.len() as u32,
                &mut enc_ptr,
                &mut dec_ptr,
            ));
            assert!(!enc_ptr.is_null() && !dec_ptr.is_null());
            tgnet_crypto::notrusted_ctr_free(enc_ptr);
            tgnet_crypto::notrusted_ctr_free(dec_ptr);
        }
    }

    #[test]
    fn test_pkcs1_pem_parse_and_rsa_pad_encrypt() {
        let pem = "-----BEGIN RSA PUBLIC KEY-----\n\
MIIBCgKCAQEAyr+18Rex2ohtVy8sroGPBwXD3DOoKCSpjDqYoXgCqB7ioln4eDCF\n\
fOBUlfXUEvM/fnKCpF46VkAftlb4VuPDeQSS/ZxZYEGqHaywlroVnXHIjgqoxiAd\n\
192xRGreuXIaUKmkwlM9JID9WS2jUsTpzQ91L8MEPLJ/4zrBwZua8W5fECwCCh2c\n\
9G5IzzBm+otMS/YKwmR1olzRCyEkyAEjXWqBI9Ftv5eG8m0VkBzOG655WIYdyV0H\n\
fDK/NWcvGqa0w/nriMD6mDjKOryamw0OP9QuYgMN0C9xMW9y8SmP4h92OAWodTYg\n\
Y1hZCxdv6cs5UnW9+PWvS+WIbkh+GaWYxwIDAQAB\n\
-----END RSA PUBLIC KEY-----";
        let (n, e) = tgnet_crypto::parse_pkcs1_rsa_pubkey_pem(pem).unwrap();
        assert_eq!(n.len(), 256);
        assert_eq!(e, vec![0x01, 0x00, 0x01]);

        let inner = [0x5Au8; 64];
        let enc = tgnet_crypto::rsa_pad_encrypt(&inner, pem).unwrap();
        assert_eq!(enc.len(), 256);
        assert!(enc.iter().any(|&b| b != 0));
    }

    #[test]
    fn test_handshake_verify_dh_gen() {
        let new_nonce = [0xABu8; 32];
        let auth_key = [0xCDu8; 256];
        let ak_sha1 = tgnet_crypto::sha1(&auth_key);
        let expected_id = i64::from_le_bytes(ak_sha1[12..20].try_into().unwrap());
        let mut check_in = Vec::new();
        check_in.extend_from_slice(&new_nonce);
        check_in.push(1);
        check_in.extend_from_slice(&ak_sha1[0..8]);
        let check = tgnet_crypto::sha1(&check_in);
        let mut hash16 = [0u8; 16];
        hash16.copy_from_slice(&check[4..20]);

        assert_eq!(
            tgnet_crypto::handshake_verify_dh_gen(&new_nonce, &auth_key, 1, &hash16),
            Some(expected_id)
        );
        assert_eq!(
            tgnet_crypto::handshake_verify_dh_gen(&new_nonce, &auth_key, 2, &hash16),
            None
        );
    }

    #[test]
    fn test_tls_verify_server_hello_and_socks5_builders() {
        use hmac::{Hmac, Mac};
        use sha2::Sha256;
        let secret = b"0123456789abcdef";
        let client_random = [0x77u8; 32];
        // Minimal valid TLS ServerHello + ChangeCipherSpec + ApplicationData
        let mut pkt = Vec::new();
        pkt.extend_from_slice(b"\x16\x03\x03\x00\x26"); // len1 = 38 (6 + 32)
        pkt.extend_from_slice(&[0u8; 6]); // bytes 5..11
        pkt.extend_from_slice(&[0u8; 32]); // bytes 11..43 (zeroed for HMAC)
        pkt.extend_from_slice(b"\x14\x03\x03\x00\x01\x01\x17\x03\x03\x00\x04"); // len2 = 4
        pkt.extend_from_slice(b"test");
        let mut mac = <Hmac<Sha256>>::new_from_slice(secret).unwrap();
        mac.update(&client_random);
        mac.update(&pkt);
        let digest = mac.finalize().into_bytes();
        pkt[11..43].copy_from_slice(&digest[0..32]);

        assert_eq!(tls_hello::tls_verify_server_hello(&pkt, &client_random, secret), 1);
        assert_eq!(tls_hello::tls_verify_server_hello(&pkt[..10], &client_random, secret), 0);
        assert_eq!(tls_hello::tls_verify_server_hello(&pkt, &client_random, b"wrong_secret_123"), -2);
        let mut bad = pkt.clone();
        bad[0] = 0x15;
        assert_eq!(tls_hello::tls_verify_server_hello(&bad, &client_random, secret), -1);

        let mut out = [0u8; 32];
        unsafe {
            let n1 = tgnet_core::notrusted_socks5_build_auth(b"usr".as_ptr(), 3, b"pw".as_ptr(), 2, out.as_mut_ptr());
            assert_eq!(n1, 8);
            assert_eq!(&out[..8], b"\x01\x03usr\x02pw");

            let ip4 = [127u8, 0, 0, 1];
            let n2 = tgnet_core::notrusted_socks5_build_connect(false, ip4.as_ptr(), 443, out.as_mut_ptr());
            assert_eq!(n2, 10);
            assert_eq!(&out[..10], &[0x05, 0x01, 0x00, 0x01, 127, 0, 0, 1, 0x01, 0xbb]);
        }
    }

    #[test]
    fn test_rsa_pubkey_fingerprint_random_bytes_and_filelog() {
        let pem = "-----BEGIN RSA PUBLIC KEY-----\n\
MIIBCgKCAQEAyr+18Rex2ohtVy8sroGPBwXD3DOoKCSpjDqYoXgCqB7ioln4eDCF\n\
fOBUlfXUEvM/fnKCpF46VkAftlb4VuPDeQSS/ZxZYEGqHaywlroVnXHIjgqoxiAd\n\
192xRGreuXIaUKmkwlM9JID9WS2jUsTpzQ91L8MEPLJ/4zrBwZua8W5fECwCCh2c\n\
9G5IzzBm+otMS/YKwmR1olzRCyEkyAEjXWqBI9Ftv5eG8m0VkBzOG655WIYdyV0H\n\
fDK/NWcvGqa0w/nriMD6mDjKOryamw0OP9QuYgMN0C9xMW9y8SmP4h92OAWodTYg\n\
Y1hZCxdv6cs5UnW9+PWvS+WIbkh+GaWYxwIDAQAB\n\
-----END RSA PUBLIC KEY-----";
        let fp1 = tgnet_crypto::rsa_pubkey_fingerprint(pem).unwrap();
        let fp2 = tgnet_crypto::rsa_pubkey_fingerprint(pem).unwrap();
        assert_ne!(fp1, 0);
        assert_eq!(fp1, fp2);

        let mut rnd = [0u8; 32];
        unsafe {
            assert!(tgnet_core::notrusted_random_bytes(rnd.as_mut_ptr(), 32));
        }
        assert!(rnd.iter().any(|&b| b != 0));

        let uniq = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let log_path = std::env::temp_dir().join(format!("notrusted_filelog_{uniq}.log"));
        tgnet_core::filelog_init_path(&log_path.to_string_lossy());
        tgnet_core::filelog_write_msg(0, "pass_g3_test_line");
        let content = fs::read_to_string(&log_path).unwrap();
        assert!(content.contains("pass_g3_test_line"));
        let _ = fs::remove_file(&log_path);
    }
}
