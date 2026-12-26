#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Unit tests for scripts/ci_run_orchestrator.py."""
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

import ci_run_orchestrator as orch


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


if __name__ == "__main__":
    unittest.main()
