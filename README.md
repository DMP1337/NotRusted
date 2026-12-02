<p align="center">
  <img src="TMessagesProj/src/main/res-appicons/mipmap-xxxhdpi/ic_launcher.webp" width="96" alt="NotRusted">
</p>

<h1 align="center">NotRusted</h1>

<p align="center">
  Android Telegram client fork with a <strong>Rust</strong> native core, built on
  <a href="https://github.com/exteraSquad/exteraGram">exteraGram</a> and the
  <a href="https://github.com/DrKLO/Telegram">official Telegram sources</a>.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Core-Rust-orange.svg" alt="Rust">
  <img src="https://img.shields.io/badge/ABI-arm64--v8a-blue.svg" alt="arm64-v8a">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-green.svg" alt="License"></a>
</p>

## What NotRusted Adds

### Rust Native Core (`native/notrusted_jni`)
- **OpenSSL-free `tgnet/` crypto & protocol layer:** MTProto 2.0 `AES-256-IGE`, `Obfuscated2 AES-256-CTR`, pure-Rust `SHA-1` & `BigUint` (`mod_exp`, `isGoodPrime`, `rsa_pad`, `SimpleConfig`, CDN key fingerprints), `TLSHello` (`X25519` + `ML-KEM-768` + `HMAC-SHA256`), `gzip`/`gunzip`, atomic `Config` I/O, `BuffersStorage` pool, `ByteArray`, `ByteStream` (`VecDeque`), `ConnectionSession`, `DownloadRequestBudget`, `FileLog`, and a cached `/dev/urandom` CSPRNG.
- **Image & media processing:** Full Rust bitmap/blur/gradient pipeline (`image_native.rs`, replacing `image.cpp`), Opus framing (`OpusHead`/`OpusTags`), waveforms, noise suppression (`audio_native.rs`), and VPX 60 MB allocation guard.
- **System & storage JNI:** `sqlite_jni`, `lottie_jni` (backed by `libtlottie.a`), `ocr_passport`, `crash_handler`, `sensitive_policy` / `sensitive_switch`, and Rust-accelerated JSON export (`export_native.rs`).
- **Release profile:** Compiled with `opt-level = 3`, ThinLTO (`lto = "thin"`), and `codegen-units = 1`, with linker `--gc-sections` and `--icf=safe`.

### Client Features & UX
- **exteraGram base:** Python plugin engine (`full` flavor), Material You / Monet themes (restored `extera` Monet default + fixed M3/Classic icon contrast), icon packs, and extensive UI/chat customization.
- **AyuGram features:** Ghost Mode and local history for deleted & edited messages.
- **Built-in `tg-ws-proxy`:** Integrated proxy support inside the client.
- **Smooth navigation:** Zero-cooldown bottom navigation tab switching, cached `ProfileActivity` (eliminating Settings → Profile swipe stutter), single-pass glass blur, tuned `SpringAnimation` physics, and a **Show Contacts Tab** toggle in *Settings → Appearance → App Navigation*.

## Editions

| Flavor | What is inside                                             | ABIs                                        |
|--------|------------------------------------------------------------|---------------------------------------------|
| `full` | Everything, including the Python runtime and plugins       | `armeabi-v7a`, `arm64-v8a`                  |
| `lite` | The same client without Python, plugins and method hooking | `armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64` |

## Building

### Requirements

- JDK 17 (or Android Studio with AGP 9.x support)
- Android SDK 36 and NDK `29.0.14206865`
- Python 3.11 for the `full` flavor (`python3.11` on `PATH` or `python.build` in `local.properties`)
- Rust toolchain + `cargo-ndk` (only needed if modifying `native/notrusted_jni`)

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
   Get your own `APP_ID` and `APP_HASH` at <https://core.telegram.org/api/obtaining_api_id>. Do not ship builds with someone else's keys.
3. Save your signing keystore as `TMessagesProj/config/exteraGram.jks`.
4. *(Optional)* Rebuild and test the Rust native staticlib (`native/notrusted_jni`):
   ```bash
   cd native/notrusted_jni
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
- [AyuGram](https://github.com/AyuGram)
- [Catogram](https://github.com/Catogram/Catogram)
- [Nekogram](https://gitlab.com/Nekogram/Nekogram)
- [OwlGram](https://github.com/OwlGramDev/OwlGram)

## License

[GNU General Public License v3.0 or later](LICENSE), with [additional terms](ADDITIONAL_TERMS.md)
about attribution and the use of the exteraGram name and logo.
