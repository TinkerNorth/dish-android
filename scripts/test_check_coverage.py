#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Unit tests for scripts/check_coverage.py (Kover/JaCoCo XML + Clang 18 llvm-cov JSON)."""

from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_coverage as cov  # noqa: E402


def sample_kotlin_ratchet() -> dict[str, object]:
    return {
        "schema_version": 1,
        "title": "Kotlin JVM Coverage Gate (`dish-android`)",
        "hysteresis_pct": 0.25,
        "min_diff_lines_for_gate": 4,
        "min_diff_branches_for_gate": 4,
        "auto_ratchet_nudge_delta_pct": 1.0,
        "max_coverage_exclusions": 0,
        "source_prefixes": ["app/src/"],
        "source_roots": ["app/src/main/java", "app/src/github/java", "app/src/donate/java"],
        "scan_roots": ["app/src/main/java", "app/src/github/java", "app/src/donate/java"],
        "exclude_patterns": [
            "^app/src/main/java/com/tinkernorth/dish/bench/",
            "^app/src/main/java/com/tinkernorth/dish/di/",
        ],
        "path_guards": {
            "app/src/main/java/com/tinkernorth/dish/core/": ["line", "branch", "instruction", "function"],
        },
        "tiers": {
            "tier0_pure_core": {
                "include": [
                    "^app/src/main/java/com/tinkernorth/dish/core/",
                    "^app/src/main/java/com/tinkernorth/dish/architecture/",
                    "^app/src/main/java/com/tinkernorth/dish/hotpath/",
                ],
                "exclude": [],
                "floors": {"line": 90.0, "branch": 80.0, "instruction": 90.0, "function": 90.0},
                "north_star": {"line": 95.0, "branch": 90.0, "instruction": 95.0, "function": 95.0},
                "diff_floors": {"line": 90.0, "branch": 85.0},
            },
            "tier1_domain_engine": {
                "include": [
                    "^app/src/main/java/com/tinkernorth/dish/composer/",
                    "^app/src/main/java/com/tinkernorth/dish/repository/",
                    "^app/src/main/java/com/tinkernorth/dish/runtime/",
                ],
                "exclude": [],
                "floors": {"line": 80.0, "branch": 70.0, "function": 80.0},
                "north_star": {"line": 90.0, "branch": 80.0, "function": 90.0},
                "diff_floors": {"line": 80.0, "branch": 75.0},
            },
            "tier2_ui_logic": {
                "include": ["^app/src/main/java/com/tinkernorth/dish/ui/.*(?:ViewModel|Reducer|Parser)\\.kt$"],
                "exclude": [],
                "floors": {"line": 70.0, "branch": 60.0},
                "north_star": {"line": 80.0, "branch": 75.0},
                "diff_floors": {"line": 75.0, "branch": 68.0},
            },
            "tier3_platform_glue": {
                "include": ["^app/src/"],
                "exclude": [],
                "floors": {"line": 20.0},
                "north_star": {"line": 45.0},
                "diff_floors": {},
            },
        },
    }


def sample_jacoco_xml() -> str:
    return """<?xml version="1.0" encoding="UTF-8"?>
<report name="app">
  <package name="com/tinkernorth/dish/core/net">
    <sourcefile name="Wire.kt">
      <line nr="10" mi="0" ci="4" mb="0" cb="2"/>
      <line nr="11" mi="0" ci="4" mb="0" cb="2"/>
      <line nr="12" mi="0" ci="4" mb="0" cb="2"/>
      <line nr="13" mi="0" ci="4" mb="1" cb="1"/>
      <line nr="14" mi="3" ci="0" mb="2" cb="0"/>
      <counter type="INSTRUCTION" missed="3" covered="97"/>
      <counter type="BRANCH" missed="3" covered="17"/>
      <counter type="LINE" missed="4" covered="96"/>
      <counter type="METHOD" missed="1" covered="19"/>
    </sourcefile>
  </package>
  <package name="com/tinkernorth/dish/composer">
    <sourcefile name="SessionReducer.kt">
      <counter type="INSTRUCTION" missed="15" covered="85"/>
      <counter type="BRANCH" missed="5" covered="15"/>
      <counter type="LINE" missed="16" covered="84"/>
      <counter type="METHOD" missed="3" covered="17"/>
    </sourcefile>
  </package>
  <package name="com/tinkernorth/dish/ui/connections">
    <sourcefile name="HostAddressParser.kt">
      <counter type="INSTRUCTION" missed="20" covered="80"/>
      <counter type="BRANCH" missed="6" covered="14"/>
      <counter type="LINE" missed="22" covered="78"/>
      <counter type="METHOD" missed="2" covered="8"/>
    </sourcefile>
  </package>
  <package name="com/tinkernorth/dish/ui/screens">
    <sourcefile name="HomeScreen.kt">
      <counter type="INSTRUCTION" missed="70" covered="30"/>
      <counter type="BRANCH" missed="10" covered="5"/>
      <counter type="LINE" missed="70" covered="30"/>
      <counter type="METHOD" missed="6" covered="4"/>
    </sourcefile>
  </package>
  <package name="com/tinkernorth/dish/bench">
    <sourcefile name="BenchOnly.kt">
      <counter type="LINE" missed="100" covered="0"/>
    </sourcefile>
  </package>
</report>
"""


def sample_native_ratchet() -> dict[str, object]:
    return {
        "schema_version": 1,
        "title": "Native C++ Clang 18 Coverage + MC/DC Gate (`dish-android`)",
        "hysteresis_pct": 0.25,
        "min_diff_lines_for_gate": 4,
        "min_diff_branches_for_gate": 4,
        "auto_ratchet_nudge_delta_pct": 1.0,
        "max_coverage_exclusions": 0,
        "source_prefixes": ["app/src/main/cpp/"],
        "scan_roots": ["app/src/main/cpp"],
        "exclude_patterns": ["^app/src/test/"],
        "path_guards": {
            "app/src/main/cpp/": ["line", "branch", "region", "function", "mcdc"],
        },
        "tiers": {
            "tier0_pure_core": {
                "include": ["^app/src/main/cpp/gamepad_input\\.cpp$"],
                "exclude": [],
                "floors": {"line": 90.0, "branch": 80.0, "region": 85.0, "function": 90.0, "mcdc": 70.0},
                "north_star": {"line": 95.0, "branch": 90.0, "region": 90.0, "function": 95.0, "mcdc": 80.0},
                "diff_floors": {"line": 90.0, "branch": 85.0},
            },
            "tier1_domain_engine": {
                "include": ["^app/src/main/cpp/send_path\\.cpp$"],
                "exclude": [],
                "floors": {"line": 80.0, "branch": 70.0, "function": 80.0},
                "north_star": {"line": 90.0, "branch": 80.0, "function": 90.0},
                "diff_floors": {"line": 80.0, "branch": 75.0},
            },
        },
    }


def make_llvm_entry(
    filename: str,
    lines: tuple[int, int],
    regions: tuple[int, int],
    functions: tuple[int, int],
    branches: tuple[int, int],
    mcdc: tuple[int, int],
    segments: list[list[object]] | None = None,
    branch_records: list[list[object]] | None = None,
) -> dict[str, object]:
    return {
        "filename": filename,
        "summary": {
            "lines": {"covered": lines[0], "count": lines[1]},
            "regions": {"covered": regions[0], "count": regions[1]},
            "functions": {"covered": functions[0], "count": functions[1]},
            "branches": {"covered": branches[0], "count": branches[1]},
            "mcdc": {"covered": mcdc[0], "count": mcdc[1]},
        },
        "segments": segments or [],
        "branches": branch_records or [],
    }


class CheckCoverageTests(unittest.TestCase):
    def test_xml_kover_jacoco_tiers_and_bootstrap(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            xml_path = root / "report.xml"
            xml_path.write_text(sample_jacoco_xml(), encoding="utf-8")
            ratchet = sample_kotlin_ratchet()
            files = cov.load_xml_coverage(xml_path, root, source_roots=ratchet["source_roots"])
            report = cov.evaluate(files, ratchet, root)
            self.assertTrue(report["ok"], report["errors"])
            self.assertEqual(report["tiers"]["tier0_pure_core"]["metrics"]["line"]["pct"], 96.0)
            self.assertEqual(report["tiers"]["tier0_pure_core"]["metrics"]["branch"]["pct"], 85.0)
            boot = cov.bootstrap_ratchet(report, ratchet)
            self.assertEqual(boot["tiers"]["tier0_pure_core"]["floors"]["line"], 95.5)
            md = cov.render_markdown(report)
            self.assertIn("tier0_pure_core", md)
            self.assertIn("Instruction", md)

    def test_xml_pr_diff_line_and_branch_enforcement(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            xml_path = root / "report.xml"
            xml_path.write_text(sample_jacoco_xml(), encoding="utf-8")
            ratchet = sample_kotlin_ratchet()
            files = cov.load_xml_coverage(xml_path, root, source_roots=ratchet["source_roots"])

            # Lines 10..14: 4/5 lines (80% < 90%) and 7/10 branches (70% < 85%).
            changed, deleted = cov.parse_unified_diff(
                "+++ b/app/src/main/java/com/tinkernorth/dish/core/net/Wire.kt\n@@ -1,0 +10,5 @@\n"
            )
            fail_rep = cov.evaluate(files, ratchet, root, changed_lines=changed, net_deleted=deleted)
            self.assertFalse(fail_rep["ok"])
            self.assertTrue(any("PR diff coverage for 'tier0_pure_core' line" in e for e in fail_rep["errors"]))
            self.assertTrue(any("PR diff coverage for 'tier0_pure_core' branch" in e for e in fail_rep["errors"]))

            # Lines 10..13: 4/4 lines (100%) and 7/8 branches (87.5% >= 85%).
            changed_ok, deleted_ok = cov.parse_unified_diff(
                "+++ b/app/src/main/java/com/tinkernorth/dish/core/net/Wire.kt\n@@ -1,0 +10,4 @@\n"
            )
            ok_rep = cov.evaluate(files, ratchet, root, changed_lines=changed_ok, net_deleted=deleted_ok)
            self.assertTrue(ok_rep["ok"], ok_rep["errors"])

    def test_llvm_cov_mcdc_and_unclassified_detection(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            raw = {
                "data": [
                    {
                        "files": [
                            make_llvm_entry(
                                f"{root.as_posix()}/app/src/main/cpp/gamepad_input.cpp",
                                lines=(95, 100),
                                regions=(90, 100),
                                functions=(19, 20),
                                branches=(42, 50),
                                mcdc=(15, 20),
                                segments=[
                                    [20, 1, 5, True, True, False],
                                    [21, 1, 5, True, True, False],
                                    [22, 1, 5, True, True, False],
                                    [23, 1, 0, True, True, False],
                                ],
                                branch_records=[
                                    [20, 5, 20, 20, 5, 5, 0, 0, 4],
                                    [21, 5, 21, 20, 5, 0, 0, 0, 4],
                                ],
                            ),
                            make_llvm_entry(
                                f"{root.as_posix()}/app/src/main/cpp/send_path.cpp",
                                lines=(84, 100),
                                regions=(80, 100),
                                functions=(17, 20),
                                branches=(30, 40),
                                mcdc=(0, 0),
                            ),
                        ]
                    }
                ]
            }
            cov_path = root / "native.json"
            cov_path.write_text(json.dumps(raw), encoding="utf-8")
            ratchet = sample_native_ratchet()
            files = cov.load_llvm_cov(cov_path, root)
            report = cov.evaluate(files, ratchet, root)
            self.assertTrue(report["ok"], report["errors"])
            self.assertEqual(report["tiers"]["tier0_pure_core"]["metrics"]["mcdc"]["pct"], 75.0)

            # Adding an unclassified first-party C++ file fails loudly.
            files.append(
                cov.FileCoverage(
                    path="app/src/main/cpp/orphan.cpp",
                    metrics={
                        "line": cov.Counts(10, 10),
                        "branch": cov.Counts(2, 2),
                        "instruction": cov.Counts(0, 0),
                        "region": cov.Counts(10, 10),
                        "function": cov.Counts(1, 1),
                        "mcdc": cov.Counts(0, 0),
                    },
                )
            )
            bad = cov.evaluate(files, ratchet, root)
            self.assertFalse(bad["ok"])
            self.assertTrue(any("Unclassified first-party files" in e and "orphan.cpp" in e for e in bad["errors"]))

    def test_mcdc_zero_count_fails_path_guard_and_tier_floor(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            raw = {
                "data": [
                    {
                        "files": [
                            make_llvm_entry(
                                f"{root.as_posix()}/app/src/main/cpp/gamepad_input.cpp",
                                lines=(95, 100),
                                regions=(90, 100),
                                functions=(19, 20),
                                branches=(42, 50),
                                mcdc=(0, 0),
                            ),
                            make_llvm_entry(
                                f"{root.as_posix()}/app/src/main/cpp/send_path.cpp",
                                lines=(84, 100),
                                regions=(80, 100),
                                functions=(17, 20),
                                branches=(30, 40),
                                mcdc=(0, 0),
                            ),
                        ]
                    }
                ]
            }
            cov_path = root / "native.json"
            cov_path.write_text(json.dumps(raw), encoding="utf-8")
            report = cov.evaluate(cov.load_llvm_cov(cov_path, root), sample_native_ratchet(), root)
            self.assertFalse(report["ok"])
            self.assertTrue(any("mcdc.count == 0" in e for e in report["errors"]))

    def test_delete_only_hysteresis(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            xml_path = root / "report.xml"
            xml_path.write_text(sample_jacoco_xml(), encoding="utf-8")
            ratchet = sample_kotlin_ratchet()
            # SessionReducer line is 84.0%; floor 84.2% is within 0.25% hysteresis.
            ratchet["tiers"]["tier1_domain_engine"]["floors"]["line"] = 84.2
            files = cov.load_xml_coverage(xml_path, root, source_roots=ratchet["source_roots"])
            no_del = cov.evaluate(files, ratchet, root, changed_lines={}, net_deleted={})
            self.assertFalse(no_del["ok"])
            with_del = cov.evaluate(
                files,
                ratchet,
                root,
                changed_lines={},
                net_deleted={"app/src/main/java/com/tinkernorth/dish/composer/SessionReducer.kt": 3},
            )
            self.assertTrue(with_del["ok"], with_del["errors"])

    def test_anti_gaming_exclusion_scanner_rejects_all_markers(self) -> None:
        markers = [
            "// LCOV_EXCL_START",
            "// GCOVR_EXCL_LINE",
            "// llvm-cov-excl",
            "@CoverageIgnore",
            "// coverage:disable",
        ]
        for marker in markers:
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                src = root / "app" / "src" / "main" / "java" / "com" / "tinkernorth" / "dish" / "core"
                src.mkdir(parents=True)
                (src / "Sneaky.kt").write_text(f"fun f() {{ {marker} }}\n", encoding="utf-8")
                xml_path = root / "report.xml"
                xml_path.write_text(sample_jacoco_xml(), encoding="utf-8")
                ratchet = sample_kotlin_ratchet()
                files = cov.load_xml_coverage(xml_path, root, source_roots=ratchet["source_roots"])
                rep = cov.evaluate(files, ratchet, root)
                self.assertFalse(rep["ok"], f"marker not caught: {marker}")
                self.assertTrue(any("Coverage exclusion markers" in e for e in rep["errors"]))

    def test_cli_summary_out_json_and_exit_codes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            xml_path = root / "report.xml"
            xml_path.write_text(sample_jacoco_xml(), encoding="utf-8")
            ratchet = sample_kotlin_ratchet()
            ratchet_path = root / "ratchet.json"
            ratchet_path.write_text(json.dumps(ratchet), encoding="utf-8")
            md_path = root / "summary.md"
            out_json = root / "out" / "cov.json"
            rc = cov.main(
                [
                    "--jacoco",
                    str(xml_path),
                    "--ratchet",
                    str(ratchet_path),
                    "--repo-root",
                    str(root),
                    "--summary-md",
                    str(md_path),
                    "--out-json",
                    str(out_json),
                ]
            )
            self.assertEqual(rc, 0)
            self.assertTrue(md_path.is_file() and "tier0_pure_core" in md_path.read_text(encoding="utf-8"))
            self.assertTrue(json.loads(out_json.read_text(encoding="utf-8"))["ok"])

            ratchet["tiers"]["tier0_pure_core"]["floors"]["line"] = 99.5
            ratchet_path.write_text(json.dumps(ratchet), encoding="utf-8")
            rc_fail = cov.main(
                ["--kover", str(xml_path), "--ratchet", str(ratchet_path), "--repo-root", str(root)]
            )
            self.assertEqual(rc_fail, 1)


if __name__ == "__main__":
    unittest.main()
