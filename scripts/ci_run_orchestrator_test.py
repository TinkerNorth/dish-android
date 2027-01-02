#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Unit tests for scripts/ci_run_orchestrator.py."""
import io
import re
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest import mock

import ci_run_orchestrator as orch
import release_toolchain_test as rt

ROOT = Path(__file__).resolve().parent.parent


def parse_stream(text):
    ticks = iter(float(i) for i in range(1, 1000))
    parser = orch.InstrumentationParser(clock=lambda: next(ticks))
    for line in text.splitlines():
        parser.feed_line(line)
    return parser.summary


class OrchestratorParserTest(unittest.TestCase):
    def test_all_passing_with_assumption_skip_and_ignore(self):
        stream = """\
INSTRUMENTATION_STATUS: numtests=1
INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.MainActivityLaunchTest
INSTRUMENTATION_STATUS: test=launchMainActivity
INSTRUMENTATION_STATUS: current=1
INSTRUMENTATION_STATUS_CODE: 1
INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.MainActivityLaunchTest
INSTRUMENTATION_STATUS: test=launchMainActivity
INSTRUMENTATION_STATUS: current=1
INSTRUMENTATION_STATUS_CODE: 0
INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.integration.NotificationsOfferIntegrationTest
INSTRUMENTATION_STATUS: test=onlyApi33
INSTRUMENTATION_STATUS_CODE: 1
INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.integration.NotificationsOfferIntegrationTest
INSTRUMENTATION_STATUS: test=onlyApi33
INSTRUMENTATION_STATUS: stack=org.junit.AssumptionViolatedException: Android asks from API 33
INSTRUMENTATION_STATUS_CODE: -4
INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.SomeTest
INSTRUMENTATION_STATUS: test=ignoredCase
INSTRUMENTATION_STATUS_CODE: -3
INSTRUMENTATION_RESULT: stream=

Time: 2.345

OK (3 tests)

INSTRUMENTATION_CODE: -1
"""
        summary = parse_stream(stream)
        self.assertEqual(1, summary.passed)
        self.assertEqual(2, summary.skipped)
        self.assertEqual(0, summary.failed)
        self.assertEqual(0, summary.errors)
        self.assertEqual([], summary.failure_reasons())

        with tempfile.TemporaryDirectory() as tmp:
            xml_path = Path(tmp) / "TEST-suite.xml"
            orch.write_junit_xml(summary, "github-shard-0", xml_path)
            root = ET.parse(xml_path).getroot()
            self.assertEqual("3", root.attrib["tests"])
            self.assertEqual("0", root.attrib["failures"])
            self.assertEqual("2", root.attrib["skipped"])

    def test_assertion_failure_fails_even_when_instrumentation_code_is_minus_one(self):
        stream = """\
INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.integration.ScreenViewerIntegrationTest
INSTRUMENTATION_STATUS: test=aDecoderSlowerThanTheStream
INSTRUMENTATION_STATUS_CODE: 1
INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.integration.ScreenViewerIntegrationTest
INSTRUMENTATION_STATUS: test=aDecoderSlowerThanTheStream
INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: pictures were usually 20 decodes old
    at org.junit.Assert.fail(Assert.java:89)
INSTRUMENTATION_STATUS_CODE: -2
INSTRUMENTATION_RESULT: stream=
FAILURES!!!
Tests run: 1,  Failures: 1
INSTRUMENTATION_CODE: -1
"""
        summary = parse_stream(stream)
        self.assertEqual(1, summary.failed)
        reasons = summary.failure_reasons()
        self.assertTrue(any("1 test failure" in r for r in reasons), reasons)
        self.assertTrue(any("FAILURES!!!" in r for r in reasons), reasons)

    def test_incomplete_test_and_missing_instrumentation_code_fail(self):
        stream = """\
INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.integration.ScreenViewerIntegrationTest
INSTRUMENTATION_STATUS: test=nativeCrash
INSTRUMENTATION_STATUS_CODE: 1
"""
        summary = parse_stream(stream)
        reasons = summary.failure_reasons()
        self.assertTrue(any("missing final INSTRUMENTATION_CODE" in r for r in reasons), reasons)
        self.assertTrue(any("incomplete test" in r for r in reasons), reasons)

    def test_zero_tests_fails(self):
        stream = """\
INSTRUMENTATION_RESULT: stream=
OK (0 tests)
INSTRUMENTATION_CODE: -1
"""
        summary = parse_stream(stream)
        reasons = summary.failure_reasons()
        self.assertTrue(any("zero tests were executed" in r for r in reasons), reasons)

    def test_instrumentation_failed_line_fails(self):
        stream = "INSTRUMENTATION_FAILED: androidx.test.orchestrator/androidx.test.orchestrator.AndroidTestOrchestrator\n"
        summary = parse_stream(stream)
        reasons = summary.failure_reasons()
        self.assertTrue(any("INSTRUMENTATION_FAILED" in r for r in reasons), reasons)

    def test_remote_command_includes_clear_package_data_and_sharding(self):
        cmd = orch.build_remote_instrument_command(
            services_classpath="/data/app/test-services/base.apk",
            test_package="com.tinkernorth.dish.test",
            runner="androidx.test.runner.AndroidJUnitRunner",
            not_package="com.tinkernorth.dish.screenshots",
            test_class=None,
            num_shards=4,
            shard_index=2,
        )
        self.assertIn("CLASSPATH=/data/app/test-services/base.apk", cmd)
        self.assertIn("-e clearPackageData true", cmd)
        self.assertIn("-e notPackage com.tinkernorth.dish.screenshots", cmd)
        self.assertIn("-e numShards 4 -e shardIndex 2", cmd)
        self.assertIn(orch.ORCHESTRATOR_COMPONENT, cmd)


class FailureEvidenceTest(unittest.TestCase):
    def test_bounded_log_buffer_preserves_untruncated_output_verbatim(self):
        buf = orch.BoundedLogBuffer(max_bytes=1024)
        buf.append(b"01-01 12:00:00.000  100  100 I Dish: start\n")
        buf.append(b"01-01 12:00:01.000  100  100 E Dish: boom\n")
        rendered = buf.render()
        self.assertFalse(buf.truncated)
        self.assertIn(b"Dish: start\n", rendered)
        self.assertIn(b"Dish: boom\n", rendered)

    def test_bounded_log_buffer_enforces_hard_cap_and_keeps_both_head_and_tail(self):
        buf = orch.BoundedLogBuffer(max_bytes=512)
        buf.append(b"HEAD-MARKER-START\n")
        for i in range(100):
            buf.append(f"line-{i:04d}-payload-padding\n".encode("utf-8"))
        buf.append(b"TAIL-MARKER-CRASH\n")
        rendered = buf.render()
        self.assertTrue(buf.truncated)
        self.assertLessEqual(len(rendered), 512)
        self.assertTrue(rendered.startswith(b"HEAD-MARKER-START\n"), rendered[:64])
        self.assertIn(b"logcat truncated", rendered)
        self.assertIn(b"TAIL-MARKER-CRASH\n", rendered)

    def test_logcat_recorder_streams_threadtime_logcat_and_stops_cleanly(self):
        seen_cmds = []

        class FakeProc:
            def __init__(self):
                self.stdout = io.BytesIO(
                    b"01-01 12:00:00.001  123  456 I TestRunner: started: aTest\n"
                    b"01-01 12:00:00.002  123  456 E AndroidRuntime: FATAL EXCEPTION\n"
                )
                self._terminated = False

            def poll(self):
                return 0 if self._terminated else None

            def terminate(self):
                self._terminated = True

            def wait(self, timeout=None):
                return 0

        def fake_popen(cmd, **_kwargs):
            seen_cmds.append(cmd)
            return FakeProc()

        rec = orch.LogcatRecorder(max_bytes=4096, popen=fake_popen)
        rec.start()
        captured = rec.stop()
        self.assertEqual([["adb", "logcat", "-v", "threadtime"]], seen_cmds)
        self.assertIn(b"FATAL EXCEPTION", captured)

    def test_write_failure_evidence_writes_logcat_crash_screenshot_and_bounded_media(self):
        def fake_runner(cmd, **_kwargs):
            if cmd[:4] == ["adb", "logcat", "-d", "-b"]:
                return subprocess.CompletedProcess(cmd, 0, stdout=b"01-01 12:00:00.000  1  1 E AndroidRuntime: crash\n")
            if cmd[:3] == ["adb", "exec-out", "screencap"]:
                return subprocess.CompletedProcess(cmd, 0, stdout=orch.PNG_MAGIC + b"fakepng")
            if cmd[:2] == ["adb", "shell"] and "find " in cmd[2]:
                if "/sdcard/Pictures" in cmd[2]:
                    return subprocess.CompletedProcess(cmd, 0, stdout="/sdcard/Pictures/shot1.png\n/sdcard/Pictures/note.txt\n")
                return subprocess.CompletedProcess(cmd, 0, stdout="/sdcard/Movies/rec.mp4\n")
            if cmd[:2] == ["adb", "exec-out"] and "cat " in cmd[2]:
                if "shot1.png" in cmd[2]:
                    return subprocess.CompletedProcess(cmd, 0, stdout=b"x" * 100)
                if "rec.mp4" in cmd[2]:
                    return subprocess.CompletedProcess(cmd, 0, stdout=b"y" * 500)
            return subprocess.CompletedProcess(cmd, 1, stdout=b"")

        with tempfile.TemporaryDirectory() as tmp:
            results = Path(tmp)
            written = orch.write_failure_evidence(
                results,
                "shard-0",
                b"01-01 12:00:00.000  1  1 I Test: full logcat\n",
                media_max_bytes=200,
                runner=fake_runner,
            )
            names = [p.name for p in written]
            self.assertIn("shard-0.logcat.txt", names)
            self.assertIn("shard-0.crash.log", names)
            self.assertIn("shard-0.failure-screen.png", names)
            # shot1.png (100 B) fits in 200 B cap; rec.mp4 (500 B) is skipped to stay bounded; note.txt ignored.
            self.assertIn("sdcard_Pictures_shot1.png", names)
            self.assertNotIn("sdcard_Movies_rec.mp4", names)
            self.assertNotIn("sdcard_Pictures_note.txt", names)

    def test_main_saves_evidence_on_failure_and_omits_logcat_on_pass(self):
        class FakeLogcat:
            def __init__(self, max_bytes):
                self.max_bytes = max_bytes

            def start(self):
                pass

            def stop(self):
                return b"01-01 00:00:00.000  1  1 I Test: threadtime\n"

        class FakeInstrumentProc:
            def __init__(self, stream):
                self.stdout = io.StringIO(stream)

            def wait(self):
                return 0

        passing_stream = (
            "INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.MainActivityLaunchTest\n"
            "INSTRUMENTATION_STATUS: test=launch\n"
            "INSTRUMENTATION_STATUS_CODE: 1\n"
            "INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.MainActivityLaunchTest\n"
            "INSTRUMENTATION_STATUS: test=launch\n"
            "INSTRUMENTATION_STATUS_CODE: 0\n"
            "INSTRUMENTATION_CODE: -1\n"
        )
        failing_stream = (
            "INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.MainActivityLaunchTest\n"
            "INSTRUMENTATION_STATUS: test=launch\n"
            "INSTRUMENTATION_STATUS_CODE: 1\n"
            "INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.MainActivityLaunchTest\n"
            "INSTRUMENTATION_STATUS: test=launch\n"
            "INSTRUMENTATION_STATUS: stack=AssertionError: boom\n"
            "INSTRUMENTATION_STATUS_CODE: -2\n"
            "INSTRUMENTATION_CODE: -1\n"
        )

        with tempfile.TemporaryDirectory() as tmp:
            results = Path(tmp)
            common = ["--app-apk", "a.apk", "--test-apk", "t.apk", "--util-dir", "u", "--results-dir", str(results)]
            with (
                mock.patch.object(orch, "install_apks"),
                mock.patch.object(orch, "resolve_services_classpath", return_value="/svc.apk"),
                mock.patch.object(
                    orch,
                    "discover_expected_tests",
                    return_value={("com.tinkernorth.dish.MainActivityLaunchTest", "launch")},
                ),
                mock.patch.object(orch, "LogcatRecorder", FakeLogcat),
                mock.patch.object(orch.subprocess, "Popen", return_value=FakeInstrumentProc(passing_stream)),
            ):
                rc_pass = orch.main([*common, "--suite-name", "green"])
            self.assertEqual(0, rc_pass)
            self.assertTrue((results / "TEST-green.xml").is_file())
            self.assertTrue((results / "SUMMARY-green.json").is_file())
            self.assertFalse((results / "green.logcat.txt").exists())

            with (
                mock.patch.object(orch, "install_apks"),
                mock.patch.object(orch, "resolve_services_classpath", return_value="/svc.apk"),
                mock.patch.object(
                    orch,
                    "discover_expected_tests",
                    return_value={("com.tinkernorth.dish.MainActivityLaunchTest", "launch")},
                ),
                mock.patch.object(orch, "LogcatRecorder", FakeLogcat),
                mock.patch.object(orch.subprocess, "Popen", return_value=FakeInstrumentProc(failing_stream)),
                mock.patch.object(orch, "capture_crash_log", return_value=False),
                mock.patch.object(orch, "capture_failure_screenshot", return_value=False),
                mock.patch.object(orch, "collect_device_media", return_value=[]),
            ):
                rc_fail = orch.main([*common, "--suite-name", "red"])
            self.assertEqual(1, rc_fail)
            self.assertTrue((results / "TEST-red.xml").is_file())
            self.assertTrue((results / "SUMMARY-red.json").is_file())
            self.assertTrue((results / "red.logcat.txt").is_file())
            self.assertIn("threadtime", (results / "red.logcat.txt").read_text(encoding="utf-8"))

            # Setup/install failure before instrumentation still produces evidence and JUnit XML.
            with (
                mock.patch.object(orch, "install_apks", side_effect=RuntimeError("INSTALL_FAILED_INSUFFICIENT_STORAGE")),
                mock.patch.object(orch, "LogcatRecorder", FakeLogcat),
                mock.patch.object(orch, "capture_crash_log", return_value=False),
                mock.patch.object(orch, "capture_failure_screenshot", return_value=False),
                mock.patch.object(orch, "collect_device_media", return_value=[]),
            ):
                rc_setup = orch.main([*common, "--suite-name", "install-fail"])
            self.assertEqual(1, rc_setup)
            self.assertTrue((results / "TEST-install-fail.xml").is_file())
            self.assertTrue((results / "install-fail.logcat.txt").is_file())


def device_lanes_missing_evidence_upload(workflow_text: str) -> list[str]:
    """Check every emulator test job uploads androidTest-results with bounded retention on failure."""
    bad = []
    for name, text in rt.jobs(workflow_text):
        if "reactivecircus/android-emulator-runner@" not in text:
            continue
        steps = rt.live_steps(text)
        uploads = [s for s in steps if "uses: actions/upload-artifact@" in s and "androidTest-results" in s]
        if not uploads:
            bad.append(f"{name}: missing androidTest-results upload-artifact step")
            continue
        upload = uploads[0]
        if not re.search(r"(?m)^\s+if:\s*(always|failure)\(\)\s*$", upload):
            bad.append(f"{name}: upload-artifact does not run on failure (if: always() or if: failure())")
        ret = re.search(r"(?m)^\s+retention-days:\s*(\d+)\s*$", upload)
        if ret is None or int(ret.group(1)) > 14:
            bad.append(f"{name}: upload-artifact missing bounded retention-days (<= 14)")
    return bad


class ExecutedTestGuardTest(unittest.TestCase):
    def test_missing_expected_tests_fail_even_when_executed_subset_passed(self):
        stream = """\
INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.A
INSTRUMENTATION_STATUS: test=one
INSTRUMENTATION_STATUS_CODE: 1
INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.A
INSTRUMENTATION_STATUS: test=one
INSTRUMENTATION_STATUS_CODE: 0
INSTRUMENTATION_CODE: -1
"""
        summary = parse_stream(stream)
        expected = {("com.tinkernorth.dish.A", "one"), ("com.tinkernorth.dish.A", "two")}
        reasons = summary.failure_reasons(expected_tests=expected)
        self.assertTrue(any("1 of 2 expected test(s) never executed" in r for r in reasons), reasons)
        self.assertTrue(any("com.tinkernorth.dish.A#two" in r for r in reasons), reasons)

    def test_fail_on_skipped_and_required_passed_class_catch_skipped_tv_or_targeted_suites(self):
        stream = """\
INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.integration.TvPlayAndNavigationIntegrationTest
INSTRUMENTATION_STATUS: test=firstLaunch
INSTRUMENTATION_STATUS_CODE: 1
INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.integration.TvPlayAndNavigationIntegrationTest
INSTRUMENTATION_STATUS: test=firstLaunch
INSTRUMENTATION_STATUS_CODE: 0
INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.integration.TvCriticalFlowE2eTest
INSTRUMENTATION_STATUS: test=tvDrawer
INSTRUMENTATION_STATUS_CODE: 1
INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.integration.TvCriticalFlowE2eTest
INSTRUMENTATION_STATUS: test=tvDrawer
INSTRUMENTATION_STATUS: stack=org.junit.AssumptionViolatedException: runs on Google TV only
INSTRUMENTATION_STATUS_CODE: -4
INSTRUMENTATION_CODE: -1
"""
        summary = parse_stream(stream)
        reasons = summary.failure_reasons(
            expected_tests={
                ("com.tinkernorth.dish.integration.TvPlayAndNavigationIntegrationTest", "firstLaunch"),
                ("com.tinkernorth.dish.integration.TvCriticalFlowE2eTest", "tvDrawer"),
            },
            fail_on_skipped=True,
            required_passed_classes=[
                "com.tinkernorth.dish.integration.TvCriticalFlowE2eTest",
                "com.tinkernorth.dish.integration.TvPlayAndNavigationIntegrationTest",
            ],
        )
        self.assertTrue(any("--fail-on-skipped" in r for r in reasons), reasons)
        self.assertTrue(any("TvCriticalFlowE2eTest" in r and "zero passing tests" in r for r in reasons), reasons)

    def test_discover_expected_tests_lists_tests_and_rejects_empty_discovery(self):
        listing = (
            "INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.A\n"
            "INSTRUMENTATION_STATUS: test=one\n"
            "INSTRUMENTATION_STATUS_CODE: 1\n"
            "INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.A\n"
            "INSTRUMENTATION_STATUS: test=one\n"
            "INSTRUMENTATION_STATUS_CODE: 0\n"
            "INSTRUMENTATION_CODE: -1\n"
        )
        found = orch.discover_expected_tests(
            test_package=orch.DEFAULT_TEST_PACKAGE,
            runner=orch.DEFAULT_RUNNER,
            not_package="com.tinkernorth.dish.screenshots",
            test_class=None,
            num_shards=4,
            shard_index=1,
            run_cmd=lambda cmd, **_kw: subprocess.CompletedProcess(cmd, 0, stdout=listing, stderr=""),
        )
        self.assertEqual({("com.tinkernorth.dish.A", "one")}, found)

        empty_listing = "INSTRUMENTATION_RESULT: stream=OK (0 tests)\nINSTRUMENTATION_CODE: -1\n"
        with self.assertRaisesRegex(RuntimeError, "zero matching tests"):
            orch.discover_expected_tests(
                test_package=orch.DEFAULT_TEST_PACKAGE,
                runner=orch.DEFAULT_RUNNER,
                not_package=None,
                test_class="com.tinkernorth.dish.MissingTest",
                num_shards=None,
                shard_index=None,
                run_cmd=lambda cmd, **_kw: subprocess.CompletedProcess(cmd, 0, stdout=empty_listing, stderr=""),
            )

    def test_verify_shard_summaries_passes_complete_partition_and_catches_missing_or_overlapping_shards(self):
        with tempfile.TemporaryDirectory() as tmp:
            results = Path(tmp)
            for idx in range(4):
                s = parse_stream(
                    f"INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.S{idx}\n"
                    f"INSTRUMENTATION_STATUS: test=case{idx}\n"
                    f"INSTRUMENTATION_STATUS_CODE: 1\n"
                    f"INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.S{idx}\n"
                    f"INSTRUMENTATION_STATUS: test=case{idx}\n"
                    f"INSTRUMENTATION_STATUS_CODE: 0\n"
                    f"INSTRUMENTATION_CODE: -1\n"
                )
                orch.write_suite_summary_json(
                    results / f"SUMMARY-github-shard-{idx}.json",
                    f"github-shard-{idx}",
                    s,
                    {(f"com.tinkernorth.dish.S{idx}", f"case{idx}")},
                    num_shards=4,
                    shard_index=idx,
                    reasons=[],
                )
            smoke = parse_stream(
                "INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.MainActivityLaunchTest\n"
                "INSTRUMENTATION_STATUS: test=launch\n"
                "INSTRUMENTATION_STATUS_CODE: 1\n"
                "INSTRUMENTATION_STATUS: class=com.tinkernorth.dish.MainActivityLaunchTest\n"
                "INSTRUMENTATION_STATUS: test=launch\n"
                "INSTRUMENTATION_STATUS_CODE: 0\n"
                "INSTRUMENTATION_CODE: -1\n"
            )
            orch.write_suite_summary_json(
                results / "SUMMARY-play-api35-smoke.json",
                "play-api35-smoke",
                smoke,
                {("com.tinkernorth.dish.MainActivityLaunchTest", "launch")},
                num_shards=None,
                shard_index=None,
                reasons=[],
            )

            errors, totals = orch.verify_shard_summaries(results, "github-shard", 4, ["play-api35-smoke"])
            self.assertEqual([], errors)
            self.assertEqual({"expected": 4, "executed": 4, "passed": 4, "skipped": 0}, totals)

            # Missing required extra suite fails.
            (results / "SUMMARY-play-api35-smoke.json").unlink()
            errors_missing_smoke, _ = orch.verify_shard_summaries(results, "github-shard", 4, ["play-api35-smoke"])
            self.assertTrue(any("SUMMARY-play-api35-smoke.json" in e for e in errors_missing_smoke), errors_missing_smoke)

            # Duplicate test across shards (X-3 class) fails.
            shard0 = (results / "SUMMARY-github-shard-0.json").read_text(encoding="utf-8")
            (results / "SUMMARY-github-shard-3.json").write_text(
                shard0.replace('"github-shard-0"', '"github-shard-3"').replace('"shard_index": 0', '"shard_index": 3'),
                encoding="utf-8",
            )
            errors_dup, _ = orch.verify_shard_summaries(results, "github-shard", 4)
            self.assertTrue(any("duplicate test across shards" in e for e in errors_dup), errors_dup)

            # Missing shard fails.
            (results / "SUMMARY-github-shard-2.json").unlink()
            errors_missing, _ = orch.verify_shard_summaries(results, "github-shard", 4)
            self.assertTrue(any("SUMMARY-github-shard-2.json" in e for e in errors_missing), errors_missing)


class DeviceLaneExecutionGuardWorkflowTest(unittest.TestCase):
    def test_every_device_aggregate_gate_verifies_shard_summaries(self):
        ci = (ROOT / ".github/workflows/android-ci.yml").read_text(encoding="utf-8")
        for gate_job, prefix in (
            ("instrumented", "github-api35-shard"),
            ("instrumented-arm-translation", "amazon-api28-shard"),
        ):
            with self.subTest(job=gate_job):
                body = rt.job(ci, gate_job)
                self.assertIn("--verify-shards", body)
                self.assertIn(f"--suite-prefix {prefix}", body)

    def test_targeted_device_lanes_forbid_skips_and_require_expected_classes(self):
        ci = (ROOT / ".github/workflows/android-ci.yml").read_text(encoding="utf-8")
        oldest = rt.job(ci, "instrumented-oldest-android")
        self.assertIn("--fail-on-skipped", oldest)
        self.assertIn("--require-passed-class com.tinkernorth.dish.integration.ScreenViewerIntegrationTest", oldest)
        api35 = rt.job(ci, "instrumented-shard")
        self.assertIn("--suite-name play-api35-smoke", api35)
        self.assertIn(
            "--require-passed-class com.tinkernorth.dish.integration.DonationSurfacesTest,com.tinkernorth.dish.MainActivityLaunchTest",
            api35,
        )
        tv = rt.job(ci, "instrumented-tv")
        self.assertIn("target: android-tv", tv)
        self.assertIn("arch: x86_64", tv)
        self.assertIn("profile: tv_1080p", tv)
        self.assertIn("cores: 2", tv)
        self.assertIn("--suite-name github-api36-tv", tv)
        self.assertIn("--fail-on-skipped", tv)
        self.assertIn("--require-passed-class", tv)
        for cls in (
            "com.tinkernorth.dish.integration.TvCriticalFlowE2eTest",
            "com.tinkernorth.dish.integration.TvPlayAndNavigationIntegrationTest",
            "com.tinkernorth.dish.ui.screens.TvDrawerAndPlayBackComposeTest",
            "com.tinkernorth.dish.ui.screens.TvMultiStreamDrawersComposeTest",
            "com.tinkernorth.dish.ui.main.PlayAudioDarkCinemaAndTvTest",
        ):
            self.assertIn(cls, tv)
        gate = rt.job(ci, "instrumented")
        self.assertIn("instrumented-tv", gate)
        self.assertIn("--require-suite github-api36-tv", gate)

    def test_main_rejects_empty_filter_or_required_class_arguments(self):
        with tempfile.TemporaryDirectory() as tmp:
            common = [
                "--app-apk",
                "a.apk",
                "--test-apk",
                "t.apk",
                "--util-dir",
                "u",
                "--results-dir",
                tmp,
                "--suite-name",
                "tv",
            ]
            self.assertEqual(2, orch.main([*common, "--class", ""]))
            self.assertEqual(2, orch.main([*common, "--class", "   "]))
            self.assertEqual(2, orch.main([*common, "--require-passed-class", ""]))
            self.assertEqual(2, orch.main([*common, "--require-passed-class", " , "]))
            self.assertEqual(2, orch.main([*common, "--not-package", ""]))

    def test_install_apks_uses_bounded_timeout_and_captures_evidence_on_install_timeout(self):
        class FakeLogcat:
            def __init__(self, max_bytes):
                self.max_bytes = max_bytes

            def start(self):
                pass

            def stop(self):
                return b"01-01 00:00:00.000  1  1 W PackageManager: stalled\n"

        with tempfile.TemporaryDirectory() as tmp:
            util_dir = Path(tmp) / "util"
            util_dir.mkdir()
            (util_dir / "orchestrator-1.6.1.apk").write_bytes(b"apk")
            (util_dir / "test-services-1.6.0.apk").write_bytes(b"apk")
            seen = []

            def fake_run_adb(args, capture=False, timeout=orch.DEFAULT_ADB_TIMEOUT_S):
                seen.append((args, timeout))
                if capture:
                    return subprocess.CompletedProcess(["adb", *args], 0, stdout="36\n", stderr="")
                if any("orchestrator" in a for a in args):
                    raise subprocess.TimeoutExpired(["adb", *args], timeout)
                return subprocess.CompletedProcess(["adb", *args], 0, stdout="Success\n", stderr="")

            results = Path(tmp) / "results"
            common = [
                "--app-apk",
                "app.apk",
                "--test-apk",
                "test.apk",
                "--util-dir",
                str(util_dir),
                "--results-dir",
                str(results),
                "--suite-name",
                "tv-timeout",
            ]
            with (
                mock.patch.object(orch, "run_adb", side_effect=fake_run_adb),
                mock.patch.object(orch, "LogcatRecorder", FakeLogcat),
                mock.patch.object(orch, "capture_crash_log", return_value=False),
                mock.patch.object(orch, "capture_failure_screenshot", return_value=False),
                mock.patch.object(orch, "collect_device_media", return_value=[]),
            ):
                rc = orch.main(common)

            self.assertEqual(1, rc)
            self.assertTrue((results / "tv-timeout.logcat.txt").is_file())
            self.assertTrue((results / "TEST-tv-timeout.xml").is_file())
            install_timeouts = [timeout for args, timeout in seen if args and args[0] == "install"]
            self.assertEqual([orch.DEFAULT_ADB_INSTALL_TIMEOUT_S] * 3, install_timeouts)

    def test_android_emulator_runner_scripts_never_assign_line_local_shell_variables(self):
        # reactivecircus/android-emulator-runner runs every line of `script:` in a fresh /usr/bin/sh -c,
        # so assigning VAR=... on one line leaves $VAR empty on subsequent lines.
        offenders = []
        for wf in sorted((ROOT / ".github/workflows").glob("*.yml")):
            text = wf.read_text(encoding="utf-8")
            for job_name, job_body in rt.jobs(text):
                for step in rt.live_steps(job_body):
                    if "reactivecircus/android-emulator-runner@" not in step:
                        continue
                    match = re.search(r"(?m)^(\s+)script:\s*\|\s*\n((?:\1[ \t]+.*\n?)*)", step)
                    if not match:
                        continue
                    for line in match.group(2).splitlines():
                        stripped = line.strip()
                        if re.match(r"^[A-Za-z_][A-Za-z0-9_]*=", stripped):
                            offenders.append(f"{wf.name}:{job_name}: {stripped}")
        self.assertEqual([], offenders)

    def test_screenshot_capture_script_rejects_zero_executed_tests(self):
        capture = (ROOT / "scripts/ci_capture_screenshots.sh").read_text(encoding="utf-8")
        self.assertIn('grep -qE "OK \\([1-9][0-9]* tests?\\)"', capture)

    def test_hermetic_device_runner_is_default_in_orchestrator_gradle_and_screenshots(self):
        expected_runner = "com.tinkernorth.dish.integration.DishHermeticTestRunner"
        self.assertEqual(expected_runner, orch.DEFAULT_RUNNER)
        gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn(f'testInstrumentationRunner = "{expected_runner}"', gradle)
        capture = (ROOT / "scripts/ci_capture_screenshots.sh").read_text(encoding="utf-8")
        self.assertIn(f"com.tinkernorth.dish.test/{expected_runner}", capture)


class DeviceLaneEvidenceWorkflowTest(unittest.TestCase):
    def test_every_device_lane_uploads_bounded_failure_evidence(self):
        ci = (ROOT / ".github/workflows/android-ci.yml").read_text(encoding="utf-8")
        self.assertEqual([], device_lanes_missing_evidence_upload(ci))

    def test_guard_catches_device_lane_without_failure_upload_or_retention(self):
        ci = (ROOT / ".github/workflows/android-ci.yml").read_text(encoding="utf-8")
        no_always = ci.replace("if: always()\n        uses: actions/upload-artifact@", "uses: actions/upload-artifact@")
        self.assertNotEqual([], device_lanes_missing_evidence_upload(no_always))
        unbounded = ci.replace("retention-days: 7", "retention-days: 90")
        self.assertNotEqual([], device_lanes_missing_evidence_upload(unbounded))


if __name__ == "__main__":
    unittest.main()
