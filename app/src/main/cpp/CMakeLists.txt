# liblattice_gguf.so: JNI bridge from GgufEngine (LlamaCppJniBackend) to llama.cpp (issue #31).
# llama.cpp is fetched at a pinned tag and checked against its commit SHA, then linked statically,
# so the APK carries one .so per ABI with no extra libllama/libggml files. ABIs come from
# app/build.gradle.kts: arm64-v8a by default, plus x86_64 with -PwithX86=true (issue #66).
cmake_minimum_required(VERSION 3.22.1)
project(lattice_gguf LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(LATTICE_LLAMA_TAG "b13015")
set(LATTICE_LLAMA_SHA "db7654fe6d7538b54dd2fb055e362281edd88da4")

# Static libs, CPU backend only, no tools/tests/examples/common/network code.
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
# NDK OpenMP would add a libomp.so dependency; ggml's own thread pool is used instead.
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    # dotprod + fp16 are present on every ARMv8.2+ core (Pixel 6 and later, including Pixel 10).
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
elseif(NOT ANDROID_ABI STREQUAL "x86_64")
    message(FATAL_ERROR "lattice_gguf: unsupported ABI ${ANDROID_ABI}")
endif()

include(FetchContent)
# Keep the one-argument FetchContent_Populate (needed for the SHA check) working on CMake 3.30+.
if(POLICY CMP0169)
    cmake_policy(SET CMP0169 OLD)
endif()
FetchContent_Declare(
    llama_cpp
    GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
    GIT_TAG ${LATTICE_LLAMA_TAG}
    GIT_SHALLOW TRUE
    GIT_PROGRESS FALSE
)
FetchContent_GetProperties(llama_cpp)
if(NOT llama_cpp_POPULATED)
    FetchContent_Populate(llama_cpp)
    execute_process(
        COMMAND git rev-parse HEAD
        WORKING_DIRECTORY ${llama_cpp_SOURCE_DIR}
        OUTPUT_VARIABLE LATTICE_LLAMA_HEAD
        OUTPUT_STRIP_TRAILING_WHITESPACE
    )
    if(NOT LATTICE_LLAMA_HEAD STREQUAL LATTICE_LLAMA_SHA)
        message(FATAL_ERROR "llama.cpp ${LATTICE_LLAMA_TAG} is ${LATTICE_LLAMA_HEAD}, expected ${LATTICE_LLAMA_SHA}")
    endif()
    add_subdirectory(${llama_cpp_SOURCE_DIR} ${llama_cpp_BINARY_DIR} EXCLUDE_FROM_ALL)
endif()

add_library(lattice_gguf SHARED lattice_gguf.cpp)
target_link_libraries(lattice_gguf PRIVATE llama android log)
# 16 KB page alignment, required for apps targeting Android 15+ devices with 16 KB pages.
target_link_options(lattice_gguf PRIVATE "-Wl,-z,max-page-size=16384")
