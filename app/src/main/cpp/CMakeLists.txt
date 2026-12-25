cmake_minimum_required(VERSION 3.22.1)
project(podrecorder_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Shared FLAME (LAME fork) MP3 encoder library (LGPL/GPL-3.0-compatible boundary)
set(FLAME_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/third_party/flame/lame)
file(GLOB FLAME_SOURCES
    ${FLAME_ROOT}/libmp3lame/*.c
)
# Exclude mpglib decoder interface (encoding-only)
list(REMOVE_ITEM FLAME_SOURCES ${FLAME_ROOT}/libmp3lame/mpglib_interface.c)

add_library(flame SHARED
    ${FLAME_SOURCES}
    flame_jni.cpp
)
target_compile_definitions(flame PRIVATE HAVE_CONFIG_H)
target_include_directories(flame PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/flame_android_config
    ${FLAME_ROOT}
    ${FLAME_ROOT}/include
    ${FLAME_ROOT}/libmp3lame
)
target_link_libraries(flame m)

# Lean C++ DSP + libebur128 library
set(EBUR128_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/third_party/libebur128/ebur128)
add_library(podrecorder_dsp SHARED
    ${EBUR128_ROOT}/ebur128.c
    ${EBUR128_ROOT}/ebur128/once.pthread.c
    dsp_jni.cpp
)
target_include_directories(podrecorder_dsp PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${EBUR128_ROOT}
    ${EBUR128_ROOT}/queue
)
target_link_libraries(podrecorder_dsp m)
