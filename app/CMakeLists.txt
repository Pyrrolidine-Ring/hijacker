cmake_minimum_required(VERSION 3.18.1)
project(hijacker-native LANGUAGES C CXX)

add_library(native-lib SHARED src/main/cpp/native-lib.cpp)
find_library(log-lib log)
target_link_libraries(native-lib ${log-lib})

# Nexmon-derived libfakeioctl (GPL-3; same as Hijacker). Built per-ABI so aarch64
# gets a 64-bit ELF — required for LD_PRELOAD under 64-bit Magisk/su shells.
add_library(fakeioctl SHARED
        src/main/cpp/libfakeioctl/fakeioctl.c
        src/main/cpp/libfakeioctl/libnexio.c)

target_include_directories(fakeioctl PRIVATE src/main/cpp/libfakeioctl/include)

target_compile_options(fakeioctl PRIVATE
        -std=c99
        -Wall
        -Wextra
        -Wno-unused-parameter
        -Wno-unused-variable)

find_library(dl-lib dl)
target_link_libraries(fakeioctl ${dl-lib} ${log-lib})
