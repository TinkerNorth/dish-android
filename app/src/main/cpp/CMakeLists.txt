cmake_minimum_required(VERSION 3.22.1)
project(satellite)

# Adopt CMP0135 where available to silence FetchContent's DOWNLOAD_EXTRACT_TIMESTAMP warning.
if(POLICY CMP0135)
  cmake_policy(SET CMP0135 NEW)
endif()

find_package(game-activity REQUIRED CONFIG)

# ── libsodium (built from source via FetchContent) ──────────────────────────
include(FetchContent)
FetchContent_Declare(
    libsodium
    URL      https://download.libsodium.org/libsodium/releases/libsodium-1.0.22.tar.gz
             https://github.com/jedisct1/libsodium/releases/download/1.0.22-RELEASE/libsodium-1.0.22.tar.gz
    URL_HASH SHA256=adbdd8f16149e81ac6078a03aca6fc03b592b89ef7b5ed83841c086191be3349
)
FetchContent_MakeAvailable(libsodium)

# libsodium doesn't ship a CMakeLists.txt that works well with FetchContent.
# Build the minimal subset we need as a static library.
set(SODIUM_SRC ${libsodium_SOURCE_DIR}/src/libsodium)

# Generate version.h into the per-ABI build directory (normally created by ./configure) so a
# shared FetchContent source cache stays read-only across concurrent ABI configures.
set(SODIUM_GENERATED_INCLUDE "${CMAKE_CURRENT_BINARY_DIR}/generated/sodium_include")
file(MAKE_DIRECTORY "${SODIUM_GENERATED_INCLUDE}/sodium")
file(WRITE "${SODIUM_GENERATED_INCLUDE}/sodium/version.h"
"#ifndef sodium_version_H\n\
#define sodium_version_H\n\
#include \"sodium/export.h\"\n\
#define SODIUM_VERSION_STRING \"1.0.22\"\n\
#define SODIUM_LIBRARY_VERSION_MAJOR 26\n\
#define SODIUM_LIBRARY_VERSION_MINOR 4\n\
SODIUM_EXPORT const char *sodium_version_string(void);\n\
SODIUM_EXPORT int sodium_library_version_major(void);\n\
SODIUM_EXPORT int sodium_library_version_minor(void);\n\
SODIUM_EXPORT int sodium_library_minimal(void);\n\
#endif\n")

file(GLOB_RECURSE SODIUM_SOURCES ${SODIUM_SRC}/*.c)

# libsodium's own configure turns on its 128-bit field arithmetic only where this probe compiles,
# and the probe refuses clang on 32-bit targets, so armeabi-v7a keeps the portable 32-bit code.
function(check_sodium_ti_mode)
    include(CheckCSourceCompiles)
    set(CMAKE_TRY_COMPILE_TARGET_TYPE STATIC_LIBRARY)
    set(CMAKE_REQUIRED_DEFINITIONS -DNATIVE_LITTLE_ENDIAN=1)
    check_c_source_compiles([=[
#if !defined(__clang__) && !defined(__GNUC__) && !defined(__SIZEOF_INT128__)
# error mode(TI) is a gcc extension, and __int128 is not available
#endif
#if defined(__clang__) && !defined(__x86_64__) && !defined(__aarch64__)
# error clang does not properly handle the 128-bit type on 32-bit systems
#endif
#ifndef NATIVE_LITTLE_ENDIAN
# error libsodium currently expects a little endian CPU for the 128-bit type
#endif
#include <stddef.h>
#include <stdint.h>
#if defined(__SIZEOF_INT128__)
typedef unsigned __int128 uint128_t;
#else
typedef unsigned uint128_t __attribute__((mode(TI)));
#endif
void fcontract(uint128_t *t) {
  *t += 0x8000000000000 - 1;
  *t *= *t;
  *t >>= 84;
}
]=] SODIUM_HAVE_TI_MODE)
endfunction()
check_sodium_ti_mode()

add_library(sodium_static STATIC ${SODIUM_SOURCES})
target_include_directories(sodium_static SYSTEM
    PUBLIC  "${SODIUM_GENERATED_INCLUDE}" "${SODIUM_SRC}/include"
    PRIVATE "${SODIUM_GENERATED_INCLUDE}/sodium" "${SODIUM_SRC}/include/sodium"
)
if(SODIUM_HAVE_TI_MODE)
    target_compile_definitions(sodium_static PRIVATE HAVE_TI_MODE=1)
endif()
target_compile_definitions(sodium_static PRIVATE
    CONFIGURED=1
    NATIVE_LITTLE_ENDIAN=1
    HAVE_INLINE_ASM=1
    HAVE_WEAK_SYMBOLS=1
    HAVE_ATOMIC_OPS=1
    HAVE_ALLOCA_H=1
    HAVE_MMAP=1
    HAVE_MLOCK=1
    HAVE_MADVISE=1
    HAVE_MPROTECT=1
    HAVE_POSIX_MEMALIGN=1
    HAVE_ARC4RANDOM=0
    HAVE_SYS_MMAN_H=1
    # HAVE_SYSCONF: sodium_mlock/guarded allocations round to the RUNTIME page
    # size via sysconf(_SC_PAGESIZE) instead of a compiled-in guess — required
    # for Android 15's 16 KB-page devices (and clears the "Unknown page size"
    # build warning).
    HAVE_SYSCONF=1
    __STDC_LIMIT_MACROS=1
    __STDC_CONSTANT_MACROS=1
)
target_compile_options(sodium_static PRIVATE
    $<IF:$<CONFIG:Debug>,-O0,-O3>
    -fvisibility=hidden -Wno-unused-function -Wno-unused-variable)
include(sodium_aes.cmake)
dish_enable_sodium_aes(sodium_static)

# ── libopus (built from source via FetchContent) ────────────────────────────
# Controller audio: one 20 ms Opus packet per wire message in both directions
# (satellite docs/contract.md §Controller audio). Pinned to a release tarball
# from the project's own host with its published hash, like libsodium above;
# bump deliberately.
#
# Unlike libsodium, opus ships a CMakeLists that works under FetchContent, so
# the options below are the whole integration: static (the default), no test
# binaries, no demo programs, and no install rules to leak into a build that
# never installs anything.
FetchContent_Declare(
    opus
    URL      https://downloads.xiph.org/releases/opus/opus-1.6.1.tar.gz
             https://ftp.osuosl.org/pub/xiph/releases/opus/opus-1.6.1.tar.gz
    URL_HASH SHA256=6ffcb593207be92584df15b32466ed64bbec99109f007c82205f0194572411a1
)
set(OPUS_BUILD_SHARED_LIBRARY OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
FetchContent_MakeAvailable(opus)

# Opus encodes and decodes on the audio path in real time, and at -O0 it is too slow for that: its
# own sources say so, with a "#pragma message" in every translation unit compiled without
# optimisation. So the codec is optimised in a debug build too. The app's own code stays -O0 there
# (below), and controller audio in a debug build then behaves like the release's.
target_compile_options(opus PRIVATE $<$<CONFIG:Debug>:-O2>)

# ── Main satellite library ──────────────────────────────────────────────────
add_library(satellite SHARED
    jni_bridges.cpp
    game_activity_glue.cpp
    session_jni.cpp
    physical_usb_jni.cpp
    model_instrumentation_jni.cpp
    session_table.cpp
    slot_table.cpp
    send_path.cpp
    receive_path.cpp
    bridge_queue.cpp
    feedback_queue.cpp
    speaker_queue.cpp
    udp_socket.cpp
    audio_codec.cpp
    gamepad_input.cpp
    usb_host.cpp
    usb_transport_linux.cpp
    usb_parser_io.cpp
    usb_report_pipeline.cpp
    usb_output.cpp
    usb_parsers.cpp
    usb_parser_xbox.cpp
    usb_parser_sony.cpp
    usb_parser_nintendo.cpp
    usb_parser_steam.cpp
    usb_parser_generic.cpp
    usb_hid_descriptor.cpp
    hotpath_latency.cpp
    screen_jni.cpp
    media_crypto.cpp
    viewer_identity.cpp
    gf256.cpp
    shard_rebuild.cpp
    frame_store.cpp
    cursor_mailbox.cpp
    lane_receiver.cpp
    media_socket.cpp
    media_receiver.cpp
    sound_decoder.cpp
    sound_thread.cpp
    picture_thread.cpp
    screen_viewer.cpp
    platform_codec.cpp
    codec_decoder.cpp
    waiting_codec.cpp
    waiting_decoder.cpp
    aaudio_output.cpp
    queue_output.cpp
    opensl_output.cpp
    moonlight_crypto.cpp
    moonlight_control_socket.cpp
    moonlight_video_reassembler.cpp
    moonlight_audio_reassembler.cpp
    moonlight_viewer.cpp
    moonlight_jni.cpp)

include(controller_tables.cmake)
dish_use_controller_tables(satellite)

# Release (RelWithDebInfo) is the streaming hot path: -O3 + ThinLTO cross-inlines the JNI dispatch,
# parsers, and encoders; --gc-sections drops the dead code that opens up. Debug stays -O0 for fast
# iteration (AGP still supplies -g).
# -fvisibility=hidden keeps only JNIEXPORT symbols in the dynamic symbol table (reducing attack
# surface and aiding ThinLTO devirtualization/dead-code stripping); stack-protector-strong,
# _FORTIFY_SOURCE=2 (under optimization), and full RELRO (-z relro -z now) harden the DSO.
# -Werror on the first-party target only: libsodium and opus build with their own flags above
# and their headers are SYSTEM includes below, so a warning here is always ours to fix.
target_compile_options(satellite PRIVATE
    $<IF:$<CONFIG:Debug>,-O0,-O3>
    $<$<NOT:$<CONFIG:Debug>>:-flto=thin>
    -fvisibility=hidden
    -fstack-protector-strong
    $<$<NOT:$<CONFIG:Debug>>:-D_FORTIFY_SOURCE=2>
    -ffunction-sections -fdata-sections
    -Wall -Wextra -Wpedantic -Werror)
target_link_options(satellite PRIVATE
    "-Wl,-z,max-page-size=16384"
    -Wl,-z,relro
    -Wl,-z,now
    -Wl,--gc-sections
    $<$<NOT:$<CONFIG:Debug>>:-flto=thin>)

# mediandk carries the picture decoder. Its asynchronous mode (Android 9) and all of AAudio
# (Android 8) are newer than the oldest Android this builds for, so there is nothing to link them
# against: codec_decoder.cpp and aaudio_output.cpp look them up when a stream opens. So does
# opensl_output.cpp with OpenSL ES, which only Android 7 and 8 play through.
target_link_libraries(satellite
    log
    android
    mediandk
    sodium_static
    opus
    -Wl,--whole-archive
    game-activity::game-activity_static
    -Wl,--no-whole-archive)
