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
FILE_JVM_NAME_RE = re.compile(
    r'^\s*@file\s*:\s*(?:kotlin\.jvm\.)?JvmName\s*\(\s*"([^"]+)"\s*\)',
    re.MULTILINE,
)
ANN_NAME_RE = re.compile(r"^@[A-Za-z_][A-Za-z0-9_.]*")
TOP_TYPE_RE = re.compile(
    r"^(?:(?:public|internal|private|sealed|data|value|enum|abstract|open|final|annotation|inner|inline|expect|actual|fun)\s+)*"
    r"(?:class|interface|object)\s+([A-Za-z_][A-Za-z0-9_]*)"
)
TOP_FUN_OR_PROP_RE = re.compile(
    r"^(?:(?:public|internal|private|inline|suspend|const|operator|infix|tailrec|external|lateinit|expect|actual)\s+)*"
    r"(?:fun|val|var)\s+"
)


def _strip_leading_annotations(line: str) -> str:
    """Strip zero or more same-line Kotlin annotations (e.g. `@JvmInline`, `@Deprecated(...)`) from a top-level line."""
    s = line
    while s.startswith("@") and not re.match(r"^@file\s*:", s):
        m = ANN_NAME_RE.match(s)
        if not m:
            break
        idx = m.end()
        if idx < len(s) and s[idx] == "(":
            depth = 0
            in_str = False
            escaped = False
            closed = False
            while idx < len(s):
                ch = s[idx]
                if in_str:
                    if escaped:
                        escaped = False
                    elif ch == "\\":
                        escaped = True
                    elif ch == '"':
                        in_str = False
                else:
                    if ch == '"':
                        in_str = True
                    elif ch == "(":
                        depth += 1
                    elif ch == ")":
                        depth -= 1
                        if depth == 0:
                            idx += 1
                            closed = True
                            break
                idx += 1
            if not closed:
                return ""
        if idx < len(s) and s[idx] not in (" ", "\t"):
            break
        s = s[idx:].lstrip(" \t")
    return s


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
    jvm_name_match = FILE_JVM_NAME_RE.search(text)
    facade_name = jvm_name_match.group(1) if jvm_name_match else f"{file_path.stem}Kt"

    globs: list[str] = []
    seen: set[str] = set()
    has_top_fun_or_prop = False

    def add(pattern: str) -> None:
        if pattern not in seen:
            seen.add(pattern)
            globs.append(pattern)

    for raw_line in text.splitlines():
        if not raw_line or raw_line[0] in (" ", "\t"):
            continue
        stripped = _strip_leading_annotations(raw_line)
        if not stripped:
            continue
        type_match = TOP_TYPE_RE.match(stripped)
        if type_match:
            add(f"{pkg}.{type_match.group(1)}*")
            continue
        if TOP_FUN_OR_PROP_RE.match(stripped):
            has_top_fun_or_prop = True

    if has_top_fun_or_prop or not globs:
        add(f"{pkg}.{facade_name}*")
    return globs


def git_changed_files(repo_root: Path, diff_base: str) -> list[str]:
    proc = subprocess.run(
        ["git", "diff", "--name-only", "--diff-filter=ACMR", f"{diff_base}...HEAD"],
        cwd=repo_root,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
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
