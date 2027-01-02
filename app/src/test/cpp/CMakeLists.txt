# Host build for the host-testable JNI split (docs/ARCHITECTURE.md "Host-testable C++ split"):
# one googletest target per pure layer, so the keycode/deadzone/state-machine logic, the wire
# layouts, the USB decoders and the audio path are all provable without a device.
#
# Driven by Gradle's :app:nativeTest task, not the AGP NDK build. Run
# manually:  cmake -S app/src/test/cpp -B build/native-test
#            cmake --build build/native-test
#            ctest --test-dir build/native-test --output-on-failure
cmake_minimum_required(VERSION 3.22)
project(satellite_host_tests C CXX)

# Extracted archives take the extraction time, as the app build's CMakeLists also asks: the
# FetchContent tarballs below are content-addressed by URL_HASH, so a changed URL rebuilds.
if(POLICY CMP0135)
  cmake_policy(SET CMP0135 NEW)
endif()

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Optional sanitizer instrumentation for first-party test targets:
#   -DDISH_SANITIZERS=off        (default)
#   -DDISH_SANITIZERS=asan_ubsan (AddressSanitizer + UndefinedBehaviorSanitizer, fatal on UB)
#   -DDISH_SANITIZERS=tsan       (ThreadSanitizer for cross-thread data-race detection)
set(DISH_SANITIZERS "off" CACHE STRING "Sanitizer mode: off, asan_ubsan, or tsan")
set_property(CACHE DISH_SANITIZERS PROPERTY STRINGS "off" "asan_ubsan" "tsan")

# Optional Clang 18 source-based + MC/DC coverage instrumentation for first-party targets only
# (never instruments third-party sodium_host, opus, or googletest).
option(DISH_COVERAGE "Enable Clang source-based + MC/DC coverage instrumentation" OFF)

function(dish_apply_coverage target)
    if(NOT DISH_COVERAGE)
        return()
    endif()
    # Apply -fcoverage-mcdc uniformly across all first-party coverage targets so shared header
    # templates/inlines never mix MC/DC and non-MC/DC records during llvm-profdata merge /
    # llvm-cov export on Clang/LLVM 18.
    target_compile_options(${target} PRIVATE -fprofile-instr-generate -fcoverage-mapping -fcoverage-mcdc)
    target_link_options(${target} PRIVATE -fprofile-instr-generate)
endfunction()

function(dish_apply_sanitizers target)
    if(DISH_SANITIZERS STREQUAL "off")
        return()
    elseif(DISH_SANITIZERS STREQUAL "asan_ubsan")
        target_compile_options(${target} PRIVATE
            -fsanitize=address,undefined -fno-omit-frame-pointer -fno-sanitize-recover=all -g)
        target_link_options(${target} PRIVATE -fsanitize=address,undefined)
    elseif(DISH_SANITIZERS STREQUAL "tsan")
        target_compile_options(${target} PRIVATE
            -fsanitize=thread -fno-omit-frame-pointer -g)
        target_link_options(${target} PRIVATE -fsanitize=thread)
    else()
        message(FATAL_ERROR "Unsupported DISH_SANITIZERS='${DISH_SANITIZERS}' (expected off, asan_ubsan, or tsan)")
    endif()
endfunction()

# Pull in googletest. Pinned to a specific tag. Bump deliberately, the
# action-pin lint in CI doesn't gate FetchContent but supply-chain hygiene
# still applies.
include(FetchContent)
FetchContent_Declare(
    googletest
    URL      https://github.com/google/googletest/archive/refs/tags/v1.18.0.tar.gz
             https://github.com/google/googletest/releases/download/v1.18.0/googletest-1.18.0.tar.gz
    URL_HASH SHA256=6e3191c1455468b3fc35a417fb565c1c5071aee1b7e7f85e30cf48a98d37d8b5
)
# Don't install gtest; we just want the test executable.
set(INSTALL_GTEST OFF CACHE BOOL "" FORCE)
FetchContent_MakeAvailable(googletest)

enable_testing()
find_package(Threads REQUIRED)

set(SATELLITE_CPP "${CMAKE_SOURCE_DIR}/../../main/cpp")

# The identity tables usb_parsers.cpp compiles, generated from the bundled controller database.
include("${SATELLITE_CPP}/controller_tables.cmake")

# The pinned libsodium the app seals with (src/main/cpp/CMakeLists.txt), built from the same
# release tarball, so the send path's bytes and its seal cost are those of the one that ships.
FetchContent_Declare(
    libsodium
    URL      https://download.libsodium.org/libsodium/releases/libsodium-1.0.22.tar.gz
             https://github.com/jedisct1/libsodium/releases/download/1.0.22-RELEASE/libsodium-1.0.22.tar.gz
    URL_HASH SHA256=adbdd8f16149e81ac6078a03aca6fc03b592b89ef7b5ed83841c086191be3349
)
FetchContent_MakeAvailable(libsodium)
set(SODIUM_SRC ${libsodium_SOURCE_DIR}/src/libsodium)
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
add_library(sodium_host STATIC ${SODIUM_SOURCES})
target_include_directories(sodium_host SYSTEM
    PUBLIC  "${SODIUM_GENERATED_INCLUDE}" "${SODIUM_SRC}/include"
    PRIVATE "${SODIUM_GENERATED_INCLUDE}/sodium" "${SODIUM_SRC}/include/sodium"
)
target_compile_definitions(sodium_host
    PUBLIC  SODIUM_STATIC=1
    PRIVATE CONFIGURED=1 NATIVE_LITTLE_ENDIAN=1 HAVE_INLINE_ASM=1 HAVE_ATOMIC_OPS=1
            __STDC_LIMIT_MACROS=1 __STDC_CONSTANT_MACROS=1)
# The app's POSIX feature set on a POSIX host; a Windows host takes libsodium's own _WIN32 paths
# (VirtualLock, RtlGenRandom from advapi32) instead. PE has no symbol visibility, so there the
# software AES takes its static lookup table rather than the hidden-visibility one.
if(WIN32)
    target_link_libraries(sodium_host PUBLIC advapi32)
    target_compile_definitions(sodium_host PRIVATE FAVOR_PERFORMANCE=1)
else()
    target_compile_definitions(sodium_host PRIVATE
        HAVE_WEAK_SYMBOLS=1 HAVE_ALLOCA_H=1 HAVE_MMAP=1 HAVE_MLOCK=1 HAVE_MADVISE=1
        HAVE_MPROTECT=1 HAVE_POSIX_MEMALIGN=1 HAVE_SYS_MMAN_H=1 HAVE_SYSCONF=1)
endif()
# libsodium's 128-bit field arithmetic where its own configure would enable it: the app build's
# probe, unchanged.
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
]=] SODIUM_HOST_HAVE_TI_MODE)
endfunction()
check_sodium_ti_mode()
if(SODIUM_HOST_HAVE_TI_MODE)
    target_compile_definitions(sodium_host PRIVATE HAVE_TI_MODE=1)
endif()
target_compile_options(sodium_host PRIVATE -O3)
include("${SATELLITE_CPP}/sodium_aes.cmake")
dish_enable_sodium_aes(sodium_host)

add_executable(gamepad_input_test
    gamepad_input_test.cpp
    "${SATELLITE_CPP}/gamepad_input.cpp"
)
target_include_directories(gamepad_input_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(gamepad_input_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(gamepad_input_test PRIVATE GTest::gtest_main)

# Pure wire-encoder unit tests: no Android / JNI dependency, just the byte-layout pins for every
# inner payload wire_encoders.h encodes or decodes, and the datagram ceilings.
add_executable(wire_encoders_test
    wire_encoders_test.cpp
)
target_include_directories(wire_encoders_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(wire_encoders_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(wire_encoders_test PRIVATE GTest::gtest_main)

# What each wire message counts as in a session's sent and received tallies, and their JSON: pure
# and header-only, so the names the bundle reads are pinned without a socket.
add_executable(message_tally_test
    message_tally_test.cpp
)
target_include_directories(message_tally_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(message_tally_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(message_tally_test PRIVATE GTest::gtest_main)

# usb_parsers.cpp fences its USB I/O behind __ANDROID__, so the decoders and rumble
# builders build and test host-side across their per-family translation units.
set(USB_PARSER_SOURCES
    "${SATELLITE_CPP}/usb_parsers.cpp"
    "${SATELLITE_CPP}/usb_parser_io.cpp"
    "${SATELLITE_CPP}/usb_parser_xbox.cpp"
    "${SATELLITE_CPP}/usb_parser_sony.cpp"
    "${SATELLITE_CPP}/usb_parser_nintendo.cpp"
    "${SATELLITE_CPP}/usb_parser_steam.cpp"
    "${SATELLITE_CPP}/usb_parser_generic.cpp"
)
add_executable(usb_parsers_test
    usb_parsers_test.cpp
    ${USB_PARSER_SOURCES}
    "${SATELLITE_CPP}/usb_hid_descriptor.cpp"
    "${SATELLITE_CPP}/gamepad_input.cpp"
)
target_include_directories(usb_parsers_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(usb_parsers_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(usb_parsers_test PRIVATE GTest::gtest_main)
dish_use_controller_tables(usb_parsers_test)

# Pure HID report-descriptor parser + layout-driven decode (no Android/USB I/O).
add_executable(usb_hid_descriptor_test
    usb_hid_descriptor_test.cpp
    "${SATELLITE_CPP}/usb_hid_descriptor.cpp"
)
target_include_directories(usb_hid_descriptor_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(usb_hid_descriptor_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(usb_hid_descriptor_test PRIVATE GTest::gtest_main)

# UDP send-counter exhaustion guard: the header the JNI send path draws every
# wire counter from (no wrap into ChaCha20 nonce reuse, contract §Crypto).
add_executable(send_counter_test
    send_counter_test.cpp
)
target_include_directories(send_counter_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(send_counter_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(send_counter_test PRIVATE GTest::gtest_main Threads::Threads)

# Controller-audio reorder window. Header-only and dependency-free by design, so
# this target links no codec at all: the ordering rules are exactly the part
# that should be provable without one. Mirrors satellite's
# tests/test_audio_jitter.cpp case for case, because both ends of one stream
# have to agree on what counts as lost, late, or worth concealing.
add_executable(audio_jitter_test
    audio_jitter_test.cpp
)
target_include_directories(audio_jitter_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(audio_jitter_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(audio_jitter_test PRIVATE GTest::gtest_main)

# The bridge thread's per-bind connection-id refs: header-only and JNI-free (the refs are a
# template parameter), so "one string per bind, released once the bind is gone" is provable here.
add_executable(bridge_connection_ids_test
    bridge_connection_ids_test.cpp
)
target_include_directories(bridge_connection_ids_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(bridge_connection_ids_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(bridge_connection_ids_test PRIVATE GTest::gtest_main)

add_executable(heartbeat_thread_test
    heartbeat_thread_test.cpp
)
target_include_directories(heartbeat_thread_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(heartbeat_thread_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(heartbeat_thread_test PRIVATE GTest::gtest_main Threads::Threads)

# The opt-in hot-path bench: std-only, so its windows, percentiles and the ping policy the
# heartbeat thread asks are provable without a device.
add_executable(hotpath_latency_test
    hotpath_latency_test.cpp
    "${SATELLITE_CPP}/hotpath_latency.cpp"
)
target_include_directories(hotpath_latency_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(hotpath_latency_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(hotpath_latency_test PRIVATE GTest::gtest_main Threads::Threads)

# The libopus wrapper, round-tripped through real encoders and decoders. Needs
# the codec, so it fetches the same pinned release the app builds against (see
# src/main/cpp/CMakeLists.txt): testing the settings against a different libopus
# would prove nothing about the one that ships.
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
# Optimised, like the codec the app ships and like sodium_host above: this build sets no build
# type, and Opus says in every unoptimised translation unit that it is too slow to be itself.
target_compile_options(opus PRIVATE -O2)

add_executable(audio_codec_test
    audio_codec_test.cpp
    "${SATELLITE_CPP}/audio_codec.cpp"
)
target_include_directories(audio_codec_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(audio_codec_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(audio_codec_test PRIVATE GTest::gtest_main opus)

# The JNI-free units the JNI layer drives: sessions, slots, the send path, the receive path and the
# queues that hand bridge reports and speaker audio to their threads.
# Their socket calls go through udp_socket.h, POSIX on a POSIX host and Winsock through the
# test-side udp_socket_windows.cpp on a Windows one.
set(DISH_CORE_SOURCES
    "${SATELLITE_CPP}/session_table.cpp"
    "${SATELLITE_CPP}/slot_table.cpp"
    "${SATELLITE_CPP}/send_path.cpp"
    "${SATELLITE_CPP}/receive_path.cpp"
    "${SATELLITE_CPP}/bridge_queue.cpp"
    "${SATELLITE_CPP}/feedback_queue.cpp"
    "${SATELLITE_CPP}/speaker_queue.cpp"
    "${SATELLITE_CPP}/usb_output.cpp"
    "${SATELLITE_CPP}/gamepad_input.cpp"
    "${SATELLITE_CPP}/hotpath_latency.cpp"
    "${SATELLITE_CPP}/audio_codec.cpp"
)
if(WIN32)
    list(APPEND DISH_CORE_SOURCES udp_socket_windows.cpp)
else()
    list(APPEND DISH_CORE_SOURCES "${SATELLITE_CPP}/udp_socket.cpp")
endif()
# dish_core_lockstats is the same units in the DISH_LOCK_STATS build: every named lock counts its
# acquisitions per thread role (tracked_mutex.h).
add_library(dish_core STATIC ${DISH_CORE_SOURCES})
add_library(dish_core_lockstats STATIC ${DISH_CORE_SOURCES})
target_compile_definitions(dish_core_lockstats PUBLIC DISH_LOCK_STATS)
foreach(core dish_core dish_core_lockstats)
    target_include_directories(${core} PUBLIC "${SATELLITE_CPP}")
    target_compile_options(${core} PRIVATE -Wall -Wextra -Wpedantic -Werror)
    target_link_libraries(${core} PUBLIC sodium_host opus Threads::Threads)
    if(WIN32)
        target_link_libraries(${core} PUBLIC ws2_32)
    endif()
endforeach()

# The satellite's end of a session on loopback, for the tests that put datagrams on a socket.
add_library(fake_satellite STATIC fake_satellite.cpp)
target_include_directories(fake_satellite PUBLIC "${CMAKE_SOURCE_DIR}" "${SATELLITE_CPP}")
target_compile_options(fake_satellite PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(fake_satellite PUBLIC sodium_host)
if(WIN32)
    target_link_libraries(fake_satellite PUBLIC ws2_32)
endif()

# tracked_mutex.h as the app builds it, and in the DISH_LOCK_STATS build the lock laws and the
# bench's lock table read.
add_executable(tracked_mutex_test tracked_mutex_test.cpp)
add_executable(tracked_mutex_stats_test tracked_mutex_test.cpp)
target_compile_definitions(tracked_mutex_stats_test PRIVATE DISH_LOCK_STATS)
foreach(mutex_test tracked_mutex_test tracked_mutex_stats_test)
    target_include_directories(${mutex_test} PRIVATE "${SATELLITE_CPP}")
    target_compile_options(${mutex_test} PRIVATE -Wall -Wextra -Wpedantic -Werror)
    target_link_libraries(${mutex_test} PRIVATE GTest::gtest_main Threads::Threads)
endforeach()

# The lock-free ring, turn queue and worker wake the hand-off queues are built on: header-only.
foreach(primitive_test mpmc_ring_test turn_queue_test worker_wake_test)
    add_executable(${primitive_test} ${primitive_test}.cpp)
    target_include_directories(${primitive_test} PRIVATE "${SATELLITE_CPP}")
    target_compile_options(${primitive_test} PRIVATE -Wall -Wextra -Wpedantic -Werror)
    target_link_libraries(${primitive_test} PRIVATE GTest::gtest_main Threads::Threads)
endforeach()

# Pure lock-free Direct-USB feedback bypass router and rumble duration clamp (TSan-tested).
add_executable(direct_feedback_router_test
    direct_feedback_router_test.cpp
)
target_include_directories(direct_feedback_router_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(direct_feedback_router_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(direct_feedback_router_test PRIVATE GTest::gtest_main Threads::Threads)

# send_path_test also holds the units to the bytes pinned in wire_vectors.h.
foreach(unit_test udp_socket_test session_table_test send_path_test
                  slot_table_test receive_path_test bridge_queue_test feedback_queue_test
                  speaker_queue_test usb_device_table_test usb_output_test)
    add_executable(${unit_test} ${unit_test}.cpp)
    target_compile_options(${unit_test} PRIVATE -Wall -Wextra -Wpedantic -Werror)
    target_link_libraries(${unit_test} PRIVATE GTest::gtest_main fake_satellite dish_core)
endforeach()

# Pure host-tested Direct-USB report pipeline (125 Hz IMU cap, Switch handshake, BLE scheduler,
# JSON output, GIP acks, receiver slot links) and USB parser I/O over FakeUsbTransport.
add_executable(usb_report_pipeline_test
    usb_report_pipeline_test.cpp
    "${SATELLITE_CPP}/usb_report_pipeline.cpp"
    ${USB_PARSER_SOURCES}
    "${SATELLITE_CPP}/usb_hid_descriptor.cpp"
)
target_include_directories(usb_report_pipeline_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(usb_report_pipeline_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(usb_report_pipeline_test PRIVATE GTest::gtest_main dish_core)
dish_use_controller_tables(usb_report_pipeline_test)

add_executable(usb_parser_io_test
    usb_parser_io_test.cpp
    ${USB_PARSER_SOURCES}
    "${SATELLITE_CPP}/usb_hid_descriptor.cpp"
    "${SATELLITE_CPP}/gamepad_input.cpp"
)
target_include_directories(usb_parser_io_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(usb_parser_io_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(usb_parser_io_test PRIVATE GTest::gtest_main)
dish_use_controller_tables(usb_parser_io_test)

# The byte-level assembly (shifts, masks, sign extension) at 0x00, 0x7F, 0x80 and 0xFF in every
# position, across the wire encoders, both paths, the USB decoders and the HID descriptor reader.
add_executable(byte_boundaries_test
    byte_boundaries_test.cpp
    ${USB_PARSER_SOURCES}
    "${SATELLITE_CPP}/usb_hid_descriptor.cpp"
)
target_include_directories(byte_boundaries_test PRIVATE "${SATELLITE_CPP}")
target_compile_options(byte_boundaries_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(byte_boundaries_test PRIVATE GTest::gtest_main fake_satellite dish_core)
dish_use_controller_tables(byte_boundaries_test)

# The media lane (satellite docs/contract.md, "The media lane"), every unit held to the vectors the
# reference in tools/screen-reference writes. screen_vectors.h reads its arrays through std::span,
# so these targets alone are C++20. screen_sender.h is the PC's end, written from the contract
# rather than from the units it feeds.
set(SCREEN_SOURCES
    "${SATELLITE_CPP}/media_crypto.cpp"
    "${SATELLITE_CPP}/viewer_identity.cpp"
    "${SATELLITE_CPP}/gf256.cpp"
    "${SATELLITE_CPP}/shard_rebuild.cpp"
    "${SATELLITE_CPP}/frame_store.cpp"
    "${SATELLITE_CPP}/cursor_mailbox.cpp"
    "${SATELLITE_CPP}/lane_receiver.cpp"
    "${SATELLITE_CPP}/sound_decoder.cpp"
    "${SATELLITE_CPP}/sound_thread.cpp"
    "${SATELLITE_CPP}/picture_thread.cpp"
    "${SATELLITE_CPP}/waiting_decoder.cpp"
    "${SATELLITE_CPP}/queue_output.cpp"
    "${SATELLITE_CPP}/moonlight_crypto.cpp"
    "${SATELLITE_CPP}/moonlight_video_reassembler.cpp"
    "${SATELLITE_CPP}/moonlight_audio_reassembler.cpp"
)
# The socket and its thread sleep on ppoll and an eventfd and read with recvmmsg, as Android can.
if(CMAKE_SYSTEM_NAME STREQUAL "Linux")
    list(APPEND SCREEN_SOURCES
        "${SATELLITE_CPP}/media_socket.cpp"
        "${SATELLITE_CPP}/media_receiver.cpp"
        "${SATELLITE_CPP}/screen_viewer.cpp"
        "${SATELLITE_CPP}/moonlight_control_socket.cpp"
        "${SATELLITE_CPP}/moonlight_viewer.cpp")
endif()
add_library(dish_screen STATIC ${SCREEN_SOURCES})
add_library(dish_screen_lockstats STATIC ${SCREEN_SOURCES})
target_compile_definitions(dish_screen_lockstats PUBLIC DISH_LOCK_STATS)
foreach(screen dish_screen dish_screen_lockstats)
    target_include_directories(${screen} PUBLIC "${SATELLITE_CPP}")
    target_compile_options(${screen} PRIVATE -Wall -Wextra -Wpedantic -Werror)
    # Android's x86_64 ABI has SSSE3; a host x86-64 compiler has to be told.
    if(CMAKE_SYSTEM_PROCESSOR MATCHES "^(x86_64|AMD64)$" AND NOT MSVC)
        target_compile_options(${screen} PRIVATE -mssse3)
    endif()
    target_link_libraries(${screen} PUBLIC sodium_host opus Threads::Threads)
endforeach()
set(SCREEN_UNIT_TESTS replay_window_test media_crypto_test screen_wire_test shard_rebuild_test
    spsc_ring_test stream_clock_test frame_store_test lane_receiver_test
    sound_playback_test sound_callbacks_test aaudio_xrun_tuner_test picture_thread_test
    decoder_load_test viewer_behind_test viewer_identity_test codec_keys_test
    media_path_test waiting_decoder_test queue_output_test
    audio_resampler_test moonlight_media_test protocol7_wire_test)
if(CMAKE_SYSTEM_NAME STREQUAL "Linux")
    list(APPEND SCREEN_UNIT_TESTS media_loopback_test screen_viewer_test viewer_shortage_test
        moonlight_control_socket_test)
endif()
foreach(unit_test ${SCREEN_UNIT_TESTS})
    add_executable(${unit_test} ${unit_test}.cpp)
    set_target_properties(${unit_test} PROPERTIES CXX_STANDARD 20 CXX_STANDARD_REQUIRED ON)
    target_include_directories(${unit_test} PRIVATE "${CMAKE_SOURCE_DIR}")
    target_compile_options(${unit_test} PRIVATE -Wall -Wextra -Wpedantic -Werror)
    target_link_libraries(${unit_test} PRIVATE GTest::gtest_main dish_screen)
endforeach()
# Shared lock-free ViewerTable (screen_jni + moonlight_jni) verified under TSan and DISH_LOCK_STATS.
add_executable(viewer_table_test viewer_table_test.cpp)
set_target_properties(viewer_table_test PROPERTIES CXX_STANDARD 20 CXX_STANDARD_REQUIRED ON)
target_include_directories(viewer_table_test PRIVATE "${CMAKE_SOURCE_DIR}")
target_compile_options(viewer_table_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(viewer_table_test PRIVATE GTest::gtest_main dish_screen_lockstats)
list(APPEND SCREEN_UNIT_TESTS viewer_table_test)

# The locks and the heap, thread by thread, over a whole stream.
if(CMAKE_SYSTEM_NAME STREQUAL "Linux")
    add_executable(viewer_laws_test viewer_laws_test.cpp counted_heap.cpp)
    target_include_directories(viewer_laws_test PRIVATE "${CMAKE_SOURCE_DIR}")
    target_compile_options(viewer_laws_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
    target_link_libraries(viewer_laws_test PRIVATE GTest::gtest_main dish_screen_lockstats)
    list(APPEND SCREEN_UNIT_TESTS viewer_laws_test)

    add_executable(moonlight_viewer_laws_test moonlight_viewer_laws_test.cpp counted_heap.cpp)
    target_include_directories(moonlight_viewer_laws_test PRIVATE "${CMAKE_SOURCE_DIR}")
    target_compile_options(moonlight_viewer_laws_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
    target_link_libraries(moonlight_viewer_laws_test PRIVATE GTest::gtest_main dish_screen_lockstats)
    list(APPEND SCREEN_UNIT_TESTS moonlight_viewer_laws_test)
endif()

# Deterministic parser fuzz corpus + mutation replay over HID descriptors, all USB/BLE controller
# decoders, and raw + authenticated wire datagrams (always runs under normal, ASan+UBSan, TSan,
# and ARMv7 builds).
add_executable(fuzz_corpus_test
    fuzz/fuzz_corpus_test.cpp
    ${USB_PARSER_SOURCES}
    "${SATELLITE_CPP}/usb_hid_descriptor.cpp"
)
target_include_directories(fuzz_corpus_test PRIVATE "${SATELLITE_CPP}" "${CMAKE_SOURCE_DIR}")
target_compile_definitions(fuzz_corpus_test PRIVATE
    DISH_FUZZ_CORPUS_DIR="${CMAKE_SOURCE_DIR}/fuzz/corpus")
target_compile_options(fuzz_corpus_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(fuzz_corpus_test PRIVATE GTest::gtest_main fake_satellite dish_core dish_screen)
dish_use_controller_tables(fuzz_corpus_test)

# Optional Clang libFuzzer harnesses for long-running local fuzzing campaigns:
#   CC=clang CXX=clang++ cmake -S app/src/test/cpp -B build/fuzz -DDISH_FUZZ=ON
#   cmake --build build/fuzz --target fuzz_media_lane fuzz_seeds
#   build/fuzz/fuzz_media_lane -max_total_time=300 -timeout=5 found build/fuzz/seeds/media
# The corpus is kept as hex, which means nothing to a target until fuzz_seeds has written its bytes.
option(DISH_FUZZ "Build Clang libFuzzer targets for HID, USB, and wire parsers" OFF)
if(DISH_FUZZ)
    # The code under test is instrumented like the harness: without it the fuzzer sees no coverage
    # in the libraries, and neither sanitizer looks at them.
    foreach(fuzzed dish_core dish_screen fake_satellite)
        target_compile_options(${fuzzed} PRIVATE
            -fsanitize=fuzzer-no-link,address,undefined -fno-sanitize-recover=all
            -fno-omit-frame-pointer -g)
    endforeach()
    find_package(Python3 REQUIRED COMPONENTS Interpreter)
    add_custom_target(fuzz_seeds
        COMMAND "${Python3_EXECUTABLE}" "${CMAKE_SOURCE_DIR}/fuzz/write_seeds.py"
                "${CMAKE_SOURCE_DIR}/fuzz/corpus" "${CMAKE_BINARY_DIR}/seeds"
        VERBATIM)
    foreach(fuzz_target fuzz_hid_descriptor fuzz_usb_parsers fuzz_receive_datagram fuzz_media_lane
                        fuzz_moonlight_media)
        add_executable(${fuzz_target}
            "fuzz/${fuzz_target}.cpp"
            ${USB_PARSER_SOURCES}
            "${SATELLITE_CPP}/usb_hid_descriptor.cpp"
        )
        target_include_directories(${fuzz_target} PRIVATE "${SATELLITE_CPP}" "${CMAKE_SOURCE_DIR}")
        target_compile_options(${fuzz_target} PRIVATE
            -Wall -Wextra -Wpedantic -Werror
            -fsanitize=fuzzer,address,undefined -fno-sanitize-recover=all -fno-omit-frame-pointer -g)
        target_link_options(${fuzz_target} PRIVATE -fsanitize=fuzzer,address,undefined)
        target_link_libraries(${fuzz_target} PRIVATE fake_satellite dish_core dish_screen)
        dish_use_controller_tables(${fuzz_target})
    endforeach()
endif()

# Stateful property & model-checking suite over pure C++ state machines, rings, FEC, and counters.
add_executable(property_stateful_test property_stateful_test.cpp)
set_target_properties(property_stateful_test PROPERTIES CXX_STANDARD 20 CXX_STANDARD_REQUIRED ON)
target_include_directories(property_stateful_test PRIVATE "${SATELLITE_CPP}" "${CMAKE_SOURCE_DIR}")
target_compile_options(property_stateful_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(property_stateful_test PRIVATE GTest::gtest_main dish_screen)

# Which locks each thread role takes and what it allocates on the hot path, held to lists that only shrink.
add_executable(lock_laws_test lock_laws_test.cpp counted_heap.cpp)
target_compile_options(lock_laws_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(lock_laws_test PRIVATE GTest::gtest_main fake_satellite dish_core_lockstats)

# System-call laws via seccomp user-notif: proves uncontended producers make only sendto, contended
# producers make 0 syscalls, and the overflow sender thread sleeps at 0 Hz. Excluded from sanitizer,
# fuzz, and cross-compiled qemu builds whose runtimes issue syscalls or cannot use seccomp notif.
set(DISH_HAS_SYSCALL_LAWS FALSE)
if(CMAKE_SYSTEM_NAME STREQUAL "Linux" AND NOT CMAKE_CROSSCOMPILING AND
   DISH_SANITIZERS STREQUAL "off" AND NOT DISH_FUZZ AND NOT DISH_COVERAGE)
    set(DISH_HAS_SYSCALL_LAWS TRUE)
    add_executable(syscall_laws_test syscall_laws_test.cpp)
    target_compile_options(syscall_laws_test PRIVATE -Wall -Wextra -Wpedantic -Werror)
    target_link_libraries(syscall_laws_test PRIVATE GTest::gtest_main fake_satellite dish_core)
endif()

# The host bench (tools/bench/README.md, "Host bench"). Its --smoke runs every scenario briefly and
# fails only on the harness's own accounting, never on a latency.
option(DISH_BENCH "Build bench_send_path and run its --smoke under ctest" ON)
option(DISH_BENCH_LOCKSTATS "Build bench_send_path_lockstats, the bench with lock statistics" OFF)
if(DISH_BENCH)
    add_executable(bench_send_path send_path_bench.cpp)
    target_link_libraries(bench_send_path PRIVATE fake_satellite dish_core)
    add_test(NAME send_path_bench_smoke
             COMMAND bench_send_path --smoke --json "${CMAKE_BINARY_DIR}/send_path_bench_smoke.json")
    set_tests_properties(send_path_bench_smoke PROPERTIES RUN_SERIAL TRUE)
endif()
if(DISH_BENCH_LOCKSTATS)
    add_executable(bench_send_path_lockstats send_path_bench.cpp)
    target_link_libraries(bench_send_path_lockstats PRIVATE fake_satellite dish_core_lockstats)
    add_test(NAME send_path_bench_lockstats_smoke
             COMMAND bench_send_path_lockstats --smoke
                     --json "${CMAKE_BINARY_DIR}/send_path_bench_lockstats_smoke.json")
    set_tests_properties(send_path_bench_lockstats_smoke PROPERTIES RUN_SERIAL TRUE)
endif()
foreach(bench bench_send_path bench_send_path_lockstats)
    if(TARGET ${bench})
        target_compile_options(${bench} PRIVATE -Wall -Wextra -Wpedantic -Werror)
    endif()
endforeach()

set(DISH_ALL_FIRST_PARTY_TARGETS
    dish_core
    dish_core_lockstats
    fake_satellite
    gamepad_input_test
    wire_encoders_test
    message_tally_test
    usb_parsers_test
    usb_hid_descriptor_test
    send_counter_test
    audio_jitter_test
    bridge_connection_ids_test
    heartbeat_thread_test
    hotpath_latency_test
    audio_codec_test
    tracked_mutex_test
    tracked_mutex_stats_test
    mpmc_ring_test
    turn_queue_test
    worker_wake_test
    udp_socket_test
    direct_feedback_router_test
    session_table_test
    send_path_test
    slot_table_test
    receive_path_test
    bridge_queue_test
    feedback_queue_test
    speaker_queue_test
    usb_device_table_test
    usb_output_test
    usb_report_pipeline_test
    usb_parser_io_test
    byte_boundaries_test
    fuzz_corpus_test
    property_stateful_test
    lock_laws_test
    dish_screen
    dish_screen_lockstats
    ${SCREEN_UNIT_TESTS}
)
foreach(t ${DISH_ALL_FIRST_PARTY_TARGETS})
    dish_apply_sanitizers(${t})
    dish_apply_coverage(${t})
endforeach()
foreach(bench bench_send_path bench_send_path_lockstats)
    if(TARGET ${bench})
        dish_apply_sanitizers(${bench})
    endif()
endforeach()

include(GoogleTest)

# DISCOVERY_MODE PRE_TEST, not the default POST_BUILD: CMake 4.x names the
# scratch file its post-build discovery step writes after a hash of an argument
# it never actually passes, so every target here writes the same
# cmake_test_discovery_*.json. That step is appended to the target's LINK
# command, so a parallel build races several targets over one file, and the run
# either fails outright or hands ctest one target's tests listed under another
# (seen locally on 4.4.0: totals both above and below the real one). Discovering
# at ctest time instead is serial by construction and generator-independent, so
# it holds for the Makefile generator CI uses as well as Ninja here.
gtest_discover_tests(gamepad_input_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(wire_encoders_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(usb_parsers_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(usb_hid_descriptor_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(send_counter_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(message_tally_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(send_path_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(udp_socket_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(direct_feedback_router_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(session_table_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(slot_table_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(receive_path_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(bridge_queue_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(feedback_queue_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(speaker_queue_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(mpmc_ring_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(turn_queue_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(worker_wake_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(usb_device_table_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(usb_output_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(usb_report_pipeline_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(usb_parser_io_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(tracked_mutex_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(tracked_mutex_stats_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(lock_laws_test DISCOVERY_MODE PRE_TEST PROPERTIES RUN_SERIAL TRUE)
if(DISH_HAS_SYSCALL_LAWS)
    gtest_discover_tests(syscall_laws_test DISCOVERY_MODE PRE_TEST PROPERTIES RUN_SERIAL TRUE)
endif()
gtest_discover_tests(audio_jitter_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(heartbeat_thread_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(hotpath_latency_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(audio_codec_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(bridge_connection_ids_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(byte_boundaries_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(fuzz_corpus_test DISCOVERY_MODE PRE_TEST)
gtest_discover_tests(property_stateful_test DISCOVERY_MODE PRE_TEST)
set(SERIAL_SCREEN_TESTS media_loopback_test screen_viewer_test viewer_laws_test
    moonlight_viewer_laws_test)
foreach(unit_test ${SCREEN_UNIT_TESTS})
    if(unit_test IN_LIST SERIAL_SCREEN_TESTS)
        gtest_discover_tests(${unit_test} DISCOVERY_MODE PRE_TEST PROPERTIES RUN_SERIAL TRUE)
    else()
        gtest_discover_tests(${unit_test} DISCOVERY_MODE PRE_TEST)
    endif()
endforeach()
