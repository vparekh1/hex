# Hex Dev Plus for Android

This fork builds an independent ARM64 debug APK on pushes to the dev-plus branch. The application ID is `ly.anoma.hex.devplus`. It can coexist with Hex Dev, Hex Preview and the Play build. Push and nightly builds use the same persistent signing certificate. Export any settings or vocabulary you want to keep before replacing the old temporary-key Dev Plus build. Subsequent builds signed with this certificate install in place.

## Set up the signing identity once

On your Linux computer, use GitHub CLI, keytool, OpenSSL and GNU coreutils. Run `bash scripts/setup-hex-dev-plus.sh` from the dev branch. The script authenticates to GitHub, creates a dedicated PKCS12 signing key in `~/.config/hex-dev-plus/`, saves its signing bundle in the repository's HEX_DEV_PLUS_SIGNING Actions secret, and requests the first build. Keep an encrypted backup of the entire local directory. The private key and its password must stay out of the repository. Only trusted maintainers should be able to change workflows.

The signing runner checks the Android package and certificate. The first successful signed build pins the certificate SHA-256 in hex-builds/hex-dev-plus-latest.json. A missing secret, a different certificate or a stale version code prevents publishing a replacement. Re-run the script with the original local backup if the secret needs restoring. Install the final Hex-Dev-Plus.apk artifact. The intermediate candidate.bin and local Gradle builds use temporary keys.

## Try the model

Enable **Hex Dev Plus** as an input method, select English and choose Polished. Turn on **Clean up what I say**. Use the microphone inside the keyboard. Try saying “Send the report on Tuesday, no wait, Wednesday.” Exact results depend on transcription. To check whether the model or rules processed the request, use `adb logcat -s HexDevPlus`. The adapter logs the result status only.

The keyboard preloads the model on a dedicated worker. It uses the actual recognizer result for the Parakeet or punctuated prefix. The Kotlin formatter handles replacements and vocabulary, then Rust runs the repository's schema-3 ONNX inference and guarded decoder, then Kotlin applies the chosen style. The model is bundled and runs offline. It unloads after two idle minutes. If loading, inference or the 2.2 second wait fails, the normal Android cleanup rules handle the whole utterance.

Verbatim and disabled cleanup bypass the model. Translation, non-English dictation and other recording surfaces keep their upstream behavior. The Android keyboard uses its existing vocabulary and styling logic. It does not run the desktop UI or a generative rewrite service.

## Build

On Ubuntu with JDK 21, Android SDK 36, NDK 27.2.12479018, CMake 3.22.1 and stable Rust, run these commands from the repository root.

```sh
rustup target add aarch64-linux-android
bash android/devplus/prepare.sh
cd android
bash gradlew -PplusBuild=1 :app:testDebugUnitTest --tests '*DevPlusTest' :app:assembleDebug
```

The preparation script checks the SHA-256 of the [published ONNX archive](https://github.com/anomalyco/hex/releases/tag/model-cleanup-tagger-3) before extracting its three files. Keep the model directory version in DevPlusCleanup.kt in sync with the first 12 checksum characters when upgrading. Generated assets, native libraries and Cargo outputs should stay local.

Rust normally sets thread names on Android via prctl. The Android library declines these optional calls with ENOSYS. Hex's existing native import and export checks run on the library and again on the packaged libraries.

For a Linux JVM smoke test after extracting the model, run from android/devplus with JDK 21.

```sh
cargo build --release --locked
java smoke/DevPlusCleanup.java "$PWD/target/release/libhexcleanup.so" "$PWD/../app/src/debug/assets/cleanup-v3"
```
