#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Resolve PITest --targetClasses globs for PR-changed Kotlin files in core/, composer/, and hotpath/."""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from pathlib import Path

TARGET_PREFIXES = (
    "app/src/main/java/com/tinkernorth/dish/core/",
    "app/src/main/java/com/tinkernorth/dish/composer/",
    "app/src/main/java/com/tinkernorth/dish/hotpath/",
)

EXCLUDED_PATTERNS = (
    re.compile(r"^app/src/main/java/com/tinkernorth/dish/core/jni/"),
    re.compile(r"^app/src/main/java/com/tinkernorth/dish/hotpath/audio/SpeakerAudioBridge\.kt$"),
    re.compile(r"^app/src/main/java/com/tinkernorth/dish/hotpath/input/BluetoothGamepadBridge\.kt$"),
    re.compile(r"^app/src/main/java/com/tinkernorth/dish/hotpath/input/FeedbackBridge\.kt$"),
    re.compile(r"^app/src/main/java/com/tinkernorth/dish/hotpath/input/MicMuteBridge\.kt$"),
    re.compile(r"^app/src/main/java/com/tinkernorth/dish/hotpath/input/MoonlightGamepadBridge\.kt$"),
    re.compile(r"^app/src/main/java/com/tinkernorth/dish/hotpath/input/RumbleBridge\.kt$"),
    re.compile(r"^app/src/main/java/com/tinkernorth/dish/hotpath/input/SteamBleBridge\.kt$"),
    re.compile(r"^app/src/main/java/com/tinkernorth/dish/hotpath/overlay/GamepadActivityHost\.kt$"),
    re.compile(r"^app/src/main/java/com/tinkernorth/dish/hotpath/overlay/PadTouchpadCapture\.kt$"),
)

PACKAGE_RE = re.compile(r"^\s*package\s+([A-Za-z0-9_.]+)", re.MULTILINE)
TOP_TYPE_RE = re.compile(
    r"^(?:(?:public|internal|private|sealed|data|value|enum|abstract|open|final|annotation|inner|inline)\s+)*"
    r"(?:class|interface|object)\s+([A-Za-z_][A-Za-z0-9_]*)",
    re.MULTILINE,
)
TOP_FUN_OR_PROP_RE = re.compile(
    r"^(?:(?:public|internal|private|inline|suspend|const|operator|infix|tailrec|external)\s+)*"
    r"(?:fun|val|var)\s+",
    re.MULTILINE,
)


def is_eligible_source(rel_posix: str) -> bool:
    if not rel_posix.endswith(".kt"):
        return False
    if not any(rel_posix.startswith(p) for p in TARGET_PREFIXES):
        return False
    return not any(rx.search(rel_posix) for rx in EXCLUDED_PATTERNS)


def extract_target_globs(file_path: Path) -> list[str]:
    text = file_path.read_text(encoding="utf-8", errors="replace")
    pkg_match = PACKAGE_RE.search(text)
    if not pkg_match:
        return []
    pkg = pkg_match.group(1)
    globs: list[str] = []
    seen: set[str] = set()

    def add(pattern: str) -> None:
        if pattern not in seen:
            seen.add(pattern)
            globs.append(pattern)

    for m in TOP_TYPE_RE.finditer(text):
        add(f"{pkg}.{m.group(1)}*")
    if TOP_FUN_OR_PROP_RE.search(text) or not globs:
        add(f"{pkg}.{file_path.stem}Kt*")
    return globs


def git_changed_files(repo_root: Path, diff_base: str) -> list[str]:
    proc = subprocess.run(
        ["git", "diff", "--name-only", "--diff-filter=ACMR", f"{diff_base}...HEAD"],
        cwd=repo_root,
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"git diff failed ({diff_base}...HEAD): {proc.stderr.strip()}")
    return [line.strip().replace("\\", "/") for line in proc.stdout.splitlines() if line.strip()]


def resolve_targets(repo_root: Path, rel_paths: list[str]) -> tuple[list[str], list[str]]:
    matched_files: list[str] = []
    globs: list[str] = []
    seen_globs: set[str] = set()
    for rel in sorted(set(p.replace("\\", "/") for p in rel_paths)):
        if not is_eligible_source(rel):
            continue
        full = repo_root / rel
        if not full.is_file():
            continue
        matched_files.append(rel)
        for g in extract_target_globs(full):
            if g not in seen_globs:
                seen_globs.add(g)
                globs.append(g)
    return matched_files, globs


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Resolve PITest target class globs for PR-changed Kotlin files.")
    ap.add_argument("--repo-root", type=Path, default=Path("."))
    ap.add_argument("--diff-base", default="")
    ap.add_argument("--files", nargs="*", default=None)
    ap.add_argument("--format", choices=("comma", "json"), default="comma")
    args = ap.parse_args(argv)

    root = args.repo_root.resolve()
    if args.files is not None:
        rel_paths = list(args.files)
    elif args.diff_base:
        rel_paths = git_changed_files(root, args.diff_base)
    else:
        print("Either --diff-base or --files must be provided", file=sys.stderr)
        return 2

    matched_files, globs = resolve_targets(root, rel_paths)
    if args.format == "json":
        print(json.dumps({"files": matched_files, "target_classes": globs}, indent=2))
    else:
        print(",".join(globs))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
