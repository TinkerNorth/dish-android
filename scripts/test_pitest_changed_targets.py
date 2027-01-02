#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Unit tests for scripts/pitest_changed_targets.py."""

from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

import pitest_changed_targets as pct


class PitestChangedTargetsTest(unittest.TestCase):
    def test_filters_eligible_and_excluded_paths(self) -> None:
        self.assertTrue(pct.is_eligible_source("app/src/main/java/com/tinkernorth/dish/core/net/HostDeduplicator.kt"))
        self.assertTrue(pct.is_eligible_source("app/src/main/java/com/tinkernorth/dish/composer/ShellBackStack.kt"))
        self.assertTrue(pct.is_eligible_source("app/src/main/java/com/tinkernorth/dish/hotpath/overlay/ViewportCoordinateMapper.kt"))
        self.assertFalse(pct.is_eligible_source("app/src/main/java/com/tinkernorth/dish/core/jni/SessionNative.kt"))
        self.assertFalse(pct.is_eligible_source("app/src/main/java/com/tinkernorth/dish/hotpath/input/FeedbackBridge.kt"))
        self.assertFalse(pct.is_eligible_source("app/src/main/java/com/tinkernorth/dish/ui/screens/HomeScreen.kt"))
        self.assertFalse(pct.is_eligible_source("app/src/test/java/com/tinkernorth/dish/core/net/HostDeduplicatorTest.kt"))

    def test_extracts_top_level_classes_and_file_facade(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            rel = "app/src/main/java/com/tinkernorth/dish/core/net/SampleParser.kt"
            full = root / rel
            full.parent.mkdir(parents=True, exist_ok=True)
            full.write_text(
                "package com.tinkernorth.dish.core.net\n\n"
                "data class SampleResult(val ok: Boolean)\n"
                "sealed interface SampleError\n"
                "fun parseSample(raw: String): SampleResult = SampleResult(raw.isNotEmpty())\n",
                encoding="utf-8",
            )
            files, globs = pct.resolve_targets(root, [rel, "app/src/main/java/com/tinkernorth/dish/ui/Foo.kt"])
            self.assertEqual(files, [rel])
            self.assertEqual(
                globs,
                [
                    "com.tinkernorth.dish.core.net.SampleResult*",
                    "com.tinkernorth.dish.core.net.SampleError*",
                    "com.tinkernorth.dish.core.net.SampleParserKt*",
                ],
            )

    def test_returns_empty_when_no_target_classes_changed(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            files, globs = pct.resolve_targets(root, ["README.md", "app/src/main/java/com/tinkernorth/dish/ui/Foo.kt"])
            self.assertEqual(files, [])
            self.assertEqual(globs, [])

    def test_extracts_fun_interface_file_jvm_name_and_same_line_annotations(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            rel = "app/src/main/java/com/tinkernorth/dish/core/net/AnnotatedTargets.kt"
            full = root / rel
            full.parent.mkdir(parents=True, exist_ok=True)
            full.write_text(
                '@file:JvmName("CustomNetFacade")\n\n'
                "package com.tinkernorth.dish.core.net\n\n"
                "fun interface MillisClock {\n"
                "    fun nowMs(): Long\n"
                "}\n\n"
                "@JvmInline value class StreamId(val raw: Long)\n"
                "@Immutable @Serializable data class HostCard(val name: String)\n"
                '@Deprecated("old", ReplaceWith("next()")) @VisibleForTesting internal fun helper(x: Int) = x + 1\n'
                "sealed interface Outcome {\n"
                "    data class Ok(val v: Int) : Outcome\n"
                "}\n",
                encoding="utf-8",
            )
            files, globs = pct.resolve_targets(root, [rel])
            self.assertEqual(files, [rel])
            self.assertEqual(
                globs,
                [
                    "com.tinkernorth.dish.core.net.MillisClock*",
                    "com.tinkernorth.dish.core.net.StreamId*",
                    "com.tinkernorth.dish.core.net.HostCard*",
                    "com.tinkernorth.dish.core.net.Outcome*",
                    "com.tinkernorth.dish.core.net.CustomNetFacade*",
                ],
            )

    def test_fun_interface_alone_does_not_emit_spurious_kt_facade(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            rel = "app/src/main/java/com/tinkernorth/dish/core/net/ClockOnly.kt"
            full = root / rel
            full.parent.mkdir(parents=True, exist_ok=True)
            full.write_text(
                "package com.tinkernorth.dish.core.net\n\n"
                "internal fun interface ClockOnly {\n"
                "    fun nowMs(): Long\n"
                "}\n",
                encoding="utf-8",
            )
            files, globs = pct.resolve_targets(root, [rel])
            self.assertEqual(files, [rel])
            self.assertEqual(globs, ["com.tinkernorth.dish.core.net.ClockOnly*"])


if __name__ == "__main__":
    unittest.main()
