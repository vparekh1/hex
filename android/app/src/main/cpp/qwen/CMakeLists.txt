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
        GGML_VULKAN GGML_CUDA GGML_LLAMAFILE GGML_RPC GGML_CPU_KLEIDIAI)
    set(${opt} OFF CACHE BOOL "" FORCE)
endforeach()
if(ANDROID)
    set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
    set(GGML_CPU_ARM_ARCH armv8-a CACHE STRING "" FORCE)
endif()
find_program(PATCH_PROGRAM patch REQUIRED)
FetchContent_Declare(llama_cpp
    URL https://codeload.github.com/ggml-org/llama.cpp/tar.gz/refs/tags/v1.3.0
    URL_HASH SHA256=dd8df5a3c2ce85d42f6a5fbaedfaac9211916fa39c1ed5b2ddf34bbc6b1f097c
    TLS_VERIFY ON
    PATCH_COMMAND ${PATCH_PROGRAM} -p1 -F0 -t -N -i ${CMAKE_CURRENT_SOURCE_DIR}/../ggml-no-debugger.patch
    COMMAND ${PATCH_PROGRAM} -p1 -F0 -t -N -i ${CMAKE_CURRENT_SOURCE_DIR}/static-backends.patch)
FetchContent_MakeAvailable(llama_cpp)
add_library(hexqwen SHARED hexqwen.cpp)
target_link_libraries(hexqwen PRIVATE llama)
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
