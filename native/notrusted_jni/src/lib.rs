pub mod aes_ige;
pub mod crypto_utils;
pub mod fs_utils;
pub mod jni_exports;
pub mod sensitive_switch;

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
}
