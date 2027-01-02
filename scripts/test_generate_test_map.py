#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Unit tests for scripts/generate_test_map.py."""

from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path

import generate_test_map as gtm


class GenerateTestMapTest(unittest.TestCase):
    def _build_fixture_repo(self, root: Path) -> Path:
        for hp in gtm.HOT_PATHS:
            for rel in hp["units"] + hp["lock_suites"] + hp["alloc_suites"] + [hp["guard"]]:
                p = root / rel
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text("// stub\n", encoding="utf-8")
        bench = root / "app/src/test/cpp/send_path_bench.cpp"
        bench.parent.mkdir(parents=True, exist_ok=True)
        bench.write_text('{"S1"} {"S2"} {"S3"} {"S4"} {"S5"} {"S6"} {"S7"}\n', encoding="utf-8")

        (root / "fixture/core/Alpha.kt").parent.mkdir(parents=True, exist_ok=True)
        (root / "fixture/core/Alpha.kt").write_text("fun alpha() = 1\n", encoding="utf-8")
        (root / "fixture/core/BetaJni.kt").write_text("class BetaJni\n", encoding="utf-8")
        (root / "fixture/tests/AlphaTest.kt").parent.mkdir(parents=True, exist_ok=True)
        (root / "fixture/tests/AlphaTest.kt").write_text(
            "@Test fun a() {}\n@Test fun b() {}\n", encoding="utf-8"
        )
        (root / "scripts").mkdir(parents=True, exist_ok=True)
        (root / "scripts/coverage-ratchet.json").write_text(
            json.dumps({"tiers": {"tier0_pure_core": {"floors": {"line": 92.0, "branch": 80.0}}}}),
            encoding="utf-8",
        )
        enum_path = root / "scripts/test-enumeration.json"
        enum_path.write_text(
            json.dumps(
                {
                    "schema_version": 1,
                    "max_exemptions": 1,
                    "layers": [
                        {
                            "name": "core",
                            "source_dir": "fixture/core",
                            "test_dir": "fixture/tests",
                            "extensions": [".kt"],
                            "ratchet": "scripts/coverage-ratchet.json",
                            "tier": "tier0_pure_core",
                        }
                    ],
                    "suite_overrides": {},
                    "exemptions": {
                        "fixture/core/BetaJni.kt": "JNI wrapper loading libsatellite.so"
                    },
                }
            ),
            encoding="utf-8",
        )
        return enum_path

    def test_generates_deterministic_map_and_check_detects_drift(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            enum_path = self._build_fixture_repo(root)
            out = root / "docs/TEST_MAP.md"

            rc = gtm.main(["--repo-root", str(root), "--enum", str(enum_path), "--out", str(out)])
            self.assertEqual(rc, 0)
            content = out.read_text(encoding="utf-8")
            self.assertIn("AlphaTest.kt", content)
            self.assertIn("BetaJni.kt", content)
            self.assertIn("L >= 92.0%, Br >= 80.0%", content)
            self.assertIn("X-12", content)
            self.assertIn("X-19", content)

            rc_ok = gtm.main(["--repo-root", str(root), "--enum", str(enum_path), "--out", str(out), "--check"])
            self.assertEqual(rc_ok, 0)

            out.write_text(content + "drift\n", encoding="utf-8")
            rc_drift = gtm.main(["--repo-root", str(root), "--enum", str(enum_path), "--out", str(out), "--check"])
            self.assertEqual(rc_drift, 1)

    def test_rejects_unmapped_unit_and_exemption_budget_exceeded(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            enum_path = self._build_fixture_repo(root)
            (root / "fixture/core/Gamma.kt").write_text("fun g() = 0\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Unmapped production unit"):
                gtm.build_test_map(root, enum_path)

            cfg = json.loads(enum_path.read_text(encoding="utf-8"))
            cfg["exemptions"]["fixture/core/Gamma.kt"] = "too many"
            enum_path.write_text(json.dumps(cfg), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "exceeds shrink-only ceiling"):
                gtm.build_test_map(root, enum_path)

    def test_rejects_suite_override_outside_test_dir_or_without_tests(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            enum_path = self._build_fixture_repo(root)
            (root / "fixture/core/Gamma.kt").write_text("fun g() = 0\n", encoding="utf-8")
            (root / "other/FakeTest.kt").parent.mkdir(parents=True, exist_ok=True)
            (root / "other/FakeTest.kt").write_text("@Test fun x() {}\n", encoding="utf-8")
            (root / "fixture/tests/EmptyHelper.kt").write_text("fun helper() = 1\n", encoding="utf-8")

            cfg = json.loads(enum_path.read_text(encoding="utf-8"))
            cfg["suite_overrides"]["fixture/core/Gamma.kt"] = ["other/FakeTest.kt"]
            enum_path.write_text(json.dumps(cfg), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "outside fixture/tests"):
                gtm.build_test_map(root, enum_path)

            cfg["suite_overrides"]["fixture/core/Gamma.kt"] = ["fixture/tests/EmptyHelper.kt"]
            enum_path.write_text(json.dumps(cfg), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "zero test cases"):
                gtm.build_test_map(root, enum_path)


if __name__ == "__main__":
    unittest.main()
