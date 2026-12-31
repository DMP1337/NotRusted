<p align="center">
  <img src="TMessagesProj/src/main/res-appicons/mipmap-xxxhdpi/ic_launcher.webp" width="96" alt="NotRusted">
</p>

<h1 align="center">NotRusted</h1>

<p align="center">
  Android Telegram client fork with a <strong>Rust</strong> native core and built-in <code>zapret2</code>-style WebSocket proxy, built on
  <a href="https://github.com/AyuGram/AyuGram4A">AyuGram 13.5.0</a> (FCM Full) and
  <a href="https://github.com/exteraSquad/exteraGram">exteraGram 13.5.0</a>.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Base-13.5.0-blue.svg" alt="Base 13.5.0">
  <img src="https://img.shields.io/badge/Core-Rust-orange.svg" alt="Rust">
  <img src="https://img.shields.io/badge/ABI-arm64--v8a-blue.svg" alt="arm64-v8a">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-green.svg" alt="License"></a>
</p>

## What NotRusted Adds

### Rust Native Core (`native/notrusted_jni`)
- **MTProto & `tgnet/` layer in Rust:** `AES-256-IGE`, `Obfuscated2 AES-256-CTR`, pure-Rust `SHA-1` & `BigUint` (`isGoodDhPrime` via `DhPrime.cpp`, `mod_exp`, `rsa_pad`, CDN fingerprints), `EventObject` pipe/eventfd drain, `TLSHello`, atomic `Config` I/O, `BuffersStorage` pool, `ByteArray`, `FileLog`, and a cached `/dev/urandom` CSPRNG (coexisting cleanly with `13.5.0`'s prebuilt `libtgrust.a` and `libtwidget_rust.a` with zero global symbol collisions).
- **Image & media processing:** Full Rust bitmap/blur/gradient pipeline (`image_native.rs`, including `13.5.0`'s `applyMultiply`, replacing `image.cpp`), Opus `isOpusFile` / waveforms / noise suppression (`audio_native.rs`), and VPX 60 MB allocation guard.
- **System & storage JNI:** `sqlite_jni` (updated for `13.5.0` with `interrupt`, `tryTransactionState`, `setInterruptOnBusy`, `SQLITE_DBCONFIG_FP_DIGITS = 15`, and deferred-index `SQLITE_BUSY` retry), `lottie_jni`, `ocr_passport`, `crash_handler`, and `sensitive_policy` / `sensitive_switch` (updated for `13.5.0` `sendMedia` & `assignUsername` constructors).
- **Release profile:** Compiled with `opt-level = 3`, ThinLTO (`lto = "thin"`), and `codegen-units = 1`, with linker `--gc-sections` and `--icf=safe`.

### Smart `tg-ws-proxy` + `zapret2` Desync (`native/tgwsproxy`)
- Embedded Rust async WebSocket relay (`libtgwsproxy.so`) running alongside `exteraGram 13.5.0`'s built-in `WsProxyTransport`.
- Userspace DPI desync inspired by [Flowseal/zapret-discord-youtube 2.0.0](https://github.com/Flowseal/zapret-discord-youtube/releases/tag/2.0.0): TLS ClientHello SNI SLD-midpoint (`midsld`) record splitting, `TcpMultiSplitPos1Midsld` (`pos=1,midsld`), plain HTTP port-80 `Host:` → `HoSt:` header case normalization and splitting, adaptive per-target escalation cache with 30-min TTL, and CF-worker port-80 HTTP fallback on timeout.

### Upstream Features & Optimizations
- **AyuGram 13.5.0 (FCM Full) & exteraGram 13.5.0 base:** Ghost Mode fixes, `AyuForwarder`, deleted/edited history & reply-to-deleted previews, filtered-message blur in dialogs, WebRTC M159, Rust HTML widget engine (`libtwidget.so`), Python plugin runtime, and Monet / Material 3 customization.
- **exteraLess ports:** ART `baseline-prof.txt` & `startup-prof.txt`, `InternalPathGuard` fix for uploads from app cache on `/data/data` ROMs, `audio.c` comment-buffer leak fixes, and `gifvideo.cpp` format-string fix.
- **Smooth navigation:** Zero-cooldown bottom tab switching, cached `ProfileActivity`, single-pass glass blur, tuned `SpringAnimation` physics, tighter `ViewPagerFixed` durations, and a **Show Contacts Tab** toggle in *Settings → Appearance → App Navigation*.

## Building

### Requirements

- JDK 17 (Gradle 9.9.4 / AGP 9.5.2)
- Android SDK 37, Build-Tools `36.0.0`, CMake `4.1.2`, and NDK `29.0.14206865`
- Python 3.11 (`python3.11` on `PATH` or `python.build` in `local.properties`)
- Rust toolchain + `cargo-ndk` (only needed if modifying `native/notrusted_jni` or `native/tgwsproxy`)

### Steps

1. Clone the repository with its submodules:
   ```bash
   git clone --recursive --shallow-submodules https://github.com/DMP1337/NotRusted.git
   ```
   If you cloned without `--recursive`:
   ```bash
   git submodule update --init --recursive --depth=1
   ```
2. Create `API_KEYS` in the repository root:
   ```ini
   APP_ID = 123456
   APP_HASH = "abcdef0123456789abcdef0123456789"
   MAPS_V2_API = your-google-maps-key

   SIGNING_KEY_PASSWORD = key-password
   SIGNING_KEY_ALIAS = key-alias
   SIGNING_KEY_STORE_PASSWORD = keystore-password
   ```
   Get your own `APP_ID` and `APP_HASH` at <https://core.telegram.org/api/obtaining_api_id>.
3. Save your signing keystore as `TMessagesProj/config/exteraGram.jks`.
4. *(Optional)* Test and rebuild the Rust native crates:
   ```bash
   cd native/notrusted_jni
   cargo test -- --test-threads=1
   cargo ndk -t arm64-v8a --platform 26 build --release

   cd ../tgwsproxy
   cargo test -- --test-threads=1
   cargo ndk -t arm64-v8a --platform 26 build --release
   ```
5. Build the Android APK:
   ```bash
   ./gradlew :TMessagesProj:assembleFullArm64Release
   ```
   The APK will be generated in `TMessagesProj/build/outputs/apk/fullArm64/release/`.

## Thanks

- [Telegram for Android](https://github.com/DrKLO/Telegram)
- [exteraGram](https://github.com/exteraSquad/exteraGram)
- [AyuGram](https://github.com/AyuGram/AyuGram4A)
- [exteraLess](https://github.com/exteraless/exteraless)
- [tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy)
- [zapret-discord-youtube](https://github.com/Flowseal/zapret-discord-youtube)
- [Catogram](https://github.com/Catogram/Catogram)
- [Nekogram](https://gitlab.com/Nekogram/Nekogram)
- [OwlGram](https://github.com/OwlGramDev/OwlGram)

## License

[GNU General Public License v3.0 or later](LICENSE), with [additional terms](ADDITIONAL_TERMS.md)
about attribution and the use of the AyuGram and exteraGram names and logos.
