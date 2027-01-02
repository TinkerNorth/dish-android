#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Tests for scripts/ensure_android_ndk.py and the single-owner NDK/CMake CI setup invariant.

    python3 -m unittest discover -s scripts -p 'ensure_android_ndk_test.py' -t scripts
"""
import os
import re
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import ensure_android_ndk as ndk_setup
import release_toolchain_test as rt

ROOT = Path(__file__).resolve().parent.parent
APP_GRADLE = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
ACTION_YML = (ROOT / ".github/actions/setup-android-sdk/action.yml").read_text(encoding="utf-8")
WORKFLOWS = sorted((ROOT / ".github/workflows").glob("*.yml"))

GRADLE_INVOCATION = re.compile(r"(?:\./gradlew\b|scripts/check-builds\.sh\b|scripts/check-dependency-locks\.sh\b)")
RAW_SDKMANAGER_NATIVE = re.compile(r"sdkmanager[^\n]*(?:ndk;|cmake;)")


def pinned_gradle_versions(gradle_text: str) -> tuple[str, str]:
    ndk = re.search(r'ndkVersion\s*=\s*"([^"]+)"', gradle_text)
    cmake = re.search(r'externalNativeBuild\s*\{.*?cmake\s*\{.*?version\s*=\s*"([^"]+)"', gradle_text, re.DOTALL)
    assert ndk is not None and cmake is not None
    return ndk.group(1), cmake.group(1)


def jobs_missing_ndk_setup(workflow_text: str) -> list[str]:
    """Return job names that run Gradle (configuring :app) without setup-android-sdk + with-ndk: true."""
    bad = []
    for name, text in rt.jobs(workflow_text):
        live = re.sub(r"^ *#.*\n", "", text, flags=re.MULTILINE)
        if not GRADLE_INVOCATION.search(live):
            continue
        setup_steps = [s for s in rt.live_steps(text) if "uses: ./.github/actions/setup-android-sdk" in s]
        if not setup_steps:
            bad.append(f"{name}: missing ./.github/actions/setup-android-sdk")
            continue
        has_ndk = any(re.search(r'(?m)^\s+with-ndk:\s*"?true"?\s*$', step) for step in setup_steps)
        has_gradle = any(re.search(r'(?m)^\s+with-gradle:\s*"?true"?\s*$', step) for step in setup_steps)
        if not has_ndk:
            bad.append(f"{name}: setup-android-sdk does not set with-ndk: \"true\"")
        if not has_gradle:
            bad.append(f"{name}: setup-android-sdk does not set with-gradle: \"true\"")
    return bad


def write_executable(path: Path, body: str = "#!/bin/sh\nexit 0\n"):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(body, encoding="utf-8")
    if os.name != "nt":
        path.chmod(path.stat().st_mode | stat.S_IXUSR)


def populate_valid_ndk(sdk_root: Path, version: str):
    ndk_dir = sdk_root / "ndk" / version
    (ndk_dir / "build" / "cmake").mkdir(parents=True, exist_ok=True)
    (ndk_dir / "source.properties").write_text(f"Pkg.Desc = Android NDK\nPkg.Revision = {version}\n", encoding="utf-8")
    (ndk_dir / "package.xml").write_text("<ns2:repository xmlns:ns2='http://schemas.android.com/repository/android/common/02'/>", encoding="utf-8")
    (ndk_dir / "build" / "cmake" / "android.toolchain.cmake").write_text("# toolchain\n", encoding="utf-8")
    clang_name = "clang.exe" if os.name == "nt" else "clang"
    write_executable(ndk_dir / "toolchains" / "llvm" / "prebuilt" / "linux-x86_64" / "bin" / clang_name)


def populate_valid_cmake(sdk_root: Path, version: str):
    cmake_dir = sdk_root / "cmake" / version
    (cmake_dir / "bin").mkdir(parents=True, exist_ok=True)
    (cmake_dir / "source.properties").write_text(f"Pkg.Desc = CMake\nPkg.Revision = {version}\n", encoding="utf-8")
    (cmake_dir / "package.xml").write_text("<ns2:repository xmlns:ns2='http://schemas.android.com/repository/android/common/02'/>", encoding="utf-8")
    ext = ".exe" if os.name == "nt" else ""
    write_executable(cmake_dir / "bin" / f"cmake{ext}")
    write_executable(cmake_dir / "bin" / f"ninja{ext}")


def populate_sdkmanager(sdk_root: Path):
    name = "sdkmanager.bat" if os.name == "nt" else "sdkmanager"
    write_executable(sdk_root / "cmdline-tools" / "latest" / "bin" / name)


def healthy_probe(cmd: list[str]) -> tuple[int, str]:
    name = Path(cmd[0]).stem
    if name == "cmake":
        return 0, "cmake version 3.22.1-g37088a8"
    return 0, "Android clang version 19.0.0"


class EnsureAndroidNdkVerificationTest(unittest.TestCase):
    NDK = "28.2.13676358"
    CMAKE = "3.22.1"

    def test_valid_cache_hit_verifies_without_running_sdkmanager(self):
        with tempfile.TemporaryDirectory() as tmp:
            sdk = Path(tmp)
            populate_valid_ndk(sdk, self.NDK)
            populate_valid_cmake(sdk, self.CMAKE)
            calls = []
            ok, errors = ndk_setup.ensure_packages(
                sdk,
                self.NDK,
                self.CMAKE,
                probe=healthy_probe,
                install_runner=lambda mgr, pkgs: (calls.append(pkgs) or (0, "")),
                sleeper=lambda _: None,
            )
            self.assertTrue(ok, errors)
            self.assertEqual([], errors)
            self.assertEqual([], calls)

    def test_corrupt_cached_ndk_is_purged_and_reinstalled_on_retry(self):
        with tempfile.TemporaryDirectory() as tmp:
            sdk = Path(tmp)
            populate_sdkmanager(sdk)
            populate_valid_cmake(sdk, self.CMAKE)
            # Corrupt NDK: directory exists (passes naive `[ -d ]`) with truncated XML and no clang.
            bad_ndk = sdk / "ndk" / self.NDK
            bad_ndk.mkdir(parents=True)
            (bad_ndk / "package.xml").write_text("<truncated", encoding="utf-8")
            (sdk / ".temp").mkdir(parents=True)
            (sdk / ".temp" / "corrupt.zip").write_text("not a zip", encoding="utf-8")

            attempts = []

            def flaky_sdkmanager(_mgr, pkgs):
                attempts.append(list(pkgs))
                # Verify corrupt residue was purged before sdkmanager ran.
                self.assertFalse((sdk / ".temp").exists())
                self.assertFalse(bad_ndk.exists())
                if len(attempts) == 1:
                    # Simulate Gradle/sdkmanager partial corrupt extract on attempt 1.
                    bad_ndk.mkdir(parents=True)
                    (bad_ndk / "source.properties").write_text(f"Pkg.Revision = {self.NDK}\n", encoding="utf-8")
                    return 1, "Archive is not a ZIP archive"
                populate_valid_ndk(sdk, self.NDK)
                return 0, "done"

            slept = []
            ok, errors = ndk_setup.ensure_packages(
                sdk,
                self.NDK,
                self.CMAKE,
                attempts=3,
                backoff_s=2.0,
                probe=healthy_probe,
                install_runner=flaky_sdkmanager,
                sleeper=slept.append,
            )
            self.assertTrue(ok, errors)
            self.assertEqual([[f"ndk;{self.NDK}"], [f"ndk;{self.NDK}"]], attempts)
            self.assertEqual([2.0], slept)

    def test_persistent_corrupt_download_fails_fast_with_clear_diagnostics(self):
        with tempfile.TemporaryDirectory() as tmp:
            sdk = Path(tmp)
            populate_sdkmanager(sdk)
            populate_valid_cmake(sdk, self.CMAKE)

            ok, errors = ndk_setup.ensure_packages(
                sdk,
                self.NDK,
                self.CMAKE,
                attempts=2,
                backoff_s=0.0,
                probe=healthy_probe,
                install_runner=lambda _mgr, _pkgs: (1, "Archive is not a ZIP archive"),
                sleeper=lambda _: None,
            )
            self.assertFalse(ok)
            self.assertTrue(any("sdkmanager exited with status 1" in e for e in errors), errors)
            self.assertTrue(any("NDK directory missing" in e for e in errors), errors)

    def test_verify_catches_revision_mismatch_and_broken_binaries(self):
        with tempfile.TemporaryDirectory() as tmp:
            sdk = Path(tmp)
            populate_valid_ndk(sdk, self.NDK)
            populate_valid_cmake(sdk, self.CMAKE)
            (sdk / "ndk" / self.NDK / "source.properties").write_text("Pkg.Revision = 27.0.0\n", encoding="utf-8")
            defects = ndk_setup.verify_ndk(sdk, self.NDK, probe=lambda _: (1, "exec format error"))
            self.assertTrue(any("Pkg.Revision mismatch" in d for d in defects), defects)
            self.assertTrue(any("clang --version failed" in d for d in defects), defects)

            cmake_defects = ndk_setup.verify_cmake(sdk, self.CMAKE, probe=lambda _: (0, "cmake version 3.18.1"))
            self.assertTrue(any("CMake --version check failed" in d for d in cmake_defects), cmake_defects)

    def test_default_sdkmanager_runner_passes_bounded_timeout_and_converts_timeout_to_retryable_rc(self):
        with mock.patch.object(
            ndk_setup.subprocess,
            "run",
            side_effect=subprocess.TimeoutExpired(cmd=["sdkmanager"], timeout=300, output=b"downloading...", stderr=b""),
        ) as run_mock:
            rc, output = ndk_setup.default_sdkmanager_runner(Path("/fake/sdkmanager"), [f"ndk;{self.NDK}"])
        self.assertEqual(124, rc)
        self.assertIn("timed out after 300s", output)
        self.assertIn("downloading...", output)
        self.assertEqual(ndk_setup.DEFAULT_INSTALL_TIMEOUT_S, run_mock.call_args.kwargs["timeout"])


class SingleVerifiedNdkSetupInvariantTest(unittest.TestCase):
    def test_every_workflow_job_that_runs_gradle_uses_setup_android_sdk_with_ndk(self):
        all_bad = {}
        for path in WORKFLOWS:
            bad = jobs_missing_ndk_setup(path.read_text(encoding="utf-8"))
            if bad:
                all_bad[path.name] = bad
        self.assertEqual({}, all_bad)

    def test_no_workflow_invokes_sdkmanager_directly_for_ndk_or_cmake(self):
        offenders = []
        for path in WORKFLOWS:
            live = re.sub(r"^ *#.*\n", "", path.read_text(encoding="utf-8"), flags=re.MULTILINE)
            if RAW_SDKMANAGER_NATIVE.search(live):
                offenders.append(path.name)
        self.assertEqual([], offenders)

    def test_setup_action_pins_gradle_ndk_and_cmake_versions_and_verifies_via_script(self):
        ndk_ver, cmake_ver = pinned_gradle_versions(APP_GRADLE)
        self.assertIn(f"ndk/{ndk_ver}", ACTION_YML)
        self.assertIn(f"cmake/{cmake_ver}", ACTION_YML)
        self.assertIn("scripts/ensure_android_ndk.py", ACTION_YML)
        self.assertIn(f"--ndk-version {ndk_ver}", ACTION_YML)
        self.assertIn(f"--cmake-version {cmake_ver}", ACTION_YML)

    def test_guard_catches_gradle_job_with_ndk_disabled_or_missing_setup(self):
        ci = (ROOT / ".github/workflows/android-ci.yml").read_text(encoding="utf-8")
        lint_job = rt.job(ci, "lint")
        broken_ci = ci.replace(lint_job, lint_job.replace('with-ndk: "true"', 'with-ndk: "false"', 1), 1)
        self.assertIn('lint: setup-android-sdk does not set with-ndk: "true"', jobs_missing_ndk_setup(broken_ci))

        missing_setup = (
            "name: Test\n"
            "\n"
            "jobs:\n"
            "  ad-hoc:\n"
            "    runs-on: ubuntu-24.04\n"
            "    steps:\n"
            "      - name: Run lint\n"
            "        run: ./gradlew :app:lintGithubDebug\n"
        )
        self.assertEqual(["ad-hoc: missing ./.github/actions/setup-android-sdk"], jobs_missing_ndk_setup(missing_setup))


if __name__ == "__main__":
    unittest.main()
