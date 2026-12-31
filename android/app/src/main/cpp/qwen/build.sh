#!/usr/bin/env bash
# Build separately so llama.cpp, whisper.cpp and transcribe.cpp cannot share ggml targets.
set -euo pipefail
cd "$(dirname "$0")"
debug=../../../debug
out="$debug/jniLibs/arm64-v8a"
build=../../../../../build/hexqwen
ndk="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.2.12479018}"
mkdir -p "$out" "$debug/assets/cleanup-v3"
cmake -S . -B "$build" -G Ninja -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-31 -DANDROID_STL=c++_static \
  -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON
cmake --build "$build" --target hexqwen --parallel "${HEX_QWEN_JOBS:-3}"
cp "$build/libhexqwen.so" "$out/"
cp "$build/LICENSE-llama.cpp" "$debug/assets/cleanup-v3/"
