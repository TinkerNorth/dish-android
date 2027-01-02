#!/usr/bin/env bash
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
# The C++ host tests, on Linux only (they use sem_timedwait and SO_BUSY_POLL).
#
#   scripts/native-tests.sh host       the tests and the host bench with the lock-statistics build,
#                                      then the measurements report tests over the JSON the bench
#                                      smokes wrote
#   scripts/native-tests.sh host-asan  the host tests built with AddressSanitizer + UBSan
#   scripts/native-tests.sh host-tsan  the host tests built with ThreadSanitizer
#   scripts/native-tests.sh host-coverage
#                                      the host tests built with Clang 18 llvm-cov + -fcoverage-mcdc
#                                      on Tier 0 pure C++ units, merged and checked against
#                                      scripts/coverage-ratchet-native.json
#   scripts/native-tests.sh armv7      the tests as 32-bit ARM binaries under qemu-arm; needs
#                                      g++-arm-linux-gnueabihf and qemu-user
#   scripts/native-tests.sh fuzz       every libFuzzer target, mutating from its seeds for
#                                      FUZZ_SECONDS (default 10) each, under ASan + UBSan; needs
#                                      clang and libclang-rt-18-dev. What a target finds is left in
#                                      build/native-fuzz/found
#
# scripts/native-tests-docker.sh runs this inside a container, for a host that is not Linux.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

JOBS="${JOBS:-$(nproc 2>/dev/null || sysctl -n hw.ncpu)}"

cmake_common_args() {
  local build_dir="$1"
  CMAKE_ARGS=()
  if [ ! -f "$build_dir/CMakeCache.txt" ] && command -v ninja >/dev/null 2>&1; then
    CMAKE_ARGS+=(-G Ninja)
  fi
  if [ "${DISH_CCACHE:-0}" = "1" ] && command -v ccache >/dev/null 2>&1; then
    CMAKE_ARGS+=(
      -DCMAKE_C_COMPILER_LAUNCHER=ccache
      -DCMAKE_CXX_COMPILER_LAUNCHER=ccache
    )
  fi
  if [ -n "${DISH_CMAKE_DEPS_CACHE:-}" ]; then
    if [ -d "${DISH_CMAKE_DEPS_CACHE}/libsodium-src" ]; then
      CMAKE_ARGS+=("-DFETCHCONTENT_SOURCE_DIR_LIBSODIUM=${DISH_CMAKE_DEPS_CACHE}/libsodium-src")
    fi
    if [ -d "${DISH_CMAKE_DEPS_CACHE}/opus-src" ]; then
      CMAKE_ARGS+=("-DFETCHCONTENT_SOURCE_DIR_OPUS=${DISH_CMAKE_DEPS_CACHE}/opus-src")
    fi
    if [ -d "${DISH_CMAKE_DEPS_CACHE}/googletest-src" ]; then
      CMAKE_ARGS+=("-DFETCHCONTENT_SOURCE_DIR_GOOGLETEST=${DISH_CMAKE_DEPS_CACHE}/googletest-src")
    fi
  fi
}

case "${1:-}" in
  host)
    cmake_common_args build/native-test
    cmake -S app/src/test/cpp -B build/native-test \
      ${CMAKE_ARGS[@]+"${CMAKE_ARGS[@]}"} \
      -DCMAKE_BUILD_TYPE=RelWithDebInfo \
      -DDISH_BENCH_LOCKSTATS=ON
    cmake --build build/native-test --parallel "$JOBS"
    ctest --test-dir build/native-test --output-on-failure --no-tests=error --parallel "$JOBS"
    build/native-test/bench_send_path --smoke
    # measurements.yml's report, also read against the JSON both smokes under ctest wrote.
    DISH_BENCH_JSON="build/native-test/send_path_bench_smoke.json:build/native-test/send_path_bench_lockstats_smoke.json" \
      python3 -m unittest discover -s scripts -p 'measurements_report_test.py' -t scripts
    ;;
  host-asan)
    cmake_common_args build/native-test-asan
    cmake -S app/src/test/cpp -B build/native-test-asan \
      ${CMAKE_ARGS[@]+"${CMAKE_ARGS[@]}"} \
      -DCMAKE_BUILD_TYPE=RelWithDebInfo \
      -DCMAKE_C_FLAGS_RELWITHDEBINFO="-O1 -g -DNDEBUG" \
      -DCMAKE_CXX_FLAGS_RELWITHDEBINFO="-O1 -g -DNDEBUG" \
      -DDISH_SANITIZERS=asan_ubsan \
      -DDISH_BENCH=OFF
    cmake --build build/native-test-asan --parallel "$JOBS"
    ASAN_OPTIONS="detect_leaks=1:strict_string_checks=1:detect_stack_use_after_return=1:abort_on_error=1" \
    UBSAN_OPTIONS="print_stacktrace=1:halt_on_error=1" \
      ctest --test-dir build/native-test-asan --output-on-failure --no-tests=error --parallel "$JOBS"
    ;;
  host-tsan)
    cmake_common_args build/native-test-tsan
    cmake -S app/src/test/cpp -B build/native-test-tsan \
      ${CMAKE_ARGS[@]+"${CMAKE_ARGS[@]}"} \
      -DCMAKE_BUILD_TYPE=RelWithDebInfo \
      -DCMAKE_C_FLAGS_RELWITHDEBINFO="-O1 -g -DNDEBUG" \
      -DCMAKE_CXX_FLAGS_RELWITHDEBINFO="-O1 -g -DNDEBUG" \
      -DDISH_SANITIZERS=tsan \
      -DDISH_BENCH=OFF
    cmake --build build/native-test-tsan --parallel "$JOBS"
    TSAN_OPTIONS="halt_on_error=1:second_deadlock_stack=1" \
      ctest --test-dir build/native-test-tsan --output-on-failure --no-tests=error --parallel "$JOBS"
    ;;
  host-coverage)
    cmake_common_args build/native-cov
    CC=clang CXX=clang++ cmake -S app/src/test/cpp -B build/native-cov \
      ${CMAKE_ARGS[@]+"${CMAKE_ARGS[@]}"} \
      -DCMAKE_BUILD_TYPE=Debug \
      -DDISH_COVERAGE=ON \
      -DDISH_BENCH=OFF
    cmake --build build/native-cov --parallel "$JOBS"
    rm -rf build/native-cov/profraw
    mkdir -p build/native-cov/profraw
    LLVM_PROFILE_FILE="$PWD/build/native-cov/profraw/and-%p-%m.profraw" \
      ctest --test-dir build/native-cov --output-on-failure --no-tests=error --parallel "$JOBS"
    llvm-profdata merge -sparse build/native-cov/profraw/*.profraw -o build/native-cov/default.profdata
    cov_objs=()
    first_bin=""
    for bin in build/native-cov/*_test; do
      if [ -f "$bin" ] && [ -x "$bin" ]; then
        if [ -z "$first_bin" ]; then
          first_bin="$bin"
        else
          cov_objs+=(-object "$bin")
        fi
      fi
    done
    if [ -z "$first_bin" ]; then
      echo "host-coverage: no *_test executables found in build/native-cov" >&2
      exit 1
    fi
    llvm-cov export --format=text --skip-expansions \
      --instr-profile=build/native-cov/default.profdata \
      --ignore-filename-regex='(^|/)(_deps|src/test|build/native-cov)/' \
      "$first_bin" ${cov_objs[@]+"${cov_objs[@]}"} \
      > build/native-cov/coverage.json
    if [ ! -f scripts/coverage-ratchet-native.json ]; then
      echo "host-coverage: missing required ratchet file scripts/coverage-ratchet-native.json" >&2
      exit 1
    fi
    extra_cov_args=()
    if [ -n "${DISH_COVERAGE_DIFF_BASE:-}" ]; then
      extra_cov_args+=(--diff-base "$DISH_COVERAGE_DIFF_BASE")
    fi
    if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
      extra_cov_args+=(--summary-md "$GITHUB_STEP_SUMMARY")
    fi
    if [ "${DISH_COVERAGE_BOOTSTRAP:-0}" = "1" ]; then
      extra_cov_args+=(--bootstrap)
    fi
    python3 -I scripts/check_coverage.py \
      --llvm-cov build/native-cov/coverage.json \
      --ratchet scripts/coverage-ratchet-native.json \
      --out-json build/native-cov/coverage-summary.json \
      ${extra_cov_args[@]+"${extra_cov_args[@]}"}
    ;;
  armv7)
    # NEON is part of Android's armeabi-v7a baseline, but this compiler defaults to VFPv3-D16
    # alone, which opus's NEON sources cannot build against.
    cmake_common_args build/native-test-armv7
    cmake -S app/src/test/cpp -B build/native-test-armv7 \
      ${CMAKE_ARGS[@]+"${CMAKE_ARGS[@]}"} \
      -DCMAKE_BUILD_TYPE=RelWithDebInfo \
      -DCMAKE_SYSTEM_NAME=Linux \
      -DCMAKE_SYSTEM_PROCESSOR=arm \
      -DCMAKE_C_COMPILER=arm-linux-gnueabihf-gcc \
      -DCMAKE_CXX_COMPILER=arm-linux-gnueabihf-g++ \
      -DCMAKE_C_FLAGS=-mfpu=neon \
      -DCMAKE_CXX_FLAGS=-mfpu=neon \
      "-DCMAKE_CROSSCOMPILING_EMULATOR=qemu-arm;-L;/usr/arm-linux-gnueabihf"
    cmake --build build/native-test-armv7 --parallel "$JOBS"
    file build/native-test-armv7/gamepad_input_test
    file build/native-test-armv7/gamepad_input_test | grep -q 'ELF 32-bit LSB .* ARM'
    ctest --test-dir build/native-test-armv7 --output-on-failure --no-tests=error --parallel "$JOBS"
    ;;
  fuzz)
    cmake_common_args build/native-fuzz
    CC=clang CXX=clang++ cmake -S app/src/test/cpp -B build/native-fuzz \
      ${CMAKE_ARGS[@]+"${CMAKE_ARGS[@]}"} \
      -DCMAKE_BUILD_TYPE=RelWithDebInfo \
      -DDISH_FUZZ=ON \
      -DDISH_BENCH=OFF
    cmake --build build/native-fuzz --parallel "$JOBS" --target fuzz_seeds \
      fuzz_hid_descriptor fuzz_usb_parsers fuzz_receive_datagram fuzz_media_lane \
      fuzz_moonlight_media
    mkdir -p build/native-fuzz/found build/native-fuzz/logs
    pids=()
    names=()
    for pair in hid_descriptor:hid usb_parsers:usb receive_datagram:wire media_lane:media moonlight_media:moonlight; do
      name="${pair%%:*}"
      seeds="build/native-fuzz/seeds/${pair##*:}"
      grown="build/native-fuzz/grown/${pair##*:}"
      mkdir -p "$grown"
      build/native-fuzz/"fuzz_${name}" -max_total_time="${FUZZ_SECONDS:-10}" -timeout=5 \
        -rss_limit_mb=2048 -print_final_stats=1 \
        -artifact_prefix="build/native-fuzz/found/${name}-" "$grown" "$seeds" \
        >"build/native-fuzz/logs/${name}.log" 2>&1 &
      pids+=("$!")
      names+=("$name")
    done
    fuzz_fail=0
    for i in "${!pids[@]}"; do
      rc=0
      wait "${pids[$i]}" || rc=$?
      echo "=== fuzz_${names[$i]} (exit $rc) ==="
      cat "build/native-fuzz/logs/${names[$i]}.log"
      if [ "$rc" -ne 0 ]; then
        fuzz_fail=1
      fi
    done
    exit "$fuzz_fail"
    ;;
  *)
    echo "usage: native-tests.sh host|host-asan|host-tsan|host-coverage|armv7|fuzz" >&2
    exit 2
    ;;
esac
