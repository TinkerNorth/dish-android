#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
#
# Two builds of the native send-path bench (app/src/test/cpp/send_path_bench.cpp) take turns on
# one machine, and the later one is judged by what the turns show. measurements.yml runs it on a
# pull request with the merge base's bench and the head's; a runner is too unlike the next one
# for a number from another run to say anything.
#
#   scripts/measurements-compare.py run --base <bench> --head <bench> --turns <dir>
#       [--rounds 15] [--secs 0.5] [--mic-hz 50]
#   scripts/measurements-compare.py judge --turns <dir> [--min-rise 0.10]
#
# `run` starts each bench once a round, the two in alternating order, and keeps every JSON.
# `judge` takes each row's median latency from every round and fails a row whose head medians lie
# above the base's beyond the spread both show: the middle halves of the two do not touch, and
# the rise is at least --min-rise.
#
# Exit codes: 0 no row rose, 1 a row rose, 2 the turns could not be run or read.

import argparse
import json
import math
import os
import statistics
import subprocess
import sys
from pathlib import Path

SIDES = ("base", "head")
DEFAULT_ROUNDS = 15
DEFAULT_SECS = 0.5
DEFAULT_MIN_RISE = 0.10
MIN_ROUNDS = 10
RUN_TIMEOUT_S = 300


class CompareError(Exception):
    """The turns could not be run, or do not add up to a comparison."""


def run_turns(benches: dict[str, Path], turns: Path, rounds: int, secs: float,
              mic_hz: int | None = None) -> None:
    if rounds < MIN_ROUNDS:
        raise CompareError(f"--rounds {rounds} is below minimum {MIN_ROUNDS}")
    turns.mkdir(parents=True, exist_ok=True)
    for number in range(rounds):
        order = SIDES if number % 2 == 0 else SIDES[::-1]
        for side in order:
            out = turns / f"{side}-{number:02d}.json"
            command = [str(benches[side]), "--secs", f"{secs:g}", "--reps", "1"]
            if mic_hz is not None:
                command += ["--mic-hz", str(mic_hz)]
            command += ["--json", str(out)]
            done = subprocess.run(command, capture_output=True, text=True, check=False,
                                  timeout=RUN_TIMEOUT_S)
            if done.returncode != 0:
                raise CompareError(f"round {number}: the {side} bench exited with "
                                   f"{done.returncode}\n{done.stdout[-2000:]}{done.stderr[-2000:]}")
        print(f"round {number + 1} of {rounds} done", flush=True)


def reject_non_finite(token: str) -> None:
    raise ValueError(f"non-finite JSON constant: {token}")


def positive_latency(raw: object, field: str) -> float:
    if isinstance(raw, bool):
        raise ValueError(f"{field} must be a number, not bool")
    value = float(raw)
    if not math.isfinite(value) or value <= 0.0:
        raise ValueError(f"{field} must be finite and > 0, got {raw!r}")
    return value


def read_side(turns: Path, side: str) -> dict[tuple[str, str], list[dict]]:
    files = sorted(turns.glob(f"{side}-*.json"))
    if len(files) < MIN_ROUNDS:
        raise CompareError(f"{len(files)} {side} rounds in {turns}, and it takes {MIN_ROUNDS}")
    rows: dict[tuple[str, str], list[dict]] = {}
    for path in files:
        try:
            data = json.loads(path.read_text(encoding="utf-8"), parse_constant=reject_non_finite)
            if not isinstance(data, dict) or not isinstance(data["rows"], list):
                raise TypeError("rows must be a list")
            seen_in_file: set[tuple[str, str]] = set()
            for row in data["rows"]:
                scenario, stream = row["scenario"], row["stream"]
                if not isinstance(scenario, str) or not isinstance(stream, str):
                    raise TypeError("scenario and stream must be strings")
                key = (scenario, stream)
                if key in seen_in_file:
                    raise ValueError(f"duplicate row {' '.join(key)}")
                seen_in_file.add(key)
                rows.setdefault(key, []).append({
                    "p50": positive_latency(row["p50Us"], "p50Us"),
                    "p99": positive_latency(row["p99Us"], "p99Us"),
                })
        except (OSError, ValueError, KeyError, TypeError) as error:
            raise CompareError(f"{path.name} is not bench output: {error!r}") from error
    if not rows:
        raise CompareError(f"{side} rounds in {turns} contain no rows")
    partial = sorted(" ".join(key) for key, found in rows.items() if len(found) != len(files))
    if partial:
        raise CompareError(
            f"{side} rounds in {turns} are missing rows in one or more rounds: "
            f"{', '.join(partial)}"
        )
    return rows


def quarter(values: list[float], share: float) -> float:
    ordered = sorted(values)
    return ordered[max(0, math.ceil(share * len(ordered)) - 1)]


def summary_of(rounds: list[dict]) -> dict:
    medians = [turn["p50"] for turn in rounds]
    return {"median": statistics.median(medians), "low": quarter(medians, 0.25),
            "high": quarter(medians, 0.75),
            "p99": statistics.median(turn["p99"] for turn in rounds)}


def judge_row(base: list[dict], head: list[dict], min_rise: float) -> dict:
    was, now = summary_of(base), summary_of(head)
    beyond_the_spread = now["low"] > was["high"]
    enough = now["median"] >= was["median"] * (1 + min_rise)
    return {"was": was, "now": now, "rose": beyond_the_spread and enough,
            "change": now["median"] / was["median"] - 1 if was["median"] > 0 else 0.0}


def compare(turns: Path, min_rise: float,
            allow_removed: bool = False) -> tuple[dict[tuple[str, str], dict], list[str]]:
    base, head = read_side(turns, "base"), read_side(turns, "head")
    missing = sorted(" ".join(key) for key in set(base) - set(head))
    if missing and not allow_removed:
        raise CompareError(f"head is missing base row(s) in {turns}: {', '.join(missing)}")
    shared = sorted(set(base) & set(head))
    if not shared:
        raise CompareError(f"the two benches in {turns} share no row")
    apart = sorted(" ".join(key) for key in set(base) ^ set(head))
    return {key: judge_row(base[key], head[key], min_rise) for key in shared}, apart


def spread(side: dict) -> str:
    return f"{side['median']:.1f} ({side['low']:.1f} to {side['high']:.1f})"


def markdown(rows: dict[tuple[str, str], dict], apart: list[str], min_rise: float) -> str:
    rose = [key for key, row in rows.items() if row["rose"]]
    verdict = f"FAIL: {len(rose)} of {len(rows)} medians rose." if rose else \
        f"PASS: none of {len(rows)} medians rose."
    lines = ["## Input latency against the merge base", "",
             f"{verdict} Both builds took turns on this runner; microseconds from enqueue to the "
             "return of sendto. A median fails when the middle half of the head's rounds lies "
             f"above the middle half of the base's by {min_rise:.0%} or more.",
             "", "| scenario | stream | base p50 (middle half) | head p50 (middle half) | change "
             "| base p99 | head p99 | |", "| --- | --- | ---: | ---: | ---: | ---: | ---: | --- |"]
    for (scenario, stream), row in rows.items():
        lines.append(f"| {scenario} | {stream} | {spread(row['was'])} | {spread(row['now'])} | "
                     f"{row['change']:+.0%} | {row['was']['p99']:.1f} | {row['now']['p99']:.1f} | "
                     f"{'ROSE' if row['rose'] else ''} |")
    if apart:
        lines += ["", f"Only one of the two benches has: {', '.join(apart)}."]
    return "\n".join(lines) + "\n"


def judge(turns: Path, min_rise: float, allow_removed: bool = False) -> int:
    rows, apart = compare(turns, min_rise, allow_removed=allow_removed)
    text = markdown(rows, apart, min_rise)
    print(text)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8", newline="\n") as out:
            out.write(text)
    for (scenario, stream), row in rows.items():
        if row["rose"]:
            print(f"::error title=Input latency rose::{scenario} {stream}: the median went from "
                  f"{spread(row['was'])} to {spread(row['now'])} us")
    return 1 if any(row["rose"] for row in rows.values()) else 0


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    turns = commands.add_parser("run")
    turns.add_argument("--base", type=Path, required=True)
    turns.add_argument("--head", type=Path, required=True)
    turns.add_argument("--turns", type=Path, required=True)
    turns.add_argument("--rounds", type=int, default=DEFAULT_ROUNDS)
    turns.add_argument("--secs", type=float, default=DEFAULT_SECS)
    turns.add_argument("--mic-hz", type=int, default=None)
    verdict = commands.add_parser("judge")
    verdict.add_argument("--turns", type=Path, required=True)
    verdict.add_argument("--min-rise", type=float, default=DEFAULT_MIN_RISE)
    verdict.add_argument("--allow-removed", action="store_true")
    return parser.parse_args(argv)


def main(argv: list[str]) -> int:
    args = parse_args(argv)
    try:
        if args.command == "judge":
            return judge(args.turns, args.min_rise, allow_removed=args.allow_removed)
        run_turns({"base": args.base, "head": args.head}, args.turns, args.rounds, args.secs,
                  mic_hz=args.mic_hz)
        return 0
    except (CompareError, OSError, subprocess.TimeoutExpired) as error:
        print(f"::error title=Measurements comparison::{error}")
        return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
