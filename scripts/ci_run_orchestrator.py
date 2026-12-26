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
import glob
import os
import shlex
import subprocess
import sys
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
DEFAULT_RUNNER = "androidx.test.runner.AndroidJUnitRunner"
ORCHESTRATOR_COMPONENT = "androidx.test.orchestrator/androidx.test.orchestrator.AndroidTestOrchestrator"
SHELL_MAIN = "androidx.test.services.shellexecutor.ShellMain"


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

    def failure_reasons(self) -> list[str]:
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
        elif self.passed == 0 and self.failed == 0 and self.errors == 0:
            reasons.append("zero tests passed (every executed test was skipped)")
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


def run_adb(args: list[str], capture: bool = False) -> subprocess.CompletedProcess:
    cmd = ["adb", *args]
    return subprocess.run(cmd, check=True, capture_output=capture, text=True)


def device_sdk_level() -> int:
    out = run_adb(["shell", "getprop", "ro.build.version.sdk"], capture=True).stdout.strip()
    return int(out)


def install_apks(app_apk: str, test_apk: str, util_dir: str, skip_app_install: bool):
    sdk = device_sdk_level()
    print(f"Target emulator SDK: API {sdk}", flush=True)
    if not skip_app_install:
        # Deliberately omit `-g` so permission-offer tests start without pre-granted runtime permissions.
        run_adb(["install", "-r", "-t", app_apk])
    run_adb(["install", "-r", "-t", test_apk])

    util_apks = sorted(glob.glob(os.path.join(util_dir, "*.apk")))
    has_orchestrator = any("orchestrator" in os.path.basename(p) for p in util_apks)
    has_services = any("test-services" in os.path.basename(p) for p in util_apks)
    if not (has_orchestrator and has_services):
        raise RuntimeError(f"Expected orchestrator and test-services APKs in {util_dir}, found: {util_apks}")

    install_flags = ["install", "-r", "-t"]
    if sdk >= 30:
        install_flags.append("--force-queryable")
    for apk in util_apks:
        run_adb([*install_flags, apk])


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


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Run pre-built Android tests with Android Test Orchestrator.")
    parser.add_argument("--app-apk", required=True)
    parser.add_argument("--test-apk", required=True)
    parser.add_argument("--util-dir", required=True)
    parser.add_argument("--results-dir", required=True)
    parser.add_argument("--suite-name", required=True)
    parser.add_argument("--test-package", default=DEFAULT_TEST_PACKAGE)
    parser.add_argument("--runner", default=DEFAULT_RUNNER)
    parser.add_argument("--not-package", default=None)
    parser.add_argument("--class", dest="test_class", default=None)
    parser.add_argument("--num-shards", type=int, default=None)
    parser.add_argument("--shard-index", type=int, default=None)
    parser.add_argument("--skip-app-install", action="store_true")
    return parser.parse_args(argv)


def main(argv: list[str]) -> int:
    opts = parse_args(argv)
    if (opts.num_shards is None) != (opts.shard_index is None):
        print("::error::--num-shards and --shard-index must be passed together", file=sys.stderr)
        return 2

    install_apks(opts.app_apk, opts.test_apk, opts.util_dir, opts.skip_app_install)
    services_cp = resolve_services_classpath()
    remote_cmd = build_remote_instrument_command(
        services_classpath=services_cp,
        test_package=opts.test_package,
        runner=opts.runner,
        not_package=opts.not_package,
        test_class=opts.test_class,
        num_shards=opts.num_shards,
        shard_index=opts.shard_index,
    )

    results_dir = Path(opts.results_dir)
    results_dir.mkdir(parents=True, exist_ok=True)
    log_path = results_dir / f"{opts.suite_name}.log"
    xml_path = results_dir / f"TEST-{opts.suite_name}.xml"

    def log_case(case: TestCaseResult):
        tag = case.status.upper()
        print(f"[{tag}] {case.classname}#{case.name} ({case.duration_s:.2f}s)", flush=True)
        if case.status in ("failed", "error") and case.message:
            print(case.message, flush=True)

    parser = InstrumentationParser(on_case_finished=log_case)
    print(f"Running Orchestrator suite '{opts.suite_name}'...", flush=True)
    proc = subprocess.Popen(
        ["adb", "shell", remote_cmd],
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    assert proc.stdout is not None
    with open(log_path, "w", encoding="utf-8") as log_file:
        for line in proc.stdout:
            log_file.write(line)
            parser.feed_line(line)
    adb_rc = proc.wait()

    write_junit_xml(parser.summary, opts.suite_name, xml_path)
    summary = parser.summary
    print(
        f"Suite '{opts.suite_name}': total={len(summary.tests)} passed={summary.passed} "
        f"failed={summary.failed} errors={summary.errors} skipped={summary.skipped} "
        f"incomplete={summary.incomplete} code={summary.instrumentation_code} adb_rc={adb_rc}",
        flush=True,
    )

    reasons = summary.failure_reasons()
    if adb_rc != 0:
        reasons.insert(0, f"adb shell exited with status {adb_rc}")
    if reasons:
        for reason in reasons:
            print(f"::error::{opts.suite_name}: {reason}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
