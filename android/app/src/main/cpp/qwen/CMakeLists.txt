cmake_minimum_required(VERSION 3.22)
project(hexqwen LANGUAGES C CXX)
include(FetchContent)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_C_VISIBILITY_PRESET hidden)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)
add_compile_options(-fvisibility=hidden -ffunction-sections -fdata-sections)
foreach(opt BUILD_SHARED_LIBS LLAMA_BUILD_COMMON LLAMA_BUILD_TOOLS LLAMA_BUILD_TESTS LLAMA_BUILD_APP
        LLAMA_BUILD_SERVER LLAMA_BUILD_EXAMPLES LLAMA_OPENSSL GGML_OPENMP GGML_BACKEND_DL
        GGML_CUDA GGML_LLAMAFILE GGML_RPC GGML_CPU_KLEIDIAI)
    set(${opt} OFF CACHE BOOL "" FORCE)
endforeach()
if(ANDROID)
    set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
    set(GGML_CPU_ARM_ARCH armv8-a CACHE STRING "" FORCE)
endif()
option(HEX_VULKAN "Build the separate Vulkan worker library" OFF)
set(GGML_VULKAN ${HEX_VULKAN} CACHE BOOL "" FORCE)
if(HEX_VULKAN)
    # The r27 NDK provides the Android loader stub but lacks Vulkan-Hpp.
    FetchContent_Declare(vkheaders
        URL https://codeload.github.com/KhronosGroup/Vulkan-Headers/tar.gz/refs/tags/vulkan-sdk-1.4.370.0
        URL_HASH SHA256=e5c30210ffe513138552c12f5e3cc98224c9982df6ed93a4b7c76e7a8524ac1e
        TLS_VERIFY ON SOURCE_SUBDIR unused)
    FetchContent_MakeAvailable(vkheaders)
    set(Vulkan_INCLUDE_DIR "${vkheaders_SOURCE_DIR}/include" CACHE PATH "" FORCE)
endif()
find_program(PATCH_PROGRAM patch REQUIRED)
FetchContent_Declare(llama_cpp
    URL https://codeload.github.com/ggml-org/llama.cpp/tar.gz/refs/tags/v1.3.0
    URL_HASH SHA256=dd8df5a3c2ce85d42f6a5fbaedfaac9211916fa39c1ed5b2ddf34bbc6b1f097c
    TLS_VERIFY ON
    PATCH_COMMAND ${PATCH_PROGRAM} -p1 -F0 -t -N -i ${CMAKE_CURRENT_SOURCE_DIR}/../ggml-no-debugger.patch
    COMMAND ${PATCH_PROGRAM} -p1 -F0 -t -N -i ${CMAKE_CURRENT_SOURCE_DIR}/static-backends.patch)
FetchContent_MakeAvailable(llama_cpp)
if(HEX_VULKAN)
    # The CPU and Vulkan builds share one pinned source tree.
    set(vk_source "${llama_cpp_SOURCE_DIR}/ggml/src/ggml-vulkan/ggml-vulkan.cpp")
    file(READ "${vk_source}" backend)
    if(backend MATCHES "hexvk::Shader" AND NOT backend MATCHES "hexvk::stats.retries")
        message(FATAL_ERROR "Stale Vulkan shader patch. Remove the generated hexqwen build directory and rebuild.")
    endif()
    if(NOT backend MATCHES "hexvk::Shader")
        execute_process(COMMAND "${PATCH_PROGRAM}" -p1 -F0 -t -N -i "${CMAKE_CURRENT_SOURCE_DIR}/shader-cache.patch"
            WORKING_DIRECTORY "${llama_cpp_SOURCE_DIR}" COMMAND_ERROR_IS_FATAL ANY)
    endif()
    if(NOT backend MATCHES "hexvk::stats.q4kMatmul")
        execute_process(COMMAND "${PATCH_PROGRAM}" -p1 -F0 -t -N -i "${CMAKE_CURRENT_SOURCE_DIR}/adreno840-q4k.patch"
            WORKING_DIRECTORY "${llama_cpp_SOURCE_DIR}" COMMAND_ERROR_IS_FATAL ANY)
    endif()
    target_include_directories(ggml-vulkan PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}")
endif()
add_library(hexqwen SHARED hexqwen.cpp)
target_link_libraries(hexqwen PRIVATE llama)
if(HEX_VULKAN)
    set_target_properties(hexqwen PROPERTIES OUTPUT_NAME hexqwen_vk)
    target_compile_definitions(hexqwen PRIVATE HEX_VULKAN)
endif()
target_link_options(hexqwen PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
if(ANDROID)
    target_link_libraries(hexqwen PRIVATE log android)
    target_link_options(hexqwen PRIVATE -Wl,-z,max-page-size=16384)
    add_custom_command(TARGET hexqwen POST_BUILD VERBATIM
        COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexqwen> -P ${CMAKE_CURRENT_SOURCE_DIR}/../check-imports.cmake)
else()
    target_include_directories(hexqwen PRIVATE ${JNI_HEADERS})
endif()
configure_file("${llama_cpp_SOURCE_DIR}/LICENSE" "${CMAKE_BINARY_DIR}/LICENSE-llama.cpp" COPYONLY)
