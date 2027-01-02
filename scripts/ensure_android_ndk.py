#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Installs, verifies, and retries Android NDK and CMake SDK packages before Gradle configures :app.

    python3 scripts/ensure_android_ndk.py \
        --sdk-root "$ANDROID_HOME" \
        --ndk-version 28.2.13676358 \
        --cmake-version 3.22.1

Every CI job that configures :app triggers AGP's NDK resolution because app/build.gradle.kts
declares ndkVersion and externalNativeBuild.cmake. Without a pre-verified install, Gradle
downloads the NDK itself with no cache and no integrity recovery (run 52801495416 failed with
"Archive is not a ZIP archive"). This script owns installation and verification for the single
setup-android-sdk action: a cache hit verifies in milliseconds, a corrupt or partial directory
is purged and retried with backoff, and a persistent failure stops fast with exact diagnostics.
"""
import argparse
import os
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

DEFAULT_ATTEMPTS = 3
DEFAULT_BACKOFF_S = 5.0
DEFAULT_PROBE_TIMEOUT_S = 30
DEFAULT_INSTALL_TIMEOUT_S = 300


def parse_source_properties(path: Path) -> dict[str, str]:
    """Parse an Android SDK package's source.properties file into key/value pairs."""
    props: dict[str, str] = {}
    for raw_line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        props[key.strip()] = value.strip()
    return props


def is_valid_xml(path: Path) -> bool:
    if not path.is_file() or path.stat().st_size == 0:
        return False
    try:
        ET.parse(path)
        return True
    except ET.ParseError:
        return False


def _decode_stream(value: str | bytes | None) -> str:
    if value is None:
        return ""
    if isinstance(value, bytes):
        return value.decode("utf-8", errors="replace").strip()
    return value.strip()


def default_probe(cmd: list[str], timeout_s: float = DEFAULT_PROBE_TIMEOUT_S) -> tuple[int, str]:
    try:
        proc = subprocess.run(cmd, capture_output=True, text=True, check=False, timeout=timeout_s)
        return proc.returncode, (proc.stdout + "\n" + proc.stderr).strip()
    except subprocess.TimeoutExpired as exc:
        partial = "\n".join(p for p in (_decode_stream(exc.stdout), _decode_stream(exc.stderr)) if p)
        msg = f"probe timed out after {timeout_s}s"
        return 124, f"{msg}\n{partial}".strip()
    except OSError as exc:
        return 127, str(exc)


def _exe_candidates(directory: Path, stem: str) -> list[Path]:
    return [directory / f"{stem}.exe", directory / stem]


def find_executable(directory: Path, stem: str) -> Path | None:
    for candidate in _exe_candidates(directory, stem):
        if candidate.is_file() and (os.name == "nt" or os.access(candidate, os.X_OK)):
            return candidate
    return None


def verify_ndk(sdk_root: Path, version: str, probe=default_probe) -> list[str]:
    """Return a list of integrity defects for the installed NDK; empty means healthy."""
    ndk_dir = sdk_root / "ndk" / version
    if not ndk_dir.is_dir():
        return [f"NDK directory missing: {ndk_dir}"]

    defects: list[str] = []
    source_props = ndk_dir / "source.properties"
    if not source_props.is_file():
        defects.append(f"NDK missing source.properties: {source_props}")
    else:
        revision = parse_source_properties(source_props).get("Pkg.Revision", "")
        if revision != version:
            defects.append(f"NDK Pkg.Revision mismatch: expected {version!r}, found {revision!r}")

    package_xml = ndk_dir / "package.xml"
    if not is_valid_xml(package_xml):
        defects.append(f"NDK package.xml missing or corrupt: {package_xml}")

    toolchain_cmake = ndk_dir / "build" / "cmake" / "android.toolchain.cmake"
    if not toolchain_cmake.is_file() or toolchain_cmake.stat().st_size == 0:
        defects.append(f"NDK toolchain file missing or empty: {toolchain_cmake}")

    prebuilt_root = ndk_dir / "toolchains" / "llvm" / "prebuilt"
    clang_bin = None
    if prebuilt_root.is_dir():
        for host_dir in sorted(prebuilt_root.iterdir()):
            if host_dir.is_dir():
                clang_bin = find_executable(host_dir / "bin", "clang")
                if clang_bin is not None:
                    break
    if clang_bin is None:
        defects.append(f"NDK clang executable missing under {prebuilt_root}")
    else:
        rc, output = probe([str(clang_bin), "--version"])
        if rc != 0:
            defects.append(f"NDK clang --version failed (rc={rc}): {output}")

    return defects


def verify_cmake(sdk_root: Path, version: str, probe=default_probe) -> list[str]:
    """Return a list of integrity defects for the installed SDK CMake; empty means healthy."""
    cmake_dir = sdk_root / "cmake" / version
    if not cmake_dir.is_dir():
        return [f"CMake directory missing: {cmake_dir}"]

    defects: list[str] = []
    source_props = cmake_dir / "source.properties"
    if not source_props.is_file():
        defects.append(f"CMake missing source.properties: {source_props}")
    else:
        revision = parse_source_properties(source_props).get("Pkg.Revision", "")
        if not revision.startswith(version):
            defects.append(f"CMake Pkg.Revision mismatch: expected prefix {version!r}, found {revision!r}")

    package_xml = cmake_dir / "package.xml"
    if not is_valid_xml(package_xml):
        defects.append(f"CMake package.xml missing or corrupt: {package_xml}")

    bin_dir = cmake_dir / "bin"
    cmake_bin = find_executable(bin_dir, "cmake")
    if cmake_bin is None:
        defects.append(f"CMake executable missing in {bin_dir}")
    else:
        rc, output = probe([str(cmake_bin), "--version"])
        if rc != 0 or version not in output:
            defects.append(f"CMake --version check failed (rc={rc}, expected {version!r}): {output}")

    if find_executable(bin_dir, "ninja") is None:
        defects.append(f"Ninja executable missing in {bin_dir}")

    return defects


def find_sdkmanager(sdk_root: Path) -> Path:
    candidates = [
        sdk_root / "cmdline-tools" / "latest" / "bin" / "sdkmanager",
        sdk_root / "cmdline-tools" / "latest" / "bin" / "sdkmanager.bat",
    ]
    for path in candidates:
        if path.is_file():
            return path
    raise FileNotFoundError(f"sdkmanager not found under {sdk_root / 'cmdline-tools' / 'latest' / 'bin'}")


def purge_corrupt_state(sdk_root: Path, purge_ndk: str | None, purge_cmake: str | None):
    targets = [sdk_root / ".temp"]
    if purge_ndk is not None:
        targets.extend([sdk_root / "ndk" / purge_ndk, sdk_root / "ndk" / ".installer"])
    if purge_cmake is not None:
        targets.extend([sdk_root / "cmake" / purge_cmake, sdk_root / "cmake" / ".installer"])
    for target in targets:
        if target.exists():
            shutil.rmtree(target, ignore_errors=False)


def default_sdkmanager_runner(
    sdkmanager: Path,
    packages: list[str],
    timeout_s: float = DEFAULT_INSTALL_TIMEOUT_S,
) -> tuple[int, str]:
    try:
        proc = subprocess.run(
            [str(sdkmanager), *packages],
            capture_output=True,
            text=True,
            check=False,
            timeout=timeout_s,
        )
    except subprocess.TimeoutExpired as exc:
        partial = "\n".join(p for p in (_decode_stream(exc.stdout), _decode_stream(exc.stderr)) if p)
        msg = f"sdkmanager timed out after {timeout_s}s"
        return 124, f"{msg}\n{partial}".strip()
    output = "\n".join(part for part in (proc.stdout.strip(), proc.stderr.strip()) if part)
    return proc.returncode, output


def ensure_packages(
    sdk_root: Path,
    ndk_version: str,
    cmake_version: str,
    attempts: int = DEFAULT_ATTEMPTS,
    backoff_s: float = DEFAULT_BACKOFF_S,
    probe=default_probe,
    install_runner=default_sdkmanager_runner,
    sleeper=time.sleep,
) -> tuple[bool, list[str]]:
    """Verify NDK and CMake, installing and retrying on missing or corrupt packages."""
    ndk_defects = verify_ndk(sdk_root, ndk_version, probe=probe)
    cmake_defects = verify_cmake(sdk_root, cmake_version, probe=probe)
    if not ndk_defects and not cmake_defects:
        print(f"Verified cached Android NDK {ndk_version} and CMake {cmake_version}.", flush=True)
        return True, []

    sdkmanager = find_sdkmanager(sdk_root)
    last_errors: list[str] = []
    for attempt in range(1, attempts + 1):
        packages: list[str] = []
        if ndk_defects:
            packages.append(f"ndk;{ndk_version}")
        if cmake_defects:
            packages.append(f"cmake;{cmake_version}")

        print(
            f"Attempt {attempt}/{attempts}: installing {', '.join(packages)} "
            f"(prior defects: {ndk_defects + cmake_defects})",
            flush=True,
        )
        purge_corrupt_state(
            sdk_root,
            purge_ndk=ndk_version if ndk_defects else None,
            purge_cmake=cmake_version if cmake_defects else None,
        )
        rc, output = install_runner(sdkmanager, packages)
        if output:
            print(output, flush=True)

        ndk_defects = verify_ndk(sdk_root, ndk_version, probe=probe)
        cmake_defects = verify_cmake(sdk_root, cmake_version, probe=probe)
        if rc == 0 and not ndk_defects and not cmake_defects:
            print(f"Installed and verified Android NDK {ndk_version} and CMake {cmake_version}.", flush=True)
            return True, []

        last_errors = []
        if rc != 0:
            last_errors.append(f"sdkmanager exited with status {rc}")
        last_errors.extend(ndk_defects)
        last_errors.extend(cmake_defects)
        print(f"Attempt {attempt}/{attempts} verification failed: {last_errors}", file=sys.stderr, flush=True)
        if attempt < attempts and backoff_s > 0:
            sleeper(backoff_s * attempt)

    return False, last_errors


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Install and verify pinned Android NDK and CMake SDK packages.")
    parser.add_argument("--sdk-root", required=True, help="Path to ANDROID_HOME")
    parser.add_argument("--ndk-version", required=True, help="Exact NDK revision (e.g. 28.2.13676358)")
    parser.add_argument("--cmake-version", required=True, help="Pinned SDK CMake version (e.g. 3.22.1)")
    parser.add_argument("--attempts", type=int, default=DEFAULT_ATTEMPTS)
    parser.add_argument("--backoff-seconds", type=float, default=DEFAULT_BACKOFF_S)
    return parser.parse_args(argv)


def main(argv: list[str]) -> int:
    opts = parse_args(argv)
    if opts.attempts < 1:
        print("::error::--attempts must be >= 1", file=sys.stderr)
        return 2
    ok, errors = ensure_packages(
        sdk_root=Path(opts.sdk_root),
        ndk_version=opts.ndk_version,
        cmake_version=opts.cmake_version,
        attempts=opts.attempts,
        backoff_s=opts.backoff_seconds,
    )
    if not ok:
        for err in errors:
            print(f"::error::Android NDK/CMake setup failed: {err}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
