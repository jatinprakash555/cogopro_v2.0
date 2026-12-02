cmake_minimum_required(VERSION 3.22.1)
project(cogopro_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(LLAMA_SUBPROCESS OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)

add_subdirectory(llama.cpp)
add_subdirectory(llama.cpp/tools/mtmd)

add_library(cogopro_rust STATIC IMPORTED)
set_target_properties(cogopro_rust PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_SOURCE_DIR}/../../../../rust_core/target/aarch64-linux-android/release/libcogopro_rust.a"
)

add_library(cogopro_native SHARED
    bonsai_cpp.cpp
)

target_include_directories(cogopro_native PRIVATE
    llama.cpp/include
    llama.cpp/ggml/include
    llama.cpp/tools/mtmd
)

target_link_libraries(cogopro_native
    PRIVATE
    "-Wl,--whole-archive"
    cogopro_rust
    "-Wl,--no-whole-archive"
    mtmd
    llama
    ggml
    log
    android
)
