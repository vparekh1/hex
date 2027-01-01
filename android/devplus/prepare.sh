#!/usr/bin/env bash
# Run from a Linux host with the Android NDK and the Rust Android target installed.
set -euo pipefail
cd "$(dirname "$0")"
python3 check-parakeet.py
bundle=$(mktemp)
trap 'rm -f "$bundle"' EXIT
url=https://github.com/anomalyco/hex/releases/download/model-cleanup-tagger-3/HexCleanupTagger-3-onnx.zip
curl --fail --location --retry 3 --silent --show-error "$url" -o "$bundle"
echo "e8e468e3e36b45a0c62f6aab136a49ecb0de451e43690f02bffe5303140c42ce  $bundle" | sha256sum --check
debug=../app/src/debug
assets="$debug/assets/cleanup-v3"
libs="$debug/jniLibs/arm64-v8a"
mkdir -p "$assets" "$libs"
for name in runtime.json tokenizer.json cleanup_tagger_v3.int8.onnx; do
    unzip -p "$bundle" "cleanup-v3/$name" > "$assets/$name"
    test -s "$assets/$name"
done
echo "Anomaly Hex CleanupTagger v3.1, jhu-clsp/ettin-encoder-32m, Apache-2.0. Source $url" > "$assets/NOTICE"
cp /usr/share/common-licenses/Apache-2.0 "$assets/LICENSE"
url=https://github.com/anomalyco/hex/releases/download/ios-typing-lm-v1/HexTypingLM-38M-v1-fp16.zip
curl --fail --location --retry 3 --silent --show-error "$url" -o "$bundle"
python3 ../app/src/main/cpp/typing/pack-typing.py "$bundle" "$debug/assets/typing-lm"

bin="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.2.12479018}/toolchains/llvm/prebuilt/linux-x86_64/bin"
"$bin/aarch64-linux-android31-clang++" -O3 -std=c++17 -shared -fPIC -fvisibility=hidden -static-libstdc++ \
    -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 ../app/src/main/cpp/typing/typing.cpp -o "$libs/libhextyping.so"
"$ANDROID_HOME/cmake/3.22.1/bin/cmake" -DNM="$bin/llvm-nm" -DLIB="$libs/libhextyping.so" -P ../app/src/main/cpp/check-imports.cmake
export CC_aarch64_linux_android="$bin/aarch64-linux-android31-clang"
export AR_aarch64_linux_android="$bin/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_aarch64_linux_android"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
cargo build --locked --release --target aarch64-linux-android
cp target/aarch64-linux-android/release/libhexcleanup.so "$libs/"
"$bin/llvm-nm" -D --defined-only "$libs/libhexcleanup.so" > target/exports.txt
for method in loadModel runModel unloadModel; do
    grep -F "Java_ly_anoma_hex_speech_DevPlusCleanup_$method" target/exports.txt
done
# Run Hex's unchanged policy early, before the longer Gradle build.
"$ANDROID_HOME/cmake/3.22.1/bin/cmake" -DNM="$bin/llvm-nm" -DLIB="$libs/libhexcleanup.so" -P ../app/src/main/cpp/check-imports.cmake

bash ../app/src/main/cpp/s1/build.sh
cat >> "$assets/NOTICE" <<'NOTICE'
S1-mini by Superwhisper, Copyright 2026 Superwhisper
Derived from Qwen3-0.6B, Copyright 2024 Alibaba Cloud.
Optional Q6_K conversion by tjmehta. Apache 2.0 with additional naming term.
https://github.com/tjmehta/s1-mini-gguf-q6k
NOTICE
cp ../app/src/main/cpp/s1/LICENSE-S1-mini "$assets/"
