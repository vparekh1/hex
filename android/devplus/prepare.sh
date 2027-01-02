#!/usr/bin/env bash
# Run from a Linux host with the Android NDK and the Rust Android target installed.
set -euo pipefail
cd "$(dirname "$0")"
# Stage only the pinned libraries while independent model downloads run.
# No match or a failed fetch uses the full native build.
ndk="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.2.12479018}"
mkdir -p target
reuse_pid=
if [[ ${GITHUB_ACTIONS:-} == true && ${HEX_S1_REBUILD:-0} != 1 ]]; then
    python3 ../app/src/main/cpp/reuse_native.py "$ndk" > target/native-reuse.txt &
    reuse_pid=$!
fi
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

bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
"$bin/aarch64-linux-android31-clang++" -O3 -std=c++17 -shared -fPIC -fvisibility=hidden -static-libstdc++ \
    -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 ../app/src/main/cpp/typing/typing.cpp -o "$libs/libhextyping.so"
"$ANDROID_HOME/cmake/3.22.1/bin/cmake" -DNM="$bin/llvm-nm" -DLIB="$libs/libhextyping.so" -P ../app/src/main/cpp/check-imports.cmake
export CC_aarch64_linux_android="$bin/aarch64-linux-android31-clang"
export AR_aarch64_linux_android="$bin/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_aarch64_linux_android"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
reuse=
if [[ -n $reuse_pid ]] && wait "$reuse_pid"; then
    reuse=$(<target/native-reuse.txt)
    echo "Verified native libraries from Dev Plus build 35 ($reuse)"
fi
if [[ $reuse != s1+rust ]]; then
    cargo build --locked --release --target aarch64-linux-android
    cp target/aarch64-linux-android/release/libhexcleanup.so "$libs/"
fi
"$bin/llvm-nm" -D --defined-only "$libs/libhexcleanup.so" > target/exports.txt
for method in loadModel runModel unloadModel; do
    grep -F "Java_ly_anoma_hex_speech_DevPlusCleanup_$method" target/exports.txt
done
# Run Hex's unchanged policy early, before the longer Gradle build.
"$ANDROID_HOME/cmake/3.22.1/bin/cmake" -DNM="$bin/llvm-nm" -DLIB="$libs/libhexcleanup.so" -P ../app/src/main/cpp/check-imports.cmake

if [[ $reuse == s1 || $reuse == s1+rust ]]; then
    for lib in "$libs"/libhexs1*.so; do
        cmake -DNM="$bin/llvm-nm" -DLIB="$lib" -P ../app/src/main/cpp/check-imports.cmake
    done
    "$bin/llvm-readelf" -d "$libs/libhexs1_htp.so" | grep -F '[libcdsprpc.so]'
    "$bin/llvm-readelf" -d "$libs/libhexs1_vk.so" | grep -F '[libvulkan.so]'
    "$bin/llvm-nm" -D --defined-only "$libs/libhexs1_vk.so" > target/s1-exports.txt
    for method in setup load run abort release configureVulkan vulkanStatus; do
        grep -F "Java_ly_anoma_hex_speech_S1Native_$method" target/s1-exports.txt
    done
    test ! -e "$libs/libcdsprpc.so"
else
    bash ../app/src/main/cpp/s1/build.sh
fi
cat >> "$assets/NOTICE" <<'NOTICE'
S1-mini by Superwhisper, Copyright 2026 Superwhisper
Derived from Qwen3-0.6B, Copyright 2024 Alibaba Cloud.
Optional Q6_K conversion by tjmehta. Apache 2.0 with additional naming term.
https://github.com/tjmehta/s1-mini-gguf-q6k
NOTICE
cp ../app/src/main/cpp/s1/LICENSE-S1-mini "$assets/"
