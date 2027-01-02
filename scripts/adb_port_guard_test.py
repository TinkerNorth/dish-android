#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Guards against AGP's UTP worker dropping ANDROID_ADB_SERVER_PORT and hitting default port 5037.

    python3 -m unittest discover -s scripts -p 'adb_port_guard_test.py' -t scripts
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APP_GRADLE = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
BENCH_GRADLE = (ROOT / "baselineprofile/build.gradle.kts").read_text(encoding="utf-8")
CONTRIBUTING = (ROOT / "CONTRIBUTING.md").read_text(encoding="utf-8")


KOTLIN_TOKEN = re.compile(r'"(?:\\.|[^"\\])*"|/\*.*?\*/|//[^\n]*', re.DOTALL)


def strip_kotlin_comments(text: str) -> str:
    return KOTLIN_TOKEN.sub(lambda m: m.group(0) if m.group(0).startswith('"') else "", text)


def baselineprofile_adb_guard_violations(gradle_text: str) -> list[str]:
    live = strip_kotlin_comments(gradle_text)
    violations: list[str] = []
    if 'environmentVariable("ANDROID_ADB_SERVER_PORT")' not in live:
        violations.append("missing ANDROID_ADB_SERVER_PORT environmentVariable provider")
    if '!= "5037"' not in live:
        violations.append("missing default adb port 5037 comparison")
    if not re.search(r"if\s*\(\s*useConnectedDevicesForBench\s*\)\s*\{\s*refuseNonDefaultAdbPort\(", live):
        violations.append("useConnectedDevicesForBench does not call refuseNonDefaultAdbPort")
    if "throw GradleException(" not in live:
        violations.append("missing GradleException refusal")
    if not re.search(r'startsWith\("connected"\)\s*&&\s*it\.name\.endsWith\("AndroidTest"\)', live):
        violations.append("connected*AndroidTest tasks are not guarded")
    return violations


def app_adb_guard_violations(gradle_text: str) -> list[str]:
    live = strip_kotlin_comments(gradle_text)
    violations: list[str] = []
    if 'environmentVariable("ANDROID_ADB_SERVER_PORT")' not in live:
        violations.append("missing ANDROID_ADB_SERVER_PORT environmentVariable provider")
    if '!= "5037"' not in live:
        violations.append("missing default adb port 5037 comparison")
    if not re.search(r'startsWith\("connected"\)\s*&&\s*it\.name\.endsWith\("AndroidTest"\)', live):
        violations.append("connected*AndroidTest tasks are not guarded")
    return violations


class AdbPortGuardTest(unittest.TestCase):
    def test_baselineprofile_refuses_use_connected_devices_on_non_default_adb_port(self):
        self.assertEqual([], baselineprofile_adb_guard_violations(BENCH_GRADLE))

    def test_app_refuses_connected_android_test_on_non_default_adb_port(self):
        self.assertEqual([], app_adb_guard_violations(APP_GRADLE))

    def test_contributing_documents_private_adb_server_workflow(self):
        self.assertIn("ANDROID_ADB_SERVER_PORT", CONTRIBUTING)
        self.assertIn("scripts/ci_run_orchestrator.sh", CONTRIBUTING)
        self.assertIn("5037", CONTRIBUTING)

    def test_guard_catches_removed_or_commented_out_refusals(self):
        removed = BENCH_GRADLE.replace("refuseNonDefaultAdbPort(", "noop(")
        self.assertNotEqual([], baselineprofile_adb_guard_violations(removed))

        commented = BENCH_GRADLE.replace(
            'refuseNonDefaultAdbPort(nonDefaultAdbServerPort.get(), "-Pdish.useConnectedDevices=true")',
            '// refuseNonDefaultAdbPort(nonDefaultAdbServerPort.get(), "-Pdish.useConnectedDevices=true")',
        )
        self.assertNotEqual([], baselineprofile_adb_guard_violations(commented))

        app_removed = APP_GRADLE.replace('environmentVariable("ANDROID_ADB_SERVER_PORT")', 'environmentVariable("OTHER")')
        self.assertNotEqual([], app_adb_guard_violations(app_removed))


if __name__ == "__main__":
    unittest.main()
