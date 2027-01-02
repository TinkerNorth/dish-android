#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""CI-blocking coverage gate for Kotlin (Kover/JaCoCo XML) and C++ (Clang 18 llvm-cov JSON).

Zero-dependency Python 3 stdlib only. Enforces:
  - 4-tier architecture-aligned Line/Branch/Instruction/Region/Function/MC/DC floors
  - Monotone ratchet with delete-only hysteresis and ratchet-up notices
  - Per-PR diff line & branch/region coverage via `git diff --unified=0`
  - First-party file classification completeness (no silent unmapped files)
  - Zero-count & path_guards assertions (catches missing flags / omitted binaries)
  - Anti-gaming exclusion scanner (`max_coverage_exclusions: 0`)
  - Markdown summary table written to `--summary-md` (`$GITHUB_STEP_SUMMARY`)
"""

from __future__ import annotations

import argparse
import json
import math
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

METRICS = ("line", "branch", "instruction", "region", "function", "mcdc")
LLVM_SUMMARY_KEY = {
    "line": "lines",
    "region": "regions",
    "function": "functions",
    "branch": "branches",
    "mcdc": "mcdc",
}
XML_COUNTER_KEY = {
    "LINE": "line",
    "BRANCH": "branch",
    "INSTRUCTION": "instruction",
    "METHOD": "function",
}
EXCLUSION_RE = re.compile(
    r"(?:LCOV_EXCL|GCOVR_EXCL|llvm-cov-excl|coverage\s*:\s*(?:disable|ignore)|@CoverageIgnore|ExcludeFromCodeCoverage|@[A-Za-z0-9_.]*Generated\b)",
    re.IGNORECASE,
)
HUNK_RE = re.compile(r"^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@")
SCAN_EXTS = {".kt", ".java", ".c", ".cc", ".cpp", ".h", ".hpp"}


@dataclass
class Counts:
    covered: int = 0
    count: int = 0

    def add(self, covered: int, count: int) -> None:
        self.covered += covered
        self.count += count

    @property
    def pct(self) -> float:
        return (self.covered / self.count * 100.0) if self.count > 0 else 0.0

    def as_dict(self) -> dict[str, Any]:
        return {"covered": self.covered, "count": self.count, "pct": round(self.pct, 2)}


@dataclass
class FileCoverage:
    path: str
    metrics: dict[str, Counts]
    segments: list[list[Any]] = field(default_factory=list)
    branches: list[list[Any]] = field(default_factory=list)
    line_hits: dict[int, bool] = field(default_factory=dict)
    branch_hits: dict[int, tuple[int, int]] = field(default_factory=dict)


def round_down_half(value: float) -> float:
    return math.floor(max(0.0, value) * 2.0) / 2.0


def normalize_path(raw: str, repo_root: Path) -> str:
    posix = raw.replace("\\", "/")
    root = repo_root.resolve().as_posix().rstrip("/") + "/"
    candidates = [root, "/private" + root]
    # Handle WSL /mnt/<drive>/... paths mapped onto a Windows repo_root like D:/...
    if len(root) >= 3 and root[1:3] == ":/":
        candidates.append(f"/mnt/{root[0].lower()}/{root[3:]}")
    for prefix in candidates:
        if posix.startswith(prefix):
            return posix[len(prefix) :]
        if posix.lower().startswith(prefix.lower()):
            return posix[len(prefix) :]
    for marker in ("/app/src/", "/scripts/", "/tools/"):
        idx = posix.find(marker)
        if idx >= 0:
            return posix[idx + 1 :]
    return posix.lstrip("./")


def compile_res(patterns: list[str]) -> list[re.Pattern[str]]:
    return [re.compile(p) for p in patterns]


def matches_any(path: str, patterns: list[re.Pattern[str]]) -> bool:
    return any(p.search(path) for p in patterns)


def empty_metrics() -> dict[str, Counts]:
    return {m: Counts() for m in METRICS}


def load_llvm_cov(path: Path, repo_root: Path) -> list[FileCoverage]:
    payload = json.loads(path.read_text(encoding="utf-8"))
    data = payload.get("data") or []
    if not data:
        raise ValueError("llvm-cov JSON has empty 'data' array")
    by_path: dict[str, FileCoverage] = {}
    for entry in data:
        for fobj in entry.get("files") or []:
            rel = normalize_path(fobj["filename"], repo_root)
            sec = fobj.get("summary") or {}
            segs = fobj.get("segments") or []
            brs = fobj.get("branches") or []
            metrics = empty_metrics()
            for m, key in LLVM_SUMMARY_KEY.items():
                obj = sec.get(key) or {}
                metrics[m] = Counts(int(obj.get("covered", 0)), int(obj.get("count", 0)))
            if rel in by_path:
                for m in METRICS:
                    by_path[rel].metrics[m].add(metrics[m].covered, metrics[m].count)
                by_path[rel].segments.extend(segs)
                by_path[rel].branches.extend(brs)
            else:
                by_path[rel] = FileCoverage(path=rel, metrics=metrics, segments=segs, branches=brs)
    return [by_path[k] for k in sorted(by_path)]


def resolve_jvm_source_path(
    pkg_name: str,
    source_name: str,
    repo_root: Path,
    source_roots: list[str],
) -> str:
    pkg = pkg_name.strip("/")
    rel_suffix = f"{pkg}/{source_name}" if pkg else source_name
    for sr in source_roots:
        clean_sr = sr.strip("/")
        candidate = repo_root / clean_sr / rel_suffix
        if candidate.is_file():
            return f"{clean_sr}/{rel_suffix}"
    default_sr = source_roots[0].strip("/") if source_roots else "app/src/main/java"
    return f"{default_sr}/{rel_suffix}"


def load_xml_coverage(
    path: Path,
    repo_root: Path,
    source_roots: list[str] | None = None,
) -> list[FileCoverage]:
    roots = source_roots or [
        "app/src/main/java",
        "app/src/github/java",
        "app/src/donate/java",
        "app/src/play/java",
        "app/src/amazon/java",
        "app/src/storeUpdates/java",
    ]
    tree = ET.parse(path)
    root_el = tree.getroot()
    if root_el.tag != "report":
        raise ValueError(f"Expected JaCoCo/Kover XML <report> root, got <{root_el.tag}>")

    by_path: dict[str, FileCoverage] = {}
    for pkg_el in root_el.findall("package"):
        pkg_name = pkg_el.attrib.get("name", "")
        for sf_el in pkg_el.findall("sourcefile"):
            sf_name = sf_el.attrib.get("name", "")
            if not sf_name:
                continue
            rel = resolve_jvm_source_path(pkg_name, sf_name, repo_root, roots)
            metrics = empty_metrics()
            for counter in sf_el.findall("counter"):
                ctype = counter.attrib.get("type", "")
                if ctype in XML_COUNTER_KEY:
                    missed = int(counter.attrib.get("missed", 0))
                    covered = int(counter.attrib.get("covered", 0))
                    metrics[XML_COUNTER_KEY[ctype]].add(covered, missed + covered)
            line_hits: dict[int, bool] = {}
            branch_hits: dict[int, tuple[int, int]] = {}
            for line_el in sf_el.findall("line"):
                nr = int(line_el.attrib["nr"])
                mi = int(line_el.attrib.get("mi", 0))
                ci = int(line_el.attrib.get("ci", 0))
                mb = int(line_el.attrib.get("mb", 0))
                cb = int(line_el.attrib.get("cb", 0))
                if mi + ci > 0:
                    line_hits[nr] = line_hits.get(nr, False) or (ci > 0)
                if mb + cb > 0:
                    prev_c, prev_t = branch_hits.get(nr, (0, 0))
                    branch_hits[nr] = (prev_c + cb, prev_t + mb + cb)
            if rel in by_path:
                existing = by_path[rel]
                for m in METRICS:
                    existing.metrics[m].add(metrics[m].covered, metrics[m].count)
                for nr, hit in line_hits.items():
                    existing.line_hits[nr] = existing.line_hits.get(nr, False) or hit
                for nr, (c, t) in branch_hits.items():
                    pc, pt = existing.branch_hits.get(nr, (0, 0))
                    existing.branch_hits[nr] = (pc + c, pt + t)
            else:
                by_path[rel] = FileCoverage(
                    path=rel,
                    metrics=metrics,
                    line_hits=line_hits,
                    branch_hits=branch_hits,
                )
    return [by_path[k] for k in sorted(by_path)]


def build_tier_matchers(
    ratchet: dict[str, Any],
) -> tuple[list[str], list[re.Pattern[str]], dict[str, tuple[list[re.Pattern[str]], list[re.Pattern[str]]]]]:
    prefixes = ratchet.get("source_prefixes") or ["app/src/"]
    excludes = compile_res(ratchet.get("exclude_patterns", []))
    tiers = {
        name: (compile_res(cfg.get("include", [])), compile_res(cfg.get("exclude", [])))
        for name, cfg in ratchet.get("tiers", {}).items()
    }
    return prefixes, excludes, tiers


def classify_path_tier(
    path: str,
    prefixes: list[str],
    excludes: list[re.Pattern[str]],
    tiers: dict[str, tuple[list[re.Pattern[str]], list[re.Pattern[str]]]],
) -> tuple[bool, str | None]:
    """Return (is_tracked_first_party, matched_tier_name_or_None)."""
    if not any(path.startswith(p) for p in prefixes):
        return False, None
    if matches_any(path, excludes):
        return False, None
    for name, (inc, exc) in tiers.items():
        if matches_any(path, inc) and not matches_any(path, exc):
            return True, name
    return True, None


def assign_tiers(
    files: list[FileCoverage],
    ratchet: dict[str, Any],
) -> tuple[dict[str, list[FileCoverage]], list[str]]:
    prefixes, excludes, tiers = build_tier_matchers(ratchet)
    bucketed: dict[str, list[FileCoverage]] = {name: [] for name in tiers}
    unmatched: list[str] = []
    for fc in files:
        tracked, tier_name = classify_path_tier(fc.path, prefixes, excludes, tiers)
        if not tracked:
            continue
        if tier_name is not None:
            bucketed[tier_name].append(fc)
        else:
            unmatched.append(fc.path)
    return bucketed, unmatched


def aggregate(files: list[FileCoverage]) -> dict[str, Counts]:
    totals = empty_metrics()
    for fc in files:
        for m in METRICS:
            totals[m].add(fc.metrics[m].covered, fc.metrics[m].count)
    return totals


def parse_unified_diff(diff_text: str) -> tuple[dict[str, set[int]], dict[str, int]]:
    changed: dict[str, set[int]] = {}
    net_deleted: dict[str, int] = {}
    old_path: str | None = None
    new_path: str | None = None
    for line in diff_text.splitlines():
        if line.startswith("diff --git "):
            old_path = None
            new_path = None
        elif line.startswith("--- a/"):
            old_path = line[6:].strip()
        elif line.startswith("--- /dev/null"):
            old_path = None
        elif line.startswith("+++ b/"):
            new_path = line[6:].strip()
        elif line.startswith("+++ /dev/null"):
            new_path = None
        elif line.startswith("@@ "):
            m = HUNK_RE.match(line)
            if not m:
                continue
            old_c = int(m.group(2)) if m.group(2) is not None else 1
            new_s = int(m.group(3))
            new_c = int(m.group(4)) if m.group(4) is not None else 1
            if new_path and new_c > 0:
                changed.setdefault(new_path, set()).update(range(new_s, new_s + new_c))
            if new_path is None and old_path is not None:
                # Whole-file deletion (+++ /dev/null): credit all removed lines to old_path.
                net_deleted[old_path] = net_deleted.get(old_path, 0) + old_c
            elif new_path is not None and (old_path is None or old_path == new_path):
                # In-place edit or new file: signed net deleted (old_c - new_c; negative on net additions).
                net_deleted[new_path] = net_deleted.get(new_path, 0) + (old_c - new_c)
            elif new_path is not None and old_path is not None and old_path != new_path:
                # Rename/move between paths: credit removals to old_path and additions to new_path.
                net_deleted[old_path] = net_deleted.get(old_path, 0) + old_c
                net_deleted[new_path] = net_deleted.get(new_path, 0) - new_c
    return changed, net_deleted


def git_diff_changes(repo_root: Path, diff_base: str) -> tuple[dict[str, set[int]], dict[str, int]]:
    proc = subprocess.run(
        ["git", "diff", "--unified=0", f"{diff_base}...HEAD"],
        cwd=repo_root,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"git diff failed ({diff_base}...HEAD): {proc.stderr.strip()}")
    return parse_unified_diff(proc.stdout)


def extract_llvm_line_and_region_hits(
    segments: list[list[Any]],
    branches: list[list[Any]],
) -> tuple[dict[int, int], dict[int, list[bool]], dict[int, tuple[int, int]]]:
    line_counts: dict[int, int] = {}
    region_hits: dict[int, list[bool]] = {}
    prev_ln: int | None = None
    act_has, act_cnt, act_gap = False, 0, False
    for seg in segments:
        if len(seg) < 6:
            continue
        ln = int(seg[0])
        cnt = int(seg[2])
        has_c = bool(seg[3])
        is_entry = bool(seg[4])
        is_gap = bool(seg[5])
        if prev_ln is not None and act_has and not act_gap:
            for mid in range(prev_ln + 1, ln):
                line_counts[mid] = max(line_counts.get(mid, -1), act_cnt)
        if has_c and not is_gap:
            line_counts[ln] = max(line_counts.get(ln, -1), cnt)
            if is_entry:
                region_hits.setdefault(ln, []).append(cnt > 0)
        prev_ln, act_has, act_cnt, act_gap = ln, has_c, cnt, is_gap

    branch_hits: dict[int, tuple[int, int]] = {}
    for br in branches:
        # Clang llvm-cov branch record: [l1, c1, l2, c2, true_cnt, false_cnt, file_id, exp_id, kind]
        if len(br) < 6:
            continue
        if len(br) >= 7 and int(br[6]) != 0:
            continue
        ln = int(br[0])
        t_hit = 1 if int(br[4]) > 0 else 0
        f_hit = 1 if int(br[5]) > 0 else 0
        pc, pt = branch_hits.get(ln, (0, 0))
        branch_hits[ln] = (pc + t_hit + f_hit, pt + 2)
    return line_counts, region_hits, branch_hits


def compute_diff_coverage(
    bucketed: dict[str, list[FileCoverage]],
    changed: dict[str, set[int]],
    net_deleted: dict[str, int],
    ratchet: dict[str, Any],
) -> tuple[dict[str, dict[str, Counts]], dict[str, int]]:
    prefixes, excludes, tiers = build_tier_matchers(ratchet)
    tier_net_del: dict[str, int] = {tier: 0 for tier in bucketed}
    for rel_path, delta in net_deleted.items():
        tracked, tier_name = classify_path_tier(rel_path, prefixes, excludes, tiers)
        if tracked and tier_name in tier_net_del:
            tier_net_del[tier_name] += delta

    diff_totals: dict[str, dict[str, Counts]] = {}
    for tier, files in bucketed.items():
        lc, bc, rc = Counts(), Counts(), Counts()
        for fc in files:
            lines = changed.get(fc.path)
            if not lines:
                continue
            if fc.line_hits or fc.branch_hits:
                for ln in lines:
                    if ln in fc.line_hits:
                        lc.add(1 if fc.line_hits[ln] else 0, 1)
                    if ln in fc.branch_hits:
                        cov_b, tot_b = fc.branch_hits[ln]
                        bc.add(cov_b, tot_b)
            elif fc.segments or fc.branches:
                lcounts, rhits, bhits = extract_llvm_line_and_region_hits(fc.segments, fc.branches)
                for ln in lines:
                    if ln in lcounts:
                        lc.add(1 if lcounts[ln] > 0 else 0, 1)
                    for hit in rhits.get(ln, ()):
                        rc.add(1 if hit else 0, 1)
                    if ln in bhits:
                        cov_b, tot_b = bhits[ln]
                        bc.add(cov_b, tot_b)
        diff_totals[tier] = {"line": lc, "branch": bc, "region": rc}
    return diff_totals, tier_net_del


def scan_coverage_exclusions(
    repo_root: Path,
    scan_roots: list[str],
    exclude_patterns: list[str],
) -> list[str]:
    excludes = compile_res(exclude_patterns)
    hits: list[str] = []
    for root_rel in scan_roots:
        src = repo_root / root_rel
        if not src.exists():
            continue
        for p in sorted(src.rglob("*")):
            if not p.is_file() or p.suffix not in SCAN_EXTS:
                continue
            rel = p.relative_to(repo_root).as_posix()
            if matches_any(rel, excludes):
                continue
            for lineno, text in enumerate(p.read_text(encoding="utf-8", errors="replace").splitlines(), 1):
                if EXCLUSION_RE.search(text):
                    hits.append(f"{rel}:{lineno}: {text.strip()}")
    return hits


def check_path_guards(files: list[FileCoverage], ratchet: dict[str, Any]) -> list[str]:
    errors: list[str] = []
    for prefix, reqs in ratchet.get("path_guards", {}).items():
        matched = [f for f in files if f.path.startswith(prefix)]
        if not matched:
            errors.append(f"path_guard failed: zero measured files matched '{prefix}'")
            continue
        agg = aggregate(matched)
        for metric in reqs:
            if agg[metric].count <= 0:
                errors.append(
                    f"path_guard failed: '{prefix}' reported {metric}.count == 0 (binary omitted or flag missing)"
                )
    return errors


def evaluate(
    files: list[FileCoverage],
    ratchet: dict[str, Any],
    repo_root: Path,
    changed_lines: dict[str, set[int]] | None = None,
    net_deleted: dict[str, int] | None = None,
) -> dict[str, Any]:
    errors: list[str] = []
    notices: list[str] = []
    bucketed, unmatched = assign_tiers(files, ratchet)
    if unmatched:
        errors.append(f"Unclassified first-party files ({len(unmatched)}): {', '.join(unmatched[:20])}")

    errors.extend(check_path_guards(files, ratchet))

    scan_roots = ratchet.get("scan_roots") or ratchet.get("source_prefixes") or ["app/src/main"]
    excl_hits = scan_coverage_exclusions(repo_root, scan_roots, ratchet.get("exclude_patterns", []))
    max_excl = int(ratchet.get("max_coverage_exclusions", 0))
    if len(excl_hits) > max_excl:
        errors.append(f"Coverage exclusion markers found ({len(excl_hits)} > {max_excl}): {'; '.join(excl_hits[:10])}")

    hyst = float(ratchet.get("hysteresis_pct", 0.25))
    nudge = float(ratchet.get("auto_ratchet_nudge_delta_pct", 1.0))
    min_diff = int(ratchet.get("min_diff_lines_for_gate", 10))
    min_diff_br = int(ratchet.get("min_diff_branches_for_gate", 6))
    diff_totals, tier_del = (
        compute_diff_coverage(bucketed, changed_lines, net_deleted or {}, ratchet)
        if changed_lines is not None
        else ({}, {})
    )

    tier_results: dict[str, dict[str, Any]] = {}
    for name, cfg in ratchet.get("tiers", {}).items():
        tfiles = bucketed[name]
        agg = aggregate(tfiles)
        if agg["line"].count == 0:
            errors.append(f"Tier '{name}' has 0 measured lines")
        floors = cfg.get("floors", {})
        dfloors = cfg.get("diff_floors", {})
        for metric, floor in floors.items():
            c = agg[metric]
            if c.count == 0:
                errors.append(f"Tier '{name}' floor requires '{metric}', but {metric}.count == 0")
            elif c.pct < floor:
                if tier_del.get(name, 0) > 0 and c.pct >= floor - hyst:
                    notices.append(
                        f"Tier '{name}' {metric} {c.pct:.2f}% within {hyst:.2f}% hysteresis after deleting lines"
                    )
                else:
                    errors.append(
                        f"Tier '{name}' {metric} coverage {c.pct:.2f}% ({c.covered}/{c.count}) < floor {floor:.2f}%"
                    )
            elif c.pct >= floor + nudge and round_down_half(c.pct - 0.5) > floor:
                notices.append(
                    f"Ratchet opportunity: '{name}' {metric} is {c.pct:.2f}% "
                    f"(floor {floor:.2f}%, suggest {round_down_half(c.pct - 0.5):.1f}%)"
                )
        if changed_lines is not None:
            for metric, dfloor in dfloors.items():
                dc = diff_totals[name][metric]
                threshold = min_diff_br if metric == "branch" else min_diff
                if dc.count >= threshold and dc.pct < dfloor:
                    errors.append(
                        f"PR diff coverage for '{name}' {metric} is {dc.pct:.2f}% "
                        f"({dc.covered}/{dc.count}) < diff floor {dfloor:.2f}%"
                    )
        tier_results[name] = {
            "file_count": len(tfiles),
            "metrics": {m: agg[m].as_dict() for m in METRICS if agg[m].count > 0},
            "floors": floors,
            "north_star": cfg.get("north_star", {}),
            "diff": {m: diff_totals[name][m].as_dict() for m in ("line", "branch", "region")}
            if name in diff_totals
            else {},
            "diff_floors": dfloors,
        }

    lowest = [
        row
        for tier_name in ("tier0_pure_core", "tier1_domain_engine")
        for row in sorted(
            (
                {
                    "tier": tier_name,
                    "path": fc.path,
                    "line_pct": round(fc.metrics["line"].pct, 2),
                    "branch_pct": round(fc.metrics["branch"].pct, 2) if fc.metrics["branch"].count else None,
                    "uncovered_lines": fc.metrics["line"].count - fc.metrics["line"].covered,
                }
                for fc in bucketed.get(tier_name, [])
                if fc.metrics["line"].count > 0
            ),
            key=lambda r: (r["line_pct"], -r["uncovered_lines"], r["path"]),
        )[:10]
    ]

    return {
        "ok": not errors,
        "title": ratchet.get("title", "Code Coverage Gate (`dish-android`)"),
        "errors": errors,
        "notices": notices,
        "tiers": tier_results,
        "lowest_tier0_tier1": lowest,
        "files": {
            fc.path: {m: fc.metrics[m].as_dict() for m in METRICS if fc.metrics[m].count > 0}
            for tf in bucketed.values()
            for fc in tf
        },
    }


def render_markdown(report: dict[str, Any]) -> str:
    present_metrics = [
        m for m in METRICS if any(m in info["metrics"] for info in report["tiers"].values())
    ]
    headers = {
        "line": "Line (Floor / Goal)",
        "branch": "Branch (Floor / Goal)",
        "instruction": "Instruction (Floor / Goal)",
        "region": "Region (Floor / Goal)",
        "function": "Function (Floor / Goal)",
        "mcdc": "MC/DC (Floor / Goal)",
    }
    cols = ["Tier", "Files"] + [headers[m] for m in present_metrics]
    align = [":---", "---:"] + [":---"] * len(present_metrics)
    lines = [
        f"## {report['title']}",
        "",
        "| " + " | ".join(cols) + " |",
        "| " + " | ".join(align) + " |",
    ]
    for name, info in report["tiers"].items():
        ms, fl, ns = info["metrics"], info["floors"], info["north_star"]
        row_cells = [f"`{name}`", str(info["file_count"])]
        for m in present_metrics:
            if m not in ms:
                row_cells.append("-")
                continue
            fstr = f"{fl[m]:.1f}%" if m in fl else "-"
            nstr = f"{ns[m]:.1f}%" if m in ns else "-"
            row_cells.append(f"**{ms[m]['pct']:.2f}%** ({fstr} / {nstr})")
        lines.append("| " + " | ".join(row_cells) + " |")

    if any(info["diff"] for info in report["tiers"].values()):
        lines += [
            "",
            "### PR Diff Coverage",
            "",
            "| Tier | Changed Lines | Diff Line (Floor) | Diff Branch (Floor) |",
            "| :--- | ---: | :--- | :--- |",
        ]
        for name, info in report["tiers"].items():
            d = info["diff"]
            if not d:
                continue
            df = info["diff_floors"]
            lc, bc = d["line"], d["branch"]
            lt = f"{lc['pct']:.2f}% ({lc['covered']}/{lc['count']})" if lc["count"] else "n/a"
            bt = f"{bc['pct']:.2f}% ({bc['covered']}/{bc['count']})" if bc["count"] else "n/a"
            lf = f"{df['line']:.1f}%" if "line" in df else "-"
            bf = f"{df['branch']:.1f}%" if "branch" in df else "-"
            lines.append(f"| `{name}` | {lc['count']} | {lt} ({lf}) | {bt} ({bf}) |")

    if report["lowest_tier0_tier1"]:
        lines += [
            "",
            "### Lowest-Covered Tier 0 / Tier 1 Files",
            "",
            "| Tier | File | Line % | Branch % | Uncovered Lines |",
            "| :--- | :--- | ---: | ---: | ---: |",
        ]
        for r in report["lowest_tier0_tier1"]:
            br_s = f"{r['branch_pct']:.2f}%" if r["branch_pct"] is not None else "-"
            lines.append(
                f"| `{r['tier']}` | `{r['path']}` | {r['line_pct']:.2f}% | {br_s} | {r['uncovered_lines']} |"
            )

    if report["errors"]:
        lines += ["", "### Gate Failures", ""] + [f"- {e}" for e in report["errors"]]
    return "\n".join(lines) + "\n"


def bootstrap_ratchet(report: dict[str, Any], ratchet: dict[str, Any]) -> dict[str, Any]:
    updated = json.loads(json.dumps(ratchet))
    for name, cfg in updated.get("tiers", {}).items():
        measured = report["tiers"][name]["metrics"]
        cfg["floors"] = {
            m: round_down_half(measured[m]["pct"] - 0.5)
            for m in cfg.get("floors", {})
            if m in measured
        }
    return updated


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Enforce dish-android Kotlin/C++ coverage ratchet and PR diff gate.")
    src_group = ap.add_mutually_exclusive_group(required=True)
    src_group.add_argument("--kover", type=Path, help="Path to Kover/JaCoCo XML coverage report")
    src_group.add_argument("--jacoco", type=Path, help="Path to JaCoCo XML coverage report")
    src_group.add_argument("--llvm-cov", type=Path, help="Path to llvm-cov export JSON report")
    ap.add_argument("--ratchet", required=True, type=Path)
    ap.add_argument("--repo-root", type=Path, default=Path("."))
    ap.add_argument("--diff-base", default="")
    ap.add_argument("--summary-md", default="")
    ap.add_argument("--out-json", default="")
    ap.add_argument("--bootstrap", action="store_true")
    args = ap.parse_args(argv)

    root = args.repo_root.resolve()
    ratchet = json.loads(args.ratchet.read_text(encoding="utf-8"))
    if args.llvm_cov is not None:
        files = load_llvm_cov(args.llvm_cov, root)
    else:
        xml_path = args.kover if args.kover is not None else args.jacoco
        assert xml_path is not None
        files = load_xml_coverage(xml_path, root, source_roots=ratchet.get("source_roots"))

    changed, deleted = git_diff_changes(root, args.diff_base) if args.diff_base else (None, None)
    report = evaluate(files, ratchet, root, changed_lines=changed, net_deleted=deleted)
    md = render_markdown(report)
    print(md)
    for notice in report["notices"]:
        print(f"::notice::{notice}")
    if args.summary_md:
        with Path(args.summary_md).open("a", encoding="utf-8") as fh:
            fh.write("\n" + md)
    if args.out_json:
        out = Path(args.out_json)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(report, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    if args.bootstrap:
        print(json.dumps(bootstrap_ratchet(report, ratchet), indent=2))
        return 0
    for err in report["errors"]:
        print(f"::error::{err}", file=sys.stderr)
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
