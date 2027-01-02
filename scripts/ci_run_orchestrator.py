#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Runs pre-built Android instrumented tests through Android Test Orchestrator over adb.

    scripts/ci_run_orchestrator.py \
        --app-apk app/build/outputs/apk/github/debug/app-github-debug.apk \
        --test-apk app/build/outputs/apk/androidTest/github/debug/app-github-debug-androidTest.apk \
        --util-dir app/build/outputs/androidTestUtil \
        --results-dir build/androidTest-results \
        --suite-name github-shard-0 \
        --not-package com.tinkernorth.dish.screenshots \
        --num-shards 4 --shard-index 0

Preserves every invariant of AGP's `ANDROIDX_TEST_ORCHESTRATOR` + `clearPackageData=true`
without invoking Gradle, NDK, or CMake on the emulator runner:
  - Installs the app APK WITHOUT `-g` so runtime permission tests (e.g. POST_NOTIFICATIONS)
    start with a clean ungranted state.
  - Installs orchestrator and test-services APKs (`--force-queryable` on API >= 30).
  - Parses raw `am instrument -w -r` status blocks into a JUnit XML report and fails loudly
    on any assertion failure, error/crash, missing INSTRUMENTATION_CODE=-1, FAILURES!!!,
    incomplete test, or zero executed tests.
"""
import argparse
import collections
import glob
import json
import os
import shlex
import signal
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from pathlib import Path

STATUS_START = 1
STATUS_OK = 0
STATUS_ERROR = -1
STATUS_FAILURE = -2
STATUS_IGNORED = -3
STATUS_ASSUMPTION_FAILURE = -4
STATUS_INFO = 2

DEFAULT_PACKAGE = "com.tinkernorth.dish"
DEFAULT_TEST_PACKAGE = "com.tinkernorth.dish.test"
DEFAULT_RUNNER = "com.tinkernorth.dish.integration.DishHermeticTestRunner"
ORCHESTRATOR_COMPONENT = "androidx.test.orchestrator/androidx.test.orchestrator.AndroidTestOrchestrator"
SHELL_MAIN = "androidx.test.services.shellexecutor.ShellMain"

DEFAULT_LOGCAT_MAX_BYTES = 16 * 1024 * 1024
DEFAULT_CRASH_LOG_MAX_BYTES = 2 * 1024 * 1024
DEFAULT_SCREENSHOT_MAX_BYTES = 8 * 1024 * 1024
DEFAULT_MEDIA_MAX_BYTES = 32 * 1024 * 1024
DEFAULT_ADB_TIMEOUT_S = 30
DEFAULT_ADB_INSTALL_TIMEOUT_S = 180
PNG_MAGIC = b"\x89PNG\r\n\x1a\n"
MEDIA_EXTENSIONS = (".png", ".jpg", ".jpeg", ".webp", ".mp4", ".webm")
DEVICE_MEDIA_DIRS = ("/sdcard/Pictures", "/sdcard/Movies")


@dataclass
class TestCaseResult:
    classname: str
    name: str
    status: str = "started"  # started | passed | failed | error | skipped
    message: str = ""
    duration_s: float = 0.0
    started_at: float = 0.0


@dataclass
class InstrumentationSummary:
    tests: list[TestCaseResult] = field(default_factory=list)
    instrumentation_code: int | None = None
    instrumentation_failed: list[str] = field(default_factory=list)
    result_fields: dict[str, str] = field(default_factory=dict)

    @property
    def passed(self) -> int:
        return sum(1 for t in self.tests if t.status == "passed")

    @property
    def failed(self) -> int:
        return sum(1 for t in self.tests if t.status == "failed")

    @property
    def errors(self) -> int:
        return sum(1 for t in self.tests if t.status == "error")

    @property
    def skipped(self) -> int:
        return sum(1 for t in self.tests if t.status == "skipped")

    @property
    def incomplete(self) -> int:
        return sum(1 for t in self.tests if t.status == "started")

    def failure_reasons(
        self,
        expected_tests: set[tuple[str, str]] | None = None,
        min_executed: int = 1,
        fail_on_skipped: bool = False,
        required_passed_classes: list[str] | None = None,
    ) -> list[str]:
        reasons = []
        if self.instrumentation_failed:
            reasons.append(f"INSTRUMENTATION_FAILED: {'; '.join(self.instrumentation_failed)}")
        if self.instrumentation_code is None:
            reasons.append("missing final INSTRUMENTATION_CODE (runner or adb terminated prematurely)")
        elif self.instrumentation_code != -1:
            reasons.append(f"unexpected INSTRUMENTATION_CODE: {self.instrumentation_code} (expected -1)")
        stream = self.result_fields.get("stream", "")
        if "FAILURES!!!" in stream:
            reasons.append("INSTRUMENTATION_RESULT reported FAILURES!!!")
        short_msg = self.result_fields.get("shortMsg", "")
        if short_msg:
            reasons.append(f"INSTRUMENTATION_RESULT shortMsg={short_msg}")
        if self.failed > 0:
            reasons.append(f"{self.failed} test failure(s)")
        if self.errors > 0:
            reasons.append(f"{self.errors} test error(s)")
        if self.incomplete > 0:
            names = [f"{t.classname}#{t.name}" for t in self.tests if t.status == "started"]
            reasons.append(f"{self.incomplete} incomplete test(s) (process crashed or hung): {', '.join(names)}")
        if not self.tests:
            reasons.append("zero tests were executed")
        elif len(self.tests) < min_executed:
            reasons.append(f"executed {len(self.tests)} test(s), fewer than required minimum {min_executed}")
        elif self.passed == 0 and self.failed == 0 and self.errors == 0:
            reasons.append("zero tests passed (every executed test was skipped)")
        if expected_tests is not None:
            if not expected_tests:
                reasons.append("test discovery enumerated zero expected tests")
            else:
                executed = {(t.classname, t.name) for t in self.tests}
                missing = sorted(expected_tests - executed)
                if missing:
                    preview = ", ".join(f"{c}#{m}" for c, m in missing[:10])
                    extra = f" (+{len(missing) - 10} more)" if len(missing) > 10 else ""
                    reasons.append(
                        f"{len(missing)} of {len(expected_tests)} expected test(s) never executed: {preview}{extra}"
                    )
        if fail_on_skipped and self.skipped > 0:
            skipped_names = [f"{t.classname}#{t.name}" for t in self.tests if t.status == "skipped"]
            reasons.append(f"{self.skipped} test(s) skipped under --fail-on-skipped: {', '.join(skipped_names)}")
        if required_passed_classes:
            passed_classes = {t.classname for t in self.tests if t.status == "passed"}
            missing_classes = [cls for cls in required_passed_classes if cls not in passed_classes]
            if missing_classes:
                reasons.append(f"required test class(es) had zero passing tests: {', '.join(missing_classes)}")
        return reasons


class InstrumentationParser:
    """Streaming parser for `am instrument -w -r` output."""

    def __init__(self, clock=time.monotonic, on_case_finished=None):
        self._clock = clock
        self._on_case_finished = on_case_finished
        self.summary = InstrumentationSummary()
        self._current_block: dict[str, str] = {}
        self._current_section: str | None = None  # "status" | "result"
        self._current_key: str | None = None
        self._by_id: dict[tuple[str, str], TestCaseResult] = {}

    def feed_line(self, raw_line: str):
        line = raw_line.rstrip("\r\n")
        if line.startswith("INSTRUMENTATION_STATUS: "):
            self._current_section = "status"
            self._store_kv(self._current_block, line[len("INSTRUMENTATION_STATUS: "):])
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code_str = line[len("INSTRUMENTATION_STATUS_CODE: "):].strip()
            try:
                code = int(code_str)
            except ValueError:
                code = STATUS_ERROR
            self._finalize_status_block(code)
            self._current_block = {}
            self._current_section = None
            self._current_key = None
        elif line.startswith("INSTRUMENTATION_RESULT: "):
            self._current_section = "result"
            self._store_kv(self.summary.result_fields, line[len("INSTRUMENTATION_RESULT: "):])
        elif line.startswith("INSTRUMENTATION_CODE: "):
            code_str = line[len("INSTRUMENTATION_CODE: "):].strip()
            try:
                self.summary.instrumentation_code = int(code_str)
            except ValueError:
                self.summary.instrumentation_code = 0
            self._current_section = None
            self._current_key = None
        elif line.startswith("INSTRUMENTATION_FAILED:"):
            self.summary.instrumentation_failed.append(line[len("INSTRUMENTATION_FAILED:"):].strip())
            self._current_section = None
            self._current_key = None
        elif self._current_section and self._current_key:
            target = self._current_block if self._current_section == "status" else self.summary.result_fields
            target[self._current_key] = f"{target[self._current_key]}\n{line}"

    def _store_kv(self, target: dict[str, str], payload: str):
        if "=" in payload:
            key, value = payload.split("=", 1)
            key = key.strip()
            target[key] = value
            self._current_key = key
        elif self._current_key:
            target[self._current_key] = f"{target[self._current_key]}\n{payload}"

    def _finalize_status_block(self, code: int):
        if code == STATUS_INFO:
            return
        classname = self._current_block.get("class", "").strip()
        testname = self._current_block.get("test", "").strip()
        if not classname or not testname:
            if code in (STATUS_ERROR, STATUS_FAILURE):
                detail = self._current_block.get("stack") or self._current_block.get("stream") or "unnamed error"
                self.summary.instrumentation_failed.append(detail.strip())
            return

        key = (classname, testname)
        now = self._clock()
        case = self._by_id.get(key)
        if case is None:
            case = TestCaseResult(classname=classname, name=testname, started_at=now)
            self._by_id[key] = case
            self.summary.tests.append(case)

        if code == STATUS_START:
            case.started_at = now
            return

        case.duration_s = max(0.0, now - case.started_at)
        stack = (self._current_block.get("stack") or "").strip()
        # Never let a subsequent OK overwrite a recorded failure/error for the same test.
        if code == STATUS_OK:
            if case.status == "started":
                case.status = "passed"
        elif code == STATUS_FAILURE:
            case.status = "failed"
            case.message = stack or case.message or "Test failed"
        elif code == STATUS_ERROR:
            case.status = "error"
            case.message = stack or case.message or "Test error"
        elif code in (STATUS_IGNORED, STATUS_ASSUMPTION_FAILURE):
            if case.status == "started":
                case.status = "skipped"
                case.message = stack or ("Ignored" if code == STATUS_IGNORED else "Assumption failed")
        else:
            case.status = "error"
            case.message = f"Unexpected instrumentation status code {code}: {stack}".strip()

        if self._on_case_finished is not None:
            self._on_case_finished(case)


def write_junit_xml(summary: InstrumentationSummary, suite_name: str, output_path: Path):
    """Write a standard JUnit XML report for all observed test cases."""
    output_path.parent.mkdir(parents=True, exist_ok=True)
    suite = ET.Element(
        "testsuite",
        {
            "name": suite_name,
            "tests": str(len(summary.tests)),
            "failures": str(summary.failed),
            "errors": str(summary.errors + summary.incomplete),
            "skipped": str(summary.skipped),
            "time": f"{sum(t.duration_s for t in summary.tests):.3f}",
        },
    )
    for case in summary.tests:
        tc = ET.SubElement(
            suite,
            "testcase",
            {
                "classname": case.classname,
                "name": case.name,
                "time": f"{case.duration_s:.3f}",
            },
        )
        if case.status == "failed":
            first_line = case.message.splitlines()[0] if case.message else "Assertion failed"
            el = ET.SubElement(tc, "failure", {"message": first_line})
            el.text = case.message
        elif case.status == "error":
            first_line = case.message.splitlines()[0] if case.message else "Test error"
            el = ET.SubElement(tc, "error", {"message": first_line})
            el.text = case.message
        elif case.status == "started":
            el = ET.SubElement(tc, "error", {"message": "Test did not complete (process crashed or hung)"})
            el.text = "Test started (INSTRUMENTATION_STATUS_CODE=1) without a completion status."
        elif case.status == "skipped":
            ET.SubElement(tc, "skipped", {"message": case.message.splitlines()[0] if case.message else "Skipped"})

    tree = ET.ElementTree(suite)
    ET.indent(tree, space="  ")
    tree.write(output_path, encoding="utf-8", xml_declaration=True)


def run_adb(
    args: list[str],
    capture: bool = False,
    timeout: int | float = DEFAULT_ADB_TIMEOUT_S,
) -> subprocess.CompletedProcess:
    cmd = ["adb", *args]
    return subprocess.run(cmd, check=True, capture_output=capture, text=True, timeout=timeout)


def device_sdk_level() -> int:
    out = run_adb(["shell", "getprop", "ro.build.version.sdk"], capture=True).stdout.strip()
    return int(out)


def install_apks(
    app_apk: str,
    test_apk: str,
    util_dir: str,
    skip_app_install: bool,
    install_timeout: int | float = DEFAULT_ADB_INSTALL_TIMEOUT_S,
):
    sdk = device_sdk_level()
    print(f"Target emulator SDK: API {sdk}", flush=True)
    if not skip_app_install:
        # Deliberately omit `-g` so permission-offer tests start without pre-granted runtime permissions.
        print(f"Installing {os.path.basename(app_apk)}...", flush=True)
        run_adb(["install", "-r", "-t", app_apk], timeout=install_timeout)
    print(f"Installing {os.path.basename(test_apk)}...", flush=True)
    run_adb(["install", "-r", "-t", test_apk], timeout=install_timeout)

    util_apks = sorted(glob.glob(os.path.join(util_dir, "*.apk")))
    has_orchestrator = any("orchestrator" in os.path.basename(p) for p in util_apks)
    has_services = any("test-services" in os.path.basename(p) for p in util_apks)
    if not (has_orchestrator and has_services):
        raise RuntimeError(f"Expected orchestrator and test-services APKs in {util_dir}, found: {util_apks}")

    install_flags = ["install", "-r", "-t"]
    if sdk >= 30:
        install_flags.append("--force-queryable")
    for apk in util_apks:
        print(f"Installing {os.path.basename(apk)}...", flush=True)
        run_adb([*install_flags, apk], timeout=install_timeout)


def build_discovery_command(
    test_package: str,
    runner: str,
    not_package: str | None,
    test_class: str | None,
    num_shards: int | None,
    shard_index: int | None,
) -> str:
    """Build an `am instrument -e log true` command that lists every matching test without running it."""
    args = ["am", "instrument", "-w", "-r", "-e", "log", "true"]
    if not_package:
        args.extend(["-e", "notPackage", not_package])
    if test_class:
        args.extend(["-e", "class", test_class])
    if num_shards is not None:
        args.extend(["-e", "numShards", str(num_shards)])
    if shard_index is not None:
        args.extend(["-e", "shardIndex", str(shard_index)])
    args.append(f"{test_package}/{runner}")
    return " ".join(shlex.quote(a) for a in args)


def discover_expected_tests(
    test_package: str,
    runner: str,
    not_package: str | None,
    test_class: str | None,
    num_shards: int | None,
    shard_index: int | None,
    run_cmd=subprocess.run,
) -> set[tuple[str, str]]:
    """Enumerate all expected `(classname, testname)` pairs matching the suite filter on-device."""
    remote_cmd = build_discovery_command(
        test_package=test_package,
        runner=runner,
        not_package=not_package,
        test_class=test_class,
        num_shards=num_shards,
        shard_index=shard_index,
    )
    proc = run_cmd(
        ["adb", "shell", remote_cmd],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
        timeout=120,
    )
    parser = InstrumentationParser()
    for line in (proc.stdout or "").splitlines():
        parser.feed_line(line)
    summary = parser.summary
    if proc.returncode != 0:
        raise RuntimeError(f"test discovery failed (adb rc={proc.returncode}): {(proc.stderr or proc.stdout or '').strip()}")
    if summary.instrumentation_failed:
        raise RuntimeError(f"test discovery failed: {'; '.join(summary.instrumentation_failed)}")
    if summary.instrumentation_code != -1:
        raise RuntimeError(
            f"test discovery terminated with INSTRUMENTATION_CODE={summary.instrumentation_code} (expected -1)"
        )
    expected = {(t.classname, t.name) for t in summary.tests}
    if not expected:
        raise RuntimeError("test discovery found zero matching tests for the configured filter/shard")
    return expected


def write_suite_summary_json(
    output_path: Path,
    suite_name: str,
    summary: InstrumentationSummary,
    expected_tests: set[tuple[str, str]] | None,
    num_shards: int | None,
    shard_index: int | None,
    reasons: list[str],
):
    """Write a machine-readable JSON summary so aggregate CI gates can verify every shard ran."""
    output_path.parent.mkdir(parents=True, exist_ok=True)
    payload = {
        "suite_name": suite_name,
        "num_shards": num_shards,
        "shard_index": shard_index,
        "expected_count": len(expected_tests) if expected_tests is not None else None,
        "executed_count": len(summary.tests),
        "passed": summary.passed,
        "failed": summary.failed,
        "errors": summary.errors,
        "skipped": summary.skipped,
        "incomplete": summary.incomplete,
        "expected_tests": sorted(f"{c}#{m}" for c, m in expected_tests) if expected_tests is not None else [],
        "executed_tests": sorted(f"{t.classname}#{t.name}" for t in summary.tests),
        "passed_tests": sorted(f"{t.classname}#{t.name}" for t in summary.tests if t.status == "passed"),
        "skipped_tests": sorted(f"{t.classname}#{t.name}" for t in summary.tests if t.status == "skipped"),
        "failure_reasons": list(reasons),
    }
    output_path.write_text(json.dumps(payload, indent=2, sort_keys=True) + "\n", encoding="utf-8")


def verify_shard_summaries(
    results_dir: Path,
    suite_prefix: str,
    num_shards: int,
    required_suites: list[str] | None = None,
) -> tuple[list[str], dict[str, int]]:
    """Verify every shard summary exists, passed cleanly, ran every expected test, and did not overlap."""
    errors: list[str] = []
    seen_tests: dict[str, str] = {}
    totals = {"expected": 0, "executed": 0, "passed": 0, "skipped": 0}

    for idx in range(num_shards):
        suite_name = f"{suite_prefix}-{idx}"
        path = results_dir / f"SUMMARY-{suite_name}.json"
        if not path.is_file():
            errors.append(f"missing shard summary: {path.name}")
            continue
        data = json.loads(path.read_text(encoding="utf-8"))
        _check_single_summary(data, suite_name, expected_shards=num_shards, expected_index=idx, errors=errors)
        totals["expected"] += int(data.get("expected_count") or 0)
        totals["executed"] += int(data.get("executed_count") or 0)
        totals["passed"] += int(data.get("passed") or 0)
        totals["skipped"] += int(data.get("skipped") or 0)
        for test_id in data.get("executed_tests", []):
            prior = seen_tests.get(test_id)
            if prior is not None:
                errors.append(f"duplicate test across shards ({prior} and {suite_name}): {test_id}")
            else:
                seen_tests[test_id] = suite_name

    for suite_name in required_suites or []:
        path = results_dir / f"SUMMARY-{suite_name}.json"
        if not path.is_file():
            errors.append(f"missing required suite summary: {path.name}")
            continue
        data = json.loads(path.read_text(encoding="utf-8"))
        _check_single_summary(data, suite_name, expected_shards=None, expected_index=None, errors=errors)

    if totals["expected"] <= 0:
        errors.append(f"aggregate expected test count for {suite_prefix} is {totals['expected']} (must be > 0)")
    if totals["passed"] <= 0:
        errors.append(f"aggregate passed test count for {suite_prefix} is {totals['passed']} (must be > 0)")
    return errors, totals


def _check_single_summary(
    data: dict,
    suite_name: str,
    expected_shards: int | None,
    expected_index: int | None,
    errors: list[str],
):
    if data.get("suite_name") != suite_name:
        errors.append(f"{suite_name}: summary suite_name mismatch ({data.get('suite_name')!r})")
    if expected_shards is not None and data.get("num_shards") != expected_shards:
        errors.append(f"{suite_name}: expected num_shards={expected_shards}, got {data.get('num_shards')!r}")
    if expected_index is not None and data.get("shard_index") != expected_index:
        errors.append(f"{suite_name}: expected shard_index={expected_index}, got {data.get('shard_index')!r}")
    if data.get("failure_reasons"):
        errors.append(f"{suite_name}: recorded failure_reasons={data['failure_reasons']}")
    expected_count = data.get("expected_count")
    executed_count = int(data.get("executed_count") or 0)
    passed = int(data.get("passed") or 0)
    if not isinstance(expected_count, int) or expected_count <= 0:
        errors.append(f"{suite_name}: expected_count must be > 0, got {expected_count!r}")
    elif executed_count < expected_count:
        errors.append(f"{suite_name}: executed {executed_count} < expected {expected_count}")
    if passed <= 0:
        errors.append(f"{suite_name}: zero passing tests")
    if int(data.get("failed") or 0) > 0 or int(data.get("errors") or 0) > 0 or int(data.get("incomplete") or 0) > 0:
        errors.append(
            f"{suite_name}: non-zero failures/errors/incomplete "
            f"(failed={data.get('failed')}, errors={data.get('errors')}, incomplete={data.get('incomplete')})"
        )
    expected_set = set(data.get("expected_tests", []))
    executed_set = set(data.get("executed_tests", []))
    missing = sorted(expected_set - executed_set)
    if missing:
        errors.append(f"{suite_name}: {len(missing)} expected test(s) missing from executed_tests: {', '.join(missing[:5])}")


def build_remote_instrument_command(
    services_classpath: str,
    test_package: str,
    runner: str,
    not_package: str | None,
    test_class: str | None,
    num_shards: int | None,
    shard_index: int | None,
) -> str:
    args = [
        "app_process",
        "/",
        SHELL_MAIN,
        "am",
        "instrument",
        "-w",
        "-r",
        "-e",
        "targetInstrumentation",
        f"{test_package}/{runner}",
        "-e",
        "clearPackageData",
        "true",
    ]
    if not_package:
        args.extend(["-e", "notPackage", not_package])
    if test_class:
        args.extend(["-e", "class", test_class])
    if num_shards is not None:
        args.extend(["-e", "numShards", str(num_shards)])
    if shard_index is not None:
        args.extend(["-e", "shardIndex", str(shard_index)])
    args.append(ORCHESTRATOR_COMPONENT)
    quoted_cp = shlex.quote(services_classpath)
    return f"CLASSPATH={quoted_cp} " + " ".join(shlex.quote(a) for a in args)


def resolve_services_classpath() -> str:
    out = run_adb(["shell", "pm", "path", "androidx.test.services"], capture=True).stdout
    paths = [line.strip().removeprefix("package:") for line in out.splitlines() if line.strip().startswith("package:")]
    if not paths:
        raise RuntimeError(f"androidx.test.services is not installed on emulator (pm path returned: {out!r})")
    return ":".join(paths)


class BoundedLogBuffer:
    """In-memory byte-bounded log buffer that preserves both the run head and failure tail.

    When total bytes stay within `max_bytes`, the complete log is emitted verbatim.
    When exceeded, the first `head_bytes` and the most recent `tail_bytes` are kept with
    an explicit truncation banner so boot/install errors and failure stacks both survive
    within CI artifact bounds.
    """

    def __init__(self, max_bytes: int = DEFAULT_LOGCAT_MAX_BYTES):
        if max_bytes < 256:
            raise ValueError(f"max_bytes must be >= 256, got {max_bytes}")
        self.max_bytes = max_bytes
        self.head_budget = max(64, max_bytes // 8)
        self.tail_budget = max(64, max_bytes - self.head_budget - 192)
        self._head: list[bytes] = []
        self._head_size = 0
        self._tail: collections.deque[bytes] = collections.deque()
        self._tail_size = 0
        self.total_bytes = 0
        self.truncated = False
        self._lock = threading.Lock()

    def append(self, chunk: bytes):
        if not chunk:
            return
        with self._lock:
            self.total_bytes += len(chunk)
            if not self.truncated and self._head_size + self._tail_size + len(chunk) <= self.max_bytes:
                if self._head_size < self.head_budget:
                    take = min(len(chunk), self.head_budget - self._head_size)
                    self._head.append(chunk[:take])
                    self._head_size += take
                    rest = chunk[take:]
                    if rest:
                        self._tail.append(rest)
                        self._tail_size += len(rest)
                else:
                    self._tail.append(chunk)
                    self._tail_size += len(chunk)
                return

            self.truncated = True
            if len(chunk) >= self.tail_budget:
                self._tail.clear()
                trimmed = chunk[-self.tail_budget:]
                self._tail.append(trimmed)
                self._tail_size = len(trimmed)
                return
            self._tail.append(chunk)
            self._tail_size += len(chunk)
            while self._tail_size > self.tail_budget and self._tail:
                dropped = self._tail.popleft()
                self._tail_size -= len(dropped)

    def render(self) -> bytes:
        with self._lock:
            head = b"".join(self._head)
            tail = b"".join(self._tail)
            if not self.truncated:
                return head + tail
            omitted = max(0, self.total_bytes - len(head) - len(tail))
            banner = (
                f"\n... [logcat truncated: omitted {omitted} of {self.total_bytes} bytes "
                f"to stay within {self.max_bytes}-byte limit] ...\n"
            ).encode("utf-8")
            result = head + banner + tail
            if len(result) > self.max_bytes:
                keep_tail = max(0, self.max_bytes - len(head) - len(banner))
                result = head + banner + (tail[-keep_tail:] if keep_tail else b"")
            return result


class LogcatRecorder:
    """Streams `adb logcat -v threadtime` for the duration of a device suite into a bounded buffer."""

    def __init__(self, max_bytes: int = DEFAULT_LOGCAT_MAX_BYTES, popen=subprocess.Popen):
        self.buffer = BoundedLogBuffer(max_bytes=max_bytes)
        self._popen = popen
        self._proc: subprocess.Popen | None = None
        self._thread: threading.Thread | None = None

    def start(self):
        try:
            self._proc = self._popen(
                ["adb", "logcat", "-v", "threadtime"],
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
            )
        except OSError as exc:
            self.buffer.append(f"[logcat recorder failed to start: {exc}]\n".encode("utf-8"))
            return
        self._thread = threading.Thread(target=self._pump, name="logcat-recorder", daemon=True)
        self._thread.start()

    def _pump(self):
        proc = self._proc
        if proc is None or proc.stdout is None:
            return
        try:
            while True:
                line = proc.stdout.readline()
                if not line:
                    break
                self.buffer.append(line)
        except OSError:
            pass

    def stop(self) -> bytes:
        proc = self._proc
        if proc is not None:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait(timeout=3)
            if proc.stdout is not None:
                try:
                    proc.stdout.close()
                except OSError:
                    pass
        if self._thread is not None:
            self._thread.join(timeout=3)
        return self.buffer.render()


def capture_crash_log(output_path: Path, max_bytes: int = DEFAULT_CRASH_LOG_MAX_BYTES, runner=subprocess.run) -> bool:
    """Best-effort capture of the dedicated crash logcat buffer with thread times."""
    try:
        proc = runner(
            ["adb", "logcat", "-d", "-b", "crash", "-v", "threadtime"],
            capture_output=True,
            check=False,
            timeout=15,
        )
    except (OSError, subprocess.TimeoutExpired):
        return False
    data = proc.stdout if isinstance(proc.stdout, bytes) else (proc.stdout or "").encode("utf-8", errors="replace")
    if proc.returncode != 0 or not data.strip():
        return False
    buf = BoundedLogBuffer(max_bytes=max_bytes)
    buf.append(data)
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_bytes(buf.render())
    return True


def capture_failure_screenshot(
    output_path: Path,
    max_bytes: int = DEFAULT_SCREENSHOT_MAX_BYTES,
    runner=subprocess.run,
) -> bool:
    """Best-effort PNG screenshot of the emulator screen at failure time."""
    try:
        proc = runner(["adb", "exec-out", "screencap", "-p"], capture_output=True, check=False, timeout=20)
    except (OSError, subprocess.TimeoutExpired):
        return False
    data = proc.stdout if isinstance(proc.stdout, bytes) else b""
    if proc.returncode != 0 or not data.startswith(PNG_MAGIC) or len(data) > max_bytes:
        return False
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_bytes(data)
    return True


def collect_device_media(
    output_dir: Path,
    max_total_bytes: int = DEFAULT_MEDIA_MAX_BYTES,
    runner=subprocess.run,
) -> list[Path]:
    """Best-effort pull of any screenshots or screen recordings already present on the emulator."""
    collected: list[Path] = []
    used_bytes = 0
    for remote_dir in DEVICE_MEDIA_DIRS:
        try:
            listed = runner(
                ["adb", "shell", f"find {shlex.quote(remote_dir)} -maxdepth 3 -type f 2>/dev/null || true"],
                capture_output=True,
                text=True,
                check=False,
                timeout=15,
            )
        except (OSError, subprocess.TimeoutExpired):
            continue
        if listed.returncode != 0:
            continue
        for raw_remote in sorted(line.strip() for line in listed.stdout.splitlines() if line.strip()):
            if not raw_remote.lower().endswith(MEDIA_EXTENSIONS):
                continue
            rel = raw_remote.lstrip("/").replace("/", "_")
            dest = output_dir / rel
            try:
                pulled = runner(["adb", "exec-out", f"cat {shlex.quote(raw_remote)}"], capture_output=True, check=False, timeout=20)
            except (OSError, subprocess.TimeoutExpired):
                continue
            data = pulled.stdout if isinstance(pulled.stdout, bytes) else b""
            if pulled.returncode != 0 or not data:
                continue
            if used_bytes + len(data) > max_total_bytes:
                break
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(data)
            used_bytes += len(data)
            collected.append(dest)
    return collected


def write_failure_evidence(
    results_dir: Path,
    suite_name: str,
    logcat_bytes: bytes,
    crash_log_max_bytes: int = DEFAULT_CRASH_LOG_MAX_BYTES,
    screenshot_max_bytes: int = DEFAULT_SCREENSHOT_MAX_BYTES,
    media_max_bytes: int = DEFAULT_MEDIA_MAX_BYTES,
    runner=subprocess.run,
) -> list[Path]:
    """Persist bounded failure diagnostics (threadtime logcat, crash log, screenshot, media)."""
    written: list[Path] = []
    results_dir.mkdir(parents=True, exist_ok=True)
    logcat_path = results_dir / f"{suite_name}.logcat.txt"
    logcat_path.write_bytes(logcat_bytes)
    written.append(logcat_path)

    crash_path = results_dir / f"{suite_name}.crash.log"
    if capture_crash_log(crash_path, max_bytes=crash_log_max_bytes, runner=runner):
        written.append(crash_path)

    screen_path = results_dir / f"{suite_name}.failure-screen.png"
    if capture_failure_screenshot(screen_path, max_bytes=screenshot_max_bytes, runner=runner):
        written.append(screen_path)

    media_dir = results_dir / f"evidence-{suite_name}"
    written.extend(collect_device_media(media_dir, max_total_bytes=media_max_bytes, runner=runner))
    return written


def capture_current_logcat(max_bytes: int = DEFAULT_LOGCAT_MAX_BYTES, runner=subprocess.run) -> bytes:
    """Capture the current emulator threadtime logcat buffer (bounded) for preflight failures."""
    try:
        proc = runner(
            ["adb", "logcat", "-d", "-v", "threadtime"],
            capture_output=True,
            check=False,
            timeout=20,
        )
    except (OSError, subprocess.TimeoutExpired) as exc:
        return f"[logcat dump failed: {exc}]\n".encode("utf-8")
    data = proc.stdout if isinstance(proc.stdout, bytes) else (proc.stdout or "").encode("utf-8", errors="replace")
    buf = BoundedLogBuffer(max_bytes=max_bytes)
    buf.append(data)
    return buf.render()


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Run pre-built Android tests with Android Test Orchestrator.")
    parser.add_argument("--collect-evidence-only", action="store_true")
    parser.add_argument("--verify-shards", action="store_true")
    parser.add_argument("--suite-prefix", default=None)
    parser.add_argument("--require-suite", action="append", default=[])
    parser.add_argument("--app-apk", default=None)
    parser.add_argument("--test-apk", default=None)
    parser.add_argument("--util-dir", default=None)
    parser.add_argument("--results-dir", required=True)
    parser.add_argument("--suite-name", default=None)
    parser.add_argument("--test-package", default=DEFAULT_TEST_PACKAGE)
    parser.add_argument("--runner", default=DEFAULT_RUNNER)
    parser.add_argument("--not-package", default=None)
    parser.add_argument("--class", dest="test_class", default=None)
    parser.add_argument("--num-shards", type=int, default=None)
    parser.add_argument("--shard-index", type=int, default=None)
    parser.add_argument("--skip-app-install", action="store_true")
    parser.add_argument("--min-executed", type=int, default=1)
    parser.add_argument("--fail-on-skipped", action="store_true")
    parser.add_argument("--require-passed-class", default=None)
    parser.add_argument("--logcat-max-bytes", type=int, default=DEFAULT_LOGCAT_MAX_BYTES)
    return parser.parse_args(argv)


def main(argv: list[str]) -> int:
    opts = parse_args(argv)
    results_dir = Path(opts.results_dir)
    if opts.verify_shards:
        if not opts.suite_prefix or opts.num_shards is None or opts.num_shards < 1:
            print("::error::--verify-shards requires --suite-prefix and --num-shards >= 1", file=sys.stderr)
            return 2
        errors, totals = verify_shard_summaries(
            results_dir=results_dir,
            suite_prefix=opts.suite_prefix,
            num_shards=opts.num_shards,
            required_suites=opts.require_suite,
        )
        print(
            f"Aggregate '{opts.suite_prefix}' ({opts.num_shards} shards): "
            f"expected={totals['expected']} executed={totals['executed']} "
            f"passed={totals['passed']} skipped={totals['skipped']}",
            flush=True,
        )
        if errors:
            for err in errors:
                print(f"::error::{opts.suite_prefix}: {err}", file=sys.stderr)
            return 1
        return 0

    if not opts.suite_name or not opts.suite_name.strip():
        print("::error::--suite-name is required and must be non-empty", file=sys.stderr)
        return 2

    for flag, value in (
        ("--class", opts.test_class),
        ("--not-package", opts.not_package),
        ("--require-passed-class", opts.require_passed_class),
    ):
        if value is not None and not value.strip():
            print(
                f"::error::{flag} was passed with an empty value (check shell variable scoping/quoting)",
                file=sys.stderr,
            )
            return 2

    results_dir.mkdir(parents=True, exist_ok=True)
    if opts.collect_evidence_only:
        logcat_bytes = capture_current_logcat(max_bytes=opts.logcat_max_bytes)
        evidence = write_failure_evidence(results_dir, opts.suite_name, logcat_bytes)
        print(
            f"Saved preflight failure evidence for '{opts.suite_name}': "
            + ", ".join(p.name for p in evidence),
            flush=True,
        )
        return 0

    for required_flag, value in (("--app-apk", opts.app_apk), ("--test-apk", opts.test_apk), ("--util-dir", opts.util_dir)):
        if not value:
            print(f"::error::{required_flag} is required unless --collect-evidence-only is passed", file=sys.stderr)
            return 2

    if (opts.num_shards is None) != (opts.shard_index is None):
        print("::error::--num-shards and --shard-index must be passed together", file=sys.stderr)
        return 2

    required_classes = (
        [c.strip() for c in opts.require_passed_class.split(",") if c.strip()]
        if opts.require_passed_class
        else []
    )
    if opts.require_passed_class is not None and not required_classes:
        print("::error::--require-passed-class must list at least one class name", file=sys.stderr)
        return 2
    log_path = results_dir / f"{opts.suite_name}.log"
    xml_path = results_dir / f"TEST-{opts.suite_name}.xml"
    summary_json_path = results_dir / f"SUMMARY-{opts.suite_name}.json"

    logcat = LogcatRecorder(max_bytes=opts.logcat_max_bytes)
    logcat.start()

    def log_case(case: TestCaseResult):
        tag = case.status.upper()
        print(f"[{tag}] {case.classname}#{case.name} ({case.duration_s:.2f}s)", flush=True)
        if case.status in ("failed", "error") and case.message:
            print(case.message, flush=True)

    parser = InstrumentationParser(on_case_finished=log_case)
    expected_tests: set[tuple[str, str]] | None = None
    reasons: list[str] = []
    adb_rc = 0
    active_proc: subprocess.Popen | None = None
    prev_sigterm = None
    if hasattr(signal, "SIGTERM") and threading.current_thread() is threading.main_thread():
        def _handle_sigterm(_signum, _frame):
            raise RuntimeError("terminated by SIGTERM")

        prev_sigterm = signal.signal(signal.SIGTERM, _handle_sigterm)
    try:
        install_apks(opts.app_apk, opts.test_apk, opts.util_dir, opts.skip_app_install)
        services_cp = resolve_services_classpath()
        expected_tests = discover_expected_tests(
            test_package=opts.test_package,
            runner=opts.runner,
            not_package=opts.not_package,
            test_class=opts.test_class,
            num_shards=opts.num_shards,
            shard_index=opts.shard_index,
        )
        print(
            f"Discovered {len(expected_tests)} expected test(s) for suite '{opts.suite_name}'.",
            flush=True,
        )
        remote_cmd = build_remote_instrument_command(
            services_classpath=services_cp,
            test_package=opts.test_package,
            runner=opts.runner,
            not_package=opts.not_package,
            test_class=opts.test_class,
            num_shards=opts.num_shards,
            shard_index=opts.shard_index,
        )

        print(f"Running Orchestrator suite '{opts.suite_name}'...", flush=True)
        active_proc = subprocess.Popen(
            ["adb", "shell", remote_cmd],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        assert active_proc.stdout is not None
        with open(log_path, "w", encoding="utf-8") as log_file:
            for line in active_proc.stdout:
                log_file.write(line)
                parser.feed_line(line)
        adb_rc = active_proc.wait()
        active_proc = None

        summary = parser.summary
        reasons = summary.failure_reasons(
            expected_tests=expected_tests,
            min_executed=opts.min_executed,
            fail_on_skipped=opts.fail_on_skipped,
            required_passed_classes=required_classes,
        )
        if adb_rc != 0:
            reasons.insert(0, f"adb shell exited with status {adb_rc}")
    except Exception as exc:
        if active_proc is not None and active_proc.poll() is None:
            active_proc.terminate()
            try:
                active_proc.wait(timeout=3)
            except subprocess.TimeoutExpired:
                active_proc.kill()
        parser.summary.instrumentation_failed.append(str(exc))
        reasons = [f"runner setup failed: {exc}"]
    finally:
        if prev_sigterm is not None:
            signal.signal(signal.SIGTERM, prev_sigterm)
        write_junit_xml(parser.summary, opts.suite_name, xml_path)
        write_suite_summary_json(
            output_path=summary_json_path,
            suite_name=opts.suite_name,
            summary=parser.summary,
            expected_tests=expected_tests,
            num_shards=opts.num_shards,
            shard_index=opts.shard_index,
            reasons=reasons,
        )
        logcat_bytes = logcat.stop()
        if reasons:
            evidence = write_failure_evidence(results_dir, opts.suite_name, logcat_bytes)
            print(
                f"Saved failure evidence for '{opts.suite_name}': "
                + ", ".join(p.name for p in evidence),
                flush=True,
            )

    summary = parser.summary
    expected_str = str(len(expected_tests)) if expected_tests is not None else "unknown"
    print(
        f"Suite '{opts.suite_name}': expected={expected_str} total={len(summary.tests)} "
        f"passed={summary.passed} failed={summary.failed} errors={summary.errors} "
        f"skipped={summary.skipped} incomplete={summary.incomplete} "
        f"code={summary.instrumentation_code} adb_rc={adb_rc}",
        flush=True,
    )
    if reasons:
        for reason in reasons:
            print(f"::error::{opts.suite_name}: {reason}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
