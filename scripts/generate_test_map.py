#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Deterministically generate (or --check) docs/TEST_MAP.md from repo truth. Stdlib only."""

from __future__ import annotations

import argparse
import json
import re
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any

KT_TEST_RE = re.compile(r"@Test\b")
CPP_TEST_RE = re.compile(r"\bTEST(?:_F|_P)?\s*\(")
BENCH_SCENARIO_RE = re.compile(r'\{"(S\d+)"')

HOT_PATHS: list[dict[str, Any]] = [
    {
        "path": "Satellite Input Send (`X-12`: `UsbPoller`, `UiInput` -> `TurnQueue` -> `sendto`)",
        "units": [
            "app/src/main/cpp/send_path.cpp",
            "app/src/main/cpp/slot_table.cpp",
            "app/src/main/cpp/session_table.cpp",
            "app/src/main/cpp/turn_queue.h",
            "app/src/main/cpp/mpmc_ring.h",
            "app/src/main/cpp/gamepad_input.cpp",
            "app/src/main/cpp/wire_encoders.h",
            "app/src/main/cpp/send_counter.h",
        ],
        "lock_suites": ["app/src/test/cpp/lock_laws_test.cpp"],
        "alloc_suites": ["app/src/test/cpp/lock_laws_test.cpp", "app/src/test/cpp/syscall_laws_test.cpp"],
        "bench": ["S1", "S2", "S3", "S4", "S5", "S6", "S7"],
        "guard": "app/src/test/cpp/lock_laws_test.cpp",
        "lanes": "`host-asan`, `host-tsan`, `native-coverage` (MC/DC), `native-armv7`, `Measurements` (`Compare with the merge base`)",
    },
    {
        "path": "USB Direct HID Report Parse & Output (`UsbPoller`, `UsbOutput`)",
        "units": [
            "app/src/main/cpp/usb_parsers.cpp",
            "app/src/main/cpp/usb_hid_descriptor.cpp",
            "app/src/main/cpp/usb_report_pipeline.cpp",
            "app/src/main/cpp/usb_output.cpp",
            "app/src/main/cpp/usb_device_table.h",
        ],
        "lock_suites": ["app/src/test/cpp/lock_laws_test.cpp"],
        "alloc_suites": ["app/src/test/cpp/lock_laws_test.cpp"],
        "bench": ["S1", "S2", "S6", "S7"],
        "guard": "app/src/test/cpp/lock_laws_test.cpp",
        "lanes": "`fuzz_hid_descriptor`, `fuzz_usb_parsers`, `fuzz_corpus_test`, `host-asan`, `host-tsan`, `native-coverage` (MC/DC)",
    },
    {
        "path": "Moonlight Input Send (`X-19`: `MoonlightOutboundRing` -> `MoonlightTurnQueue` -> UDP)",
        "units": [
            "app/src/main/java/com/tinkernorth/dish/core/net/moonlight/MoonlightOutboundRing.kt",
            "app/src/main/java/com/tinkernorth/dish/core/net/moonlight/MoonlightTurnQueue.kt",
            "app/src/main/java/com/tinkernorth/dish/core/net/moonlight/MoonlightHotSealer.kt",
            "app/src/main/java/com/tinkernorth/dish/core/net/moonlight/enet/EnetReliableSlab.kt",
            "app/src/main/java/com/tinkernorth/dish/core/net/moonlight/MoonlightControlSession.kt",
            "app/src/main/cpp/moonlight_control_socket.cpp",
        ],
        "lock_suites": [
            "app/src/test/cpp/moonlight_viewer_laws_test.cpp",
            "app/src/test/java/com/tinkernorth/dish/core/net/moonlight/MoonlightTurnQueueTest.kt",
        ],
        "alloc_suites": [
            "app/src/test/java/com/tinkernorth/dish/core/net/moonlight/MoonlightDirectSendTest.kt",
            "app/src/test/java/com/tinkernorth/dish/hotpath/overlay/PlayInputRouterTest.kt",
        ],
        "bench": ["X-19 (MoonlightDirectSendBenchmarkTest)"],
        "guard": "app/src/test/java/com/tinkernorth/dish/architecture/HotPathAllocationCoverageTest.kt",
        "lanes": "`host-asan`, `host-tsan`, `native-coverage` (MC/DC), `unit-tests` (`-XX:-DoEscapeAnalysis`), `mutation-test`",
    },
    {
        "path": "Satellite Feedback, Heartbeat & Controller Audio Receive (`Receive`, `Feedback`, `Speaker`, `MicCapture`)",
        "units": [
            "app/src/main/cpp/receive_path.cpp",
            "app/src/main/cpp/feedback_queue.cpp",
            "app/src/main/cpp/bridge_queue.cpp",
            "app/src/main/cpp/speaker_queue.cpp",
            "app/src/main/cpp/direct_feedback_router.h",
            "app/src/main/cpp/audio_codec.cpp",
            "app/src/main/cpp/replay_window.h",
        ],
        "lock_suites": ["app/src/test/cpp/lock_laws_test.cpp"],
        "alloc_suites": [
            "app/src/test/cpp/lock_laws_test.cpp",
            "app/src/test/java/com/tinkernorth/dish/hotpath/input/FeedbackRouterTest.kt",
        ],
        "bench": ["S4", "S5", "S6"],
        "guard": "app/src/test/cpp/lock_laws_test.cpp",
        "lanes": "`fuzz_receive_datagram`, `fuzz_corpus_test`, `host-asan`, `host-tsan`, `native-coverage` (MC/DC), `Measurements`",
    },
    {
        "path": "Satellite Screen Video Media Pipeline (`MediaReceiver` -> FEC -> `FrameStore` -> `PictureThread`)",
        "units": [
            "app/src/main/cpp/media_receiver.cpp",
            "app/src/main/cpp/lane_receiver.cpp",
            "app/src/main/cpp/media_crypto.cpp",
            "app/src/main/cpp/shard_rebuild.cpp",
            "app/src/main/cpp/gf256.cpp",
            "app/src/main/cpp/frame_store.cpp",
            "app/src/main/cpp/picture_thread.cpp",
            "app/src/main/cpp/screen_viewer.cpp",
        ],
        "lock_suites": ["app/src/test/cpp/viewer_laws_test.cpp"],
        "alloc_suites": ["app/src/test/cpp/viewer_laws_test.cpp"],
        "bench": ["viewer_laws_test", "media_loopback_test"],
        "guard": "app/src/test/cpp/viewer_laws_test.cpp",
        "lanes": "`fuzz_media_lane`, `fuzz_corpus_test`, `host-asan`, `host-tsan`, `native-coverage` (MC/DC)",
    },
    {
        "path": "Satellite Screen Audio Pipeline (`AudioJitter` -> `SoundDecoder` -> `AudioResampler` -> `SoundThread`)",
        "units": [
            "app/src/main/cpp/audio_jitter.h",
            "app/src/main/cpp/sound_decoder.cpp",
            "app/src/main/cpp/audio_resampler.h",
            "app/src/main/cpp/sound_thread.cpp",
            "app/src/main/cpp/aaudio_sizing.h",
            "app/src/main/cpp/spsc_ring.h",
        ],
        "lock_suites": ["app/src/test/cpp/viewer_laws_test.cpp"],
        "alloc_suites": ["app/src/test/cpp/viewer_laws_test.cpp", "app/src/test/cpp/sound_playback_test.cpp"],
        "bench": ["sound_playback_test", "viewer_laws_test"],
        "guard": "app/src/test/cpp/viewer_laws_test.cpp",
        "lanes": "`fuzz_media_lane`, `host-asan`, `host-tsan`, `native-coverage` (MC/DC)",
    },
    {
        "path": "Moonlight Video & Audio Media Pipeline (`MoonlightViewer` -> RTP Reassemblers -> `MoonlightCrypto`)",
        "units": [
            "app/src/main/cpp/moonlight_viewer.cpp",
            "app/src/main/cpp/moonlight_video_reassembler.cpp",
            "app/src/main/cpp/moonlight_audio_reassembler.cpp",
            "app/src/main/cpp/moonlight_crypto.cpp",
        ],
        "lock_suites": ["app/src/test/cpp/moonlight_viewer_laws_test.cpp"],
        "alloc_suites": ["app/src/test/cpp/moonlight_viewer_laws_test.cpp"],
        "bench": ["moonlight_viewer_laws_test", "moonlight_media_test"],
        "guard": "app/src/test/cpp/moonlight_viewer_laws_test.cpp",
        "lanes": "`fuzz_moonlight_media`, `fuzz_corpus_test`, `host-asan`, `host-tsan`, `native-coverage` (MC/DC)",
    },
    {
        "path": "Kotlin Per-Event Input, Touchpad & Overlay Hot Path (`UiInput` / `hotpath/**`)",
        "units": [
            "app/src/main/java/com/tinkernorth/dish/hotpath/overlay/ScreenMouseTouchEngine.kt",
            "app/src/main/java/com/tinkernorth/dish/hotpath/overlay/ViewportCoordinateMapper.kt",
            "app/src/main/java/com/tinkernorth/dish/hotpath/overlay/PlayInputRouter.kt",
            "app/src/main/java/com/tinkernorth/dish/hotpath/input/PhysicalGamepadRegistry.kt",
            "app/src/main/java/com/tinkernorth/dish/hotpath/input/FeedbackRouter.kt",
        ],
        "lock_suites": [],
        "lock_note": "Lock-free UI/input thread (no locks; JNI handoff covered by `lock_laws_test.cpp`)",
        "alloc_suites": [
            "app/src/test/java/com/tinkernorth/dish/architecture/HotPathAllocationCoverageTest.kt",
            "app/src/test/java/com/tinkernorth/dish/hotpath/overlay/ScreenMouseTouchEngineTest.kt",
        ],
        "bench": ["ThreadAllocationTest (39 Kotlin alloc suites)"],
        "guard": "app/src/test/java/com/tinkernorth/dish/architecture/HotPathAllocationCoverageTest.kt",
        "lanes": "`unit-tests` (`-XX:-DoEscapeAnalysis`), `checkArchitecture`, `mutation-test` (PITest)",
    },
]


@dataclass
class UnitRow:
    unit: str
    suites: list[str]
    test_count: int
    exemption: str


def count_test_cases(path: Path, cache: dict[Path, int]) -> int:
    if path not in cache:
        text = path.read_text(encoding="utf-8", errors="replace")
        if path.suffix in (".cpp", ".cc", ".h"):
            cache[path] = len(CPP_TEST_RE.findall(text))
        else:
            cache[path] = len(KT_TEST_RE.findall(text))
    return cache[path]


def discover_units(repo_root: Path, layer: dict[str, Any]) -> list[str]:
    src = repo_root / layer["source_dir"]
    exts = set(layer["extensions"])
    if not src.exists():
        raise ValueError(f"Layer '{layer['name']}' source_dir does not exist: {layer['source_dir']}")
    return sorted(
        p.relative_to(repo_root).as_posix()
        for p in src.rglob("*")
        if p.is_file() and p.suffix in exts
    )


def discover_test_files(repo_root: Path, test_dir: str, is_cpp: bool) -> list[str]:
    tp = repo_root / test_dir
    if not tp.exists():
        return []
    suffix = ".cpp" if is_cpp else ".kt"
    return sorted(p.relative_to(repo_root).as_posix() for p in tp.rglob(f"*{suffix}") if p.is_file())


def auto_match_suites(unit: str, test_files: list[str], is_cpp: bool) -> list[str]:
    stem = Path(unit).stem
    if is_cpp:
        targets = {f"{stem}_test", f"{stem}_tests"}
    else:
        targets = {f"{stem}Test", f"{stem}PropertyTest", f"{stem}UnitTest", f"{stem}Tests"}
    return [t for t in test_files if Path(t).stem in targets]


def format_floors(tier_cfg: dict[str, Any]) -> str:
    floors = tier_cfg.get("floors", {})
    parts = []
    for key, label in (
        ("line", "L"),
        ("branch", "Br"),
        ("instruction", "I"),
        ("region", "R"),
        ("function", "F"),
        ("mcdc", "MC/DC"),
    ):
        if key in floors:
            parts.append(f"{label} >= {floors[key]:.1f}%")
    return ", ".join(parts) if parts else "-"


def validate_hot_paths(repo_root: Path) -> set[str]:
    bench_file = repo_root / "app/src/test/cpp/send_path_bench.cpp"
    scenarios = set(BENCH_SCENARIO_RE.findall(bench_file.read_text(encoding="utf-8"))) if bench_file.exists() else set()
    for row in HOT_PATHS:
        for rel in row["units"] + row["lock_suites"] + row["alloc_suites"] + [row["guard"]]:
            if not (repo_root / rel).exists():
                raise ValueError(f"Hot-path table references missing file: {rel}")
        for s in row["bench"]:
            if re.fullmatch(r"S\d+", s) and scenarios and s not in scenarios:
                raise ValueError(f"Hot-path table references unknown bench scenario: {s}")
    return scenarios


def build_test_map(repo_root: Path, enum_path: Path) -> str:
    enum_cfg = json.loads(enum_path.read_text(encoding="utf-8"))
    overrides: dict[str, list[str]] = enum_cfg.get("suite_overrides", {})
    exemptions: dict[str, str] = enum_cfg.get("exemptions", {})
    max_exemptions = int(enum_cfg.get("max_exemptions", 0))

    if len(exemptions) > max_exemptions:
        raise ValueError(f"Exemption count {len(exemptions)} exceeds shrink-only ceiling {max_exemptions}")

    ratchet_cache: dict[str, dict[str, Any]] = {}
    bench_scenarios = validate_hot_paths(repo_root)
    count_cache: dict[Path, int] = {}
    all_units: set[str] = set()
    layer_rows: list[tuple[dict[str, Any], list[UnitRow], str, int, int]] = []

    for layer in enum_cfg.get("layers", []):
        ratchet_rel = layer["ratchet"]
        if ratchet_rel not in ratchet_cache:
            ratchet_cache[ratchet_rel] = json.loads((repo_root / ratchet_rel).read_text(encoding="utf-8"))
        tier_cfg = ratchet_cache[ratchet_rel]["tiers"][layer["tier"]]
        floor_text = format_floors(tier_cfg)

        is_cpp = ".cpp" in layer["extensions"] or ".h" in layer["extensions"]
        units = discover_units(repo_root, layer)
        all_units.update(units)
        tfiles = discover_test_files(repo_root, layer["test_dir"], is_cpp=is_cpp)
        rows: list[UnitRow] = []
        unique_suites: set[str] = set()

        for unit in units:
            auto = auto_match_suites(unit, tfiles, is_cpp=is_cpp)
            explicit = overrides.get(unit, [])
            test_root = (repo_root / layer["test_dir"]).resolve()
            for t in explicit:
                tp = (repo_root / t).resolve()
                if not tp.is_file():
                    raise ValueError(f"suite_overrides references missing test file for {unit}: {t}")
                try:
                    tp.relative_to(test_root)
                except ValueError as exc:
                    raise ValueError(
                        f"suite_overrides test file outside {layer['test_dir']} for {unit}: {t}"
                    ) from exc
                if count_test_cases(tp, count_cache) <= 0:
                    raise ValueError(f"suite_overrides test file has zero test cases for {unit}: {t}")
            suites = sorted(set(auto + explicit))
            ex = exemptions.get(unit, "").strip()
            if unit in exemptions and not ex:
                raise ValueError(f"Blank exemption reason for {unit}")
            if suites and unit in exemptions:
                raise ValueError(f"Unit {unit} has both mapped suites and an exemption")
            if not suites and not ex:
                raise ValueError(f"Unmapped production unit: {unit}")
            unique_suites.update(suites)
            tcount = sum(count_test_cases(repo_root / s, count_cache) for s in suites)
            rows.append(UnitRow(unit=unit, suites=suites, test_count=tcount, exemption=ex))

        unique_test_cases = sum(count_test_cases(repo_root / s, count_cache) for s in sorted(unique_suites))
        layer_rows.append((layer, rows, floor_text, len(unique_suites), unique_test_cases))

    for key in sorted(overrides):
        if key not in all_units:
            raise ValueError(f"Stale suite_overrides entry (not an enumerated unit): {key}")
    for key in sorted(exemptions):
        if key not in all_units:
            raise ValueError(f"Stale exemption entry (not an enumerated unit): {key}")

    lines: list[str] = [
        "# Test Map & Hot-Path Verification Matrix (`dish-android`)",
        "",
        "<!-- Generated by scripts/generate_test_map.py. Do not edit by hand. -->",
        "<!-- Regenerate: python3 scripts/generate_test_map.py -->",
        "<!-- CI drift gate: python3 scripts/generate_test_map.py --check -->",
        "",
        "This document is deterministically generated from `scripts/test-enumeration.json`,",
        "`scripts/coverage-ratchet.json`, `scripts/coverage-ratchet-native.json`, `app/src/main/`,",
        "`app/src/test/`, and `app/src/test/cpp/send_path_bench.cpp`.",
        "Measured coverage percentages for each run are published in that CI run's job summary.",
        "",
        "## 1. Layer Summary",
        "",
        "| Layer | Coverage Tier | Units | Mapped | Exempt | Unique Suites | Test Cases | Locked Floors |",
        "| :--- | :--- | ---: | ---: | ---: | ---: | ---: | :--- |",
    ]

    tot_units = tot_mapped = tot_exempt = 0
    all_unique_suites: set[str] = set()
    for layer, rows, floor_text, suite_cnt, case_cnt in layer_rows:
        mapped = sum(1 for r in rows if r.suites)
        exempt = sum(1 for r in rows if r.exemption)
        tot_units += len(rows)
        tot_mapped += mapped
        tot_exempt += exempt
        for r in rows:
            all_unique_suites.update(r.suites)
        lines.append(
            f"| `{layer['name']}` | `{layer['tier']}` | {len(rows)} | {mapped} | {exempt} | {suite_cnt} | {case_cnt} | {floor_text} |"
        )
    tot_cases = sum(count_test_cases(repo_root / s, count_cache) for s in sorted(all_unique_suites))
    lines.append(
        f"| **Total** | - | **{tot_units}** | **{tot_mapped}** | **{tot_exempt}** | **{len(all_unique_suites)}** | **{tot_cases}** | - |"
    )

    bench_list = ", ".join(sorted(bench_scenarios, key=lambda s: int(s[1:]))) if bench_scenarios else "S1–S7"
    lines += [
        "",
        "## 2. Hot-Path Verification Matrix",
        "",
        f"Native host bench scenarios validated against `app/src/test/cpp/send_path_bench.cpp` ({len(bench_scenarios)} streams: {bench_list}).",
        "",
        "| Hot Path & Thread Role | Production Units | Lock Law Suite(s) | Allocation Law Suite(s) | Bench Stream(s) | Static Guard | CI / Sanitizer / Fuzz Lanes |",
        "| :--- | :--- | :--- | :--- | :--- | :--- | :--- |",
    ]
    for hp in HOT_PATHS:
        units_s = ", ".join(f"`{Path(u).name}`" for u in hp["units"])
        locks_s = (
            ", ".join(f"`{Path(s).name}`" for s in hp["lock_suites"])
            if hp["lock_suites"]
            else hp.get("lock_note", "-")
        )
        allocs_s = ", ".join(f"`{Path(s).name}`" for s in hp["alloc_suites"])
        bench_s = ", ".join(f"`{b}`" for b in hp["bench"]) if hp["bench"] else "-"
        guard_s = f"`{Path(hp['guard']).name}`"
        lines.append(
            f"| {hp['path']} | {units_s} | {locks_s} | {allocs_s} | {bench_s} | {guard_s} | {hp['lanes']} |"
        )

    lines += [
        "",
        "## 3. Per-Layer Unit Enumeration",
        "",
        f"Shrink-only exemption budget: **{len(exemptions)} / {max_exemptions}** "
        "(enforced by `app/src/test/java/com/tinkernorth/dish/architecture/TestEnumerationRulesTest.kt`).",
    ]

    for layer, rows, floor_text, _suite_cnt, _case_cnt in layer_rows:
        lines += [
            "",
            f"### `{layer['name']}` (`{layer['source_dir']}`, `{layer['tier']}` — {floor_text})",
            "",
            "| Production Unit | Mapped Test Suite(s) | Tests | Exemption |",
            "| :--- | :--- | ---: | :--- |",
        ]
        for r in rows:
            suites_s = ", ".join(f"`{s}`" for s in r.suites) if r.suites else "-"
            ex_s = r.exemption if r.exemption else "-"
            lines.append(f"| `{r.unit}` | {suites_s} | {r.test_count} | {ex_s} |")

    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Generate or verify docs/TEST_MAP.md.")
    ap.add_argument("--repo-root", type=Path, default=Path("."))
    ap.add_argument("--enum", type=Path, default=Path("scripts/test-enumeration.json"))
    ap.add_argument("--out", type=Path, default=Path("docs/TEST_MAP.md"))
    ap.add_argument("--check", action="store_true", help="Fail if committed docs/TEST_MAP.md differs.")
    args = ap.parse_args(argv)

    root = args.repo_root.resolve()
    enum_path = (args.enum if args.enum.is_absolute() else (root / args.enum)).resolve()
    out_path = (args.out if args.out.is_absolute() else (root / args.out)).resolve()
    rendered = build_test_map(root, enum_path)

    if args.check:
        if not out_path.is_file():
            print(f"::error::{out_path} is missing. Run: python3 scripts/generate_test_map.py", file=sys.stderr)
            return 1
        current = out_path.read_text(encoding="utf-8")
        if current != rendered:
            print(
                f"::error::{out_path.relative_to(root).as_posix()} is out of date. "
                "Run: python3 scripts/generate_test_map.py",
                file=sys.stderr,
            )
            return 1
        print(f"OK: {out_path.relative_to(root).as_posix()} is up to date.")
        return 0

    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(rendered, encoding="utf-8", newline="\n")
    print(f"Wrote {out_path.relative_to(root).as_posix()} ({len(rendered.splitlines())} lines).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
