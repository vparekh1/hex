#!/usr/bin/env bash
# Build separately so llama.cpp, whisper.cpp and transcribe.cpp cannot share ggml targets.
set -euo pipefail
cd "$(dirname "$0")"
debug=../../../debug
out="$debug/jniLibs/arm64-v8a"
build=../../../../../build/hexs1
ndk="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.2.12479018}"
mkdir -p "$out" "$debug/assets/cleanup-v3"
# Limit nested Shaderc builds too. All variants use the same verified llama.cpp sources.
export CMAKE_BUILD_PARALLEL_LEVEL="${HEX_S1_JOBS:-3}"
configure() {
    cmake -S . -B "$1" -G Ninja -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
      -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-31 -DANDROID_STL=c++_static \
      -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON "${@:2}"
}
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
"$bin/aarch64-linux-android31-clang++" -std=c++17 -shared -O2 -fPIC -fvisibility=hidden -static-libstdc++ \
    -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 features.cpp -o "$out/libhexs1_features.so"
cmake -DNM="$bin/llvm-nm" -DLIB="$out/libhexs1_features.so" -P ../check-imports.cmake
configure "$build" -DHEX_VULKAN=OFF
cmake --build "$build" --target hexs1
cp "$build/libhexs1.so" "$out/"
cp "$build/LICENSE-llama.cpp" "$debug/assets/cleanup-v3/"
configure "$build-dot" -DHEX_DOTPROD=ON -DFETCHCONTENT_SOURCE_DIR_LLAMA_CPP="$(realpath "$build/_deps/llama_cpp-src")"
cmake --build "$build-dot" --target hexs1
cp "$build-dot/libhexs1_dot.so" "$out/"
configure "$build-i8mm" -DHEX_I8MM=ON -DFETCHCONTENT_SOURCE_DIR_LLAMA_CPP="$(realpath "$build/_deps/llama_cpp-src")"
cmake --build "$build-i8mm" --target hexs1
cp "$build-i8mm/libhexs1_i8mm.so" "$out/"
bash build-htp.sh
configure "$build-vk" -DHEX_VULKAN=ON -DFETCHCONTENT_SOURCE_DIR_LLAMA_CPP="$(realpath "$build/_deps/llama_cpp-src")"
cmake --build "$build-vk" --target hexs1
cp "$build-vk/libhexs1_vk.so" "$out/"
"$bin/llvm-readelf" -d "$out/libhexs1_vk.so" > "$build-vk/needed.txt"
grep -F '[libvulkan.so]' "$build-vk/needed.txt"
"$bin/llvm-nm" -D --defined-only "$out/libhexs1_vk.so" > "$build-vk/exports.txt"
for method in setup load run abort release configureVulkan vulkanStatus; do
    grep -F "Java_ly_anoma_hex_speech_S1Native_$method" "$build-vk/exports.txt"
done
deps="$build-vk/vk-shaderc/_deps"
for name in shaderc spirv-headers spirv-tools; do
    cp "$deps/$name-src/LICENSE" "$debug/assets/cleanup-v3/LICENSE-$name"
done
cp "$deps/glslang-src/LICENSE.txt" "$debug/assets/cleanup-v3/LICENSE-glslang"
cp "$build-vk/_deps/vkheaders-src/LICENSE.md" "$debug/assets/cleanup-v3/LICENSE-Vulkan-Headers"
cp "$build-vk/_deps/vkheaders-src/LICENSES/MIT.txt" "$debug/assets/cleanup-v3/LICENSE-Vulkan-MIT"
