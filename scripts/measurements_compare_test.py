#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
#
# Tests scripts/measurements-compare.py with rounds in the shape
# app/src/test/cpp/send_path_bench.cpp writes, and `run` with a stand-in bench.
#
#   python3 -m unittest discover -s scripts -p 'measurements_compare_test.py' -t scripts

import contextlib
import importlib.util
import io
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent / "measurements-compare.py"
SPEC = importlib.util.spec_from_file_location("measurements_compare", SCRIPT)
compare = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(compare)

# Fifteen medians as a runner gives them for one build: 5.0 to 6.4 us.
QUIET = [5.0 + step / 10 for step in range(15)]


def row(scenario: str, stream: str, p50: float) -> dict:
    return {"scenario": scenario, "stream": stream, "p50Us": p50, "p99Us": p50 * 2}


def write_round(turns: Path, side: str, number: int, rows: list[dict]) -> None:
    turns.mkdir(parents=True, exist_ok=True)
    (turns / f"{side}-{number:02d}.json").write_text(json.dumps({"rows": rows}), encoding="utf-8")


def run(*args: str) -> tuple[int, str]:
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        code = compare.main(list(args))
    return code, out.getvalue()


# Writes its side's median into the JSON the comparison asks for, and its turn into a shared log.
FAKE_BENCH = """#!{python}
import json, sys
args = dict(zip(sys.argv[1::2], sys.argv[2::2]))
with open({log!r}, "a") as log: log.write({side!r} + " " + args["--secs"] + "\\n")
rows = [{{"scenario": "S1", "stream": "A", "p50Us": {p50}, "p99Us": 9.0}}]
with open(args["--json"], "w") as out: json.dump({{"rows": rows}}, out)
sys.exit({code})
"""


class MeasurementsCompareTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.turns = self.root / "turns"
        os.environ.pop("GITHUB_STEP_SUMMARY", None)

    def tearDown(self) -> None:
        self.tmp.cleanup()

    def judge(self, *extra: str) -> tuple[int, str]:
        return run("judge", "--turns", str(self.turns), *extra)

    def write(self, base: list[float], head: list[float]) -> None:
        for side, medians in (("base", base), ("head", head)):
            for number, p50 in enumerate(medians):
                write_round(self.turns, side, number, [row("S1", "A", p50)])

    def test_the_same_medians_pass(self) -> None:
        self.write(QUIET, QUIET)
        code, out = self.judge()
        self.assertEqual(code, 0)
        self.assertIn("PASS: none of 1 medians rose", out)

    def test_a_median_beyond_the_spread_fails_and_is_named(self) -> None:
        self.write(QUIET, [p50 * 3 for p50 in QUIET])
        code, out = self.judge()
        self.assertEqual(code, 1)
        self.assertIn("::error title=Input latency rose::S1 A: the median went from "
                      "5.7 (5.3 to 6.1) to 17.1 (15.9 to 18.3) us", out)

    def test_a_rise_inside_the_spread_passes(self) -> None:
        self.write(QUIET, [p50 + 0.7 for p50 in QUIET])
        code, out = self.judge()
        self.assertEqual(code, 0)
        self.assertIn("+12%", out)

    def test_a_rise_too_small_to_stop_a_change_passes_however_steady_it_is(self) -> None:
        self.write([10.0] * 15, [10.9] * 15)
        self.assertEqual(self.judge()[0], 0)
        self.assertEqual(self.judge("--min-rise", "0.05")[0], 1)

    def test_a_few_wild_rounds_neither_fail_a_change_nor_hide_one(self) -> None:
        wild = [90.0, 80.0, 70.0]
        self.write(QUIET, QUIET[:12] + wild)
        self.assertEqual(self.judge()[0], 0)
        self.write(QUIET[:12] + wild, [p50 * 2 for p50 in QUIET])
        self.assertEqual(self.judge()[0], 1)

    def test_a_faster_head_passes(self) -> None:
        self.write([p50 * 3 for p50 in QUIET], QUIET)
        code, out = self.judge()
        self.assertEqual(code, 0)
        self.assertIn("-67%", out)

    def test_one_risen_row_among_many_fails(self) -> None:
        for number, p50 in enumerate(QUIET):
            write_round(self.turns, "base", number, [row("S1", "A", p50), row("S6", "UI", p50)])
            write_round(self.turns, "head", number,
                        [row("S1", "A", p50), row("S6", "UI", p50 * 2)])
        code, out = self.judge()
        self.assertEqual(code, 1)
        self.assertIn("FAIL: 1 of 2 medians rose", out)
        self.assertNotIn("S1 A:", out)

    def test_a_row_only_head_has_is_named_and_not_judged(self) -> None:
        for number, p50 in enumerate(QUIET):
            write_round(self.turns, "base", number, [row("S1", "A", p50)])
            write_round(self.turns, "head", number,
                        [row("S1", "A", p50), row("S8", "B", p50 * 9)])
        code, out = self.judge()
        self.assertEqual(code, 0)
        self.assertIn("Only one of the two benches has: S8 B.", out)

    def test_too_few_rounds_are_an_error_not_a_pass(self) -> None:
        self.write(QUIET[:9], QUIET[:9])
        code, out = self.judge()
        self.assertEqual(code, 2)
        self.assertIn("9 base rounds", out)
        self.assertIn("takes 10", out)

    def test_dropped_base_row_is_an_error_unless_allowed(self) -> None:
        for number, p50 in enumerate(QUIET):
            write_round(self.turns, "base", number, [row("S1", "A", p50), row("S7", "A", p50)])
            write_round(self.turns, "head", number, [row("S1", "A", p50)])
        code, out = self.judge()
        self.assertEqual(code, 2)
        self.assertIn("missing base row", out)
        self.assertIn("S7 A", out)
        self.assertEqual(self.judge("--allow-removed")[0], 0)

    def test_renamed_base_row_is_an_error(self) -> None:
        for number, p50 in enumerate(QUIET):
            write_round(self.turns, "base", number, [row("S1", "A", p50), row("S7", "A", p50)])
            write_round(self.turns, "head", number, [row("S1", "A", p50), row("S7", "X", p50)])
        code, out = self.judge()
        self.assertEqual(code, 2)
        self.assertIn("S7 A", out)

    def test_partial_round_missing_a_row_is_an_error(self) -> None:
        for number, p50 in enumerate(QUIET):
            write_round(self.turns, "base", number, [row("S1", "A", p50), row("S6", "UI", p50)])
            head_rows = [row("S1", "A", p50)] if number == 7 else [
                row("S1", "A", p50), row("S6", "UI", p50)
            ]
            write_round(self.turns, "head", number, head_rows)
        code, out = self.judge()
        self.assertEqual(code, 2)
        self.assertIn("missing rows in one or more rounds", out)
        self.assertIn("S6 UI", out)

    def test_duplicate_row_in_one_round_cannot_mask_a_missing_round(self) -> None:
        for number, p50 in enumerate(QUIET):
            write_round(self.turns, "base", number, [row("S1", "A", p50), row("S6", "UI", p50)])
            if number == 0:
                head_rows = [row("S1", "A", p50), row("S6", "UI", p50), row("S6", "UI", p50)]
            elif number == 1:
                head_rows = [row("S1", "A", p50)]
            else:
                head_rows = [row("S1", "A", p50), row("S6", "UI", p50)]
            write_round(self.turns, "head", number, head_rows)
        code, out = self.judge()
        self.assertEqual(code, 2)
        self.assertIn("duplicate row S6 UI", out)

    def test_non_finite_and_non_positive_latencies_are_an_error(self) -> None:
        bad_payloads = [
            '{"rows": [{"scenario": "S1", "stream": "A", "p50Us": NaN, "p99Us": 10.0}]}',
            '{"rows": [{"scenario": "S1", "stream": "A", "p50Us": Infinity, "p99Us": 10.0}]}',
            '{"rows": [{"scenario": "S1", "stream": "A", "p50Us": 5.0, "p99Us": -Infinity}]}',
            '{"rows": [{"scenario": "S1", "stream": "A", "p50Us": 0.0, "p99Us": 10.0}]}',
            '{"rows": [{"scenario": "S1", "stream": "A", "p50Us": -1.5, "p99Us": 10.0}]}',
            '{"rows": [{"scenario": "S1", "stream": "A", "p50Us": 5.0, "p99Us": 0.0}]}',
            '{"rows": [{"scenario": "S1", "stream": "A", "p50Us": true, "p99Us": 10.0}]}',
        ]
        for payload in bad_payloads:
            with self.subTest(payload=payload):
                self.write(QUIET, QUIET)
                (self.turns / "head-04.json").write_text(payload, encoding="utf-8")
                code, out = self.judge()
                self.assertEqual(code, 2)
                self.assertIn("head-04.json", out)

    def test_benches_without_a_shared_row_are_an_error(self) -> None:
        for number, p50 in enumerate(QUIET):
            write_round(self.turns, "base", number, [row("S1", "A", p50)])
            write_round(self.turns, "head", number, [row("S2", "A", p50)])
        self.assertEqual(self.judge()[0], 2)
        self.assertEqual(self.judge("--allow-removed")[0], 2)

    def test_a_file_that_is_not_bench_output_is_an_error(self) -> None:
        self.write(QUIET, QUIET)
        (self.turns / "head-03.json").write_text("{}", encoding="utf-8")
        code, out = self.judge()
        self.assertEqual(code, 2)
        self.assertIn("head-03.json", out)

    def test_the_verdict_is_added_to_the_job_summary(self) -> None:
        self.write(QUIET, QUIET)
        summary = self.root / "summary.md"
        summary.write_text("before\n", encoding="utf-8")
        os.environ["GITHUB_STEP_SUMMARY"] = str(summary)
        self.judge()
        written = summary.read_text(encoding="utf-8")
        self.assertTrue(written.startswith("before\n## Input latency against the merge base"))

    def fake(self, side: str, p50: float, code: int = 0) -> Path:
        path = self.root / f"bench-{side}"
        path.write_text(FAKE_BENCH.format(python=sys.executable, log=str(self.root / "log"),
                                          side=side, p50=p50, code=code), encoding="utf-8")
        path.chmod(0o755)
        return path

    def turns_of(self, base: Path, head: Path, rounds: int) -> tuple[int, str]:
        return run("run", "--base", str(base), "--head", str(head), "--turns", str(self.turns),
                   "--rounds", str(rounds))

    def test_run_rejects_fewer_than_min_rounds(self) -> None:
        code, out = self.turns_of(self.root / "missing-base", self.root / "missing-head", 9)
        self.assertEqual(code, 2)
        self.assertIn("below minimum 10", out)

    @unittest.skipIf(os.name == "nt", "the stand-in bench is a script with a shebang")
    def test_the_two_benches_take_turns_in_alternating_order(self) -> None:
        code, _ = self.turns_of(self.fake("base", 5.0), self.fake("head", 15.0), 10)
        self.assertEqual(code, 0)
        turns = [line.split() for line in (self.root / "log").read_text().splitlines()]
        self.assertEqual([side for side, _ in turns], ["base", "head", "head", "base"] * 5)
        self.assertEqual({secs for _, secs in turns}, {"0.5"})
        self.assertEqual(self.judge()[0], 1)

    @unittest.skipIf(os.name == "nt", "the stand-in bench is a script with a shebang")
    def test_a_bench_that_fails_ends_the_comparison(self) -> None:
        code, out = self.turns_of(self.fake("base", 5.0), self.fake("head", 5.0, code=1), 10)
        self.assertEqual(code, 2)
        self.assertIn("round 0: the head bench exited with 1", out)


if __name__ == "__main__":
    unittest.main()
