# Copyright (c) 2026 Oleg Mishlanov
# SPDX-License-Identifier: BSD-3-Clause

cmake_minimum_required(VERSION 3.22.1)
project(openhaylou_android_jni VERSION 0.1.3 LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# Consume portable C++20/C11 libphon SDK directly without duplicating protocol logic
if(NOT DEFINED LIBPHON_DIR OR "${LIBPHON_DIR}" STREQUAL "")
    get_filename_component(LIBPHON_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../deps/libphon" ABSOLUTE)
endif()
if(NOT EXISTS "${LIBPHON_DIR}/CMakeLists.txt")
    message(FATAL_ERROR "libphon CMakeLists.txt not found at '${LIBPHON_DIR}'. Run: git submodule update --init --recursive")
endif()

set(PHON_BUILD_TESTS OFF CACHE BOOL "Disable libphon standalone tests inside JNI build" FORCE)
set(PHON_INSTALL OFF CACHE BOOL "Disable libphon install targets inside JNI build" FORCE)
add_subdirectory("${LIBPHON_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/libphon" EXCLUDE_FROM_ALL)

add_library(openhaylou_jni SHARED
    openhaylou_jni.cpp
)

target_link_libraries(openhaylou_jni PRIVATE phon::core)

if(MSVC)
    target_compile_options(openhaylou_jni PRIVATE /W4)
else()
    target_compile_options(openhaylou_jni PRIVATE -Wall -Wextra -Wpedantic)
endif()

if(ANDROID)
    find_library(android-log-lib log)
    if(android-log-lib)
        target_link_libraries(openhaylou_jni PRIVATE "${android-log-lib}")
    endif()
else()
    # Host JVM JNI build mode (e.g. macOS/Linux verification with OpenJDK jni.h)
    find_package(JNI QUIET)
    if(JNI_FOUND)
        target_include_directories(openhaylou_jni PRIVATE ${JNI_INCLUDE_DIRS})
    elseif(EXISTS "/opt/homebrew/opt/openjdk/include/jni.h")
        target_include_directories(openhaylou_jni PRIVATE
            "/opt/homebrew/opt/openjdk/include"
            "/opt/homebrew/opt/openjdk/include/darwin"
        )
    endif()
endif()
