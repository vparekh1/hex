#!/usr/bin/env bash
# The pinned llama.cpp Hexagon backend requires NDK 29 and SDK 6.7.0.0.
# The app and the other backends continue to use their normal toolchain.
set -euo pipefail
cd "$(dirname "$0")"
debug=../../../debug
out="$debug/jniLibs/arm64-v8a"
src="$(realpath ../../../../../build/hexs1/_deps/llama_cpp-src)"
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
ndk="$ANDROID_HOME/ndk/29.0.14206865"
if [[ ! -f "$ndk/source.properties" ]]; then
    "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "ndk;29.0.14206865"
fi
curl -fsSL --retry 3 https://github.com/snapdragon-toolchain/hexagon-sdk/releases/download/v6.7.0.0/hexagon-sdk-v6.7.0.0-amd64-lnx.tar.xz -o "$tmp/sdk.tar.xz"
echo "00725fc449916d7b9af2c2a3c6b54d61f3c872d5dbc1d3ca3fd2f839b1d5dc70  $tmp/sdk.tar.xz" | sha256sum -c -
tar -xJf "$tmp/sdk.tar.xz" -C "$tmp"
export HEXAGON_SDK_ROOT="$tmp/6.7.0.0"
export HEXAGON_TOOLS_ROOT="$HEXAGON_SDK_ROOT/tools/HEXAGON_Tools/21.0.04"
cmake -S . -B "$tmp/htp" -G "Unix Makefiles" -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-31 -DANDROID_STL=c++_static \
    -DHEX_HTP=ON -DPREBUILT_LIB_DIR=android_aarch64 -DFETCHCONTENT_SOURCE_DIR_LLAMA_CPP="$src"
cmake --build "$tmp/htp" --target htp-v81 hexs1
# Never package the build-only FastRPC import library. Android supplies the
# optional vendor library. The signed APK contains the actual v81 DSP payload.
lib="$tmp/htp/libhexs1_htp.so"
"$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf" -d "$lib" > "$tmp/needed.txt"
grep -F '[libcdsprpc.so]' "$tmp/needed.txt"
test ! -e "$out/libcdsprpc.so"
cp "$lib" "$out/"
mkdir -p "$debug/assets/s1-htp"
cp "$tmp/htp/_deps/llama_cpp-build/ggml/src/ggml-hexagon/libggml-htp-v81.so" "$debug/assets/s1-htp/libggml-htp-v81.so.bin"
