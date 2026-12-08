cmake_minimum_required(VERSION 3.22.1)
project(m7a_launcher C CXX)

add_executable(m7a_launcher launcher.c)
set_target_properties(m7a_launcher PROPERTIES OUTPUT_NAME "libm7a_launcher.so")
target_compile_options(m7a_launcher PRIVATE -Wall -Wextra -Werror)

# 本机无线调试：Android 11+ adb pair 用到的 SPAKE2 上下文。
# BoringSSL 与 libc++ 由 Gradle prefab 依赖提供，不额外打包第三方 so。
set(CMAKE_CXX_STANDARD 17)
find_package(boringssl REQUIRED CONFIG)
find_package(cxx REQUIRED CONFIG)
add_library(adb SHARED adb/adb_pairing.cpp)
target_include_directories(adb PRIVATE adb)
target_compile_options(adb PRIVATE
        -fdata-sections -ffunction-sections -fno-exceptions -fno-rtti
        -fno-threadsafe-statics -fvisibility=hidden -fvisibility-inlines-hidden)
target_link_libraries(adb log boringssl::crypto_static cxx::cxx)
