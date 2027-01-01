#!/usr/bin/env bash
# Build separately so llama.cpp, whisper.cpp and transcribe.cpp cannot share ggml targets.
set -euo pipefail
cd "$(dirname "$0")"
debug=../../../debug
out="$debug/jniLibs/arm64-v8a"
build=../../../../../build/hexqwen
ndk="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.2.12479018}"
mkdir -p "$out" "$debug/assets/cleanup-v3"
# Limit nested Shaderc builds too. Both libraries use the same verified llama.cpp sources.
export CMAKE_BUILD_PARALLEL_LEVEL="${HEX_QWEN_JOBS:-3}"
configure() {
    cmake -S . -B "$1" -G Ninja -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
      -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-31 -DANDROID_STL=c++_static \
      -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON "${@:2}"
}
configure "$build" -DHEX_VULKAN=OFF
cmake --build "$build" --target hexqwen
cp "$build/libhexqwen.so" "$out/"
cp "$build/LICENSE-llama.cpp" "$debug/assets/cleanup-v3/"
configure "$build-vk" -DHEX_VULKAN=ON -DFETCHCONTENT_SOURCE_DIR_LLAMA_CPP="$(realpath "$build/_deps/llama_cpp-src")"
cmake --build "$build-vk" --target hexqwen
cp "$build-vk/libhexqwen_vk.so" "$out/"
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
"$bin/llvm-readelf" -d "$out/libhexqwen_vk.so" > "$build-vk/needed.txt"
grep -F '[libvulkan.so]' "$build-vk/needed.txt"
"$bin/llvm-nm" -D --defined-only "$out/libhexqwen_vk.so" > "$build-vk/exports.txt"
for method in load run abort release configureVulkan vulkanStatus; do
    grep -F "Java_ly_anoma_hex_speech_QwenNative_$method" "$build-vk/exports.txt"
done
deps="$build-vk/vk-shaderc/_deps"
for name in shaderc spirv-headers spirv-tools; do
    cp "$deps/$name-src/LICENSE" "$debug/assets/cleanup-v3/LICENSE-$name"
done
cp "$deps/glslang-src/LICENSE.txt" "$debug/assets/cleanup-v3/LICENSE-glslang"
cp "$build-vk/_deps/vkheaders-src/LICENSE.md" "$debug/assets/cleanup-v3/LICENSE-Vulkan-Headers"
cp "$build-vk/_deps/vkheaders-src/LICENSES/MIT.txt" "$debug/assets/cleanup-v3/LICENSE-Vulkan-MIT"
