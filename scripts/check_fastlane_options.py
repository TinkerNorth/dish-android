#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Every option a workflow passes to `fastlane supply` is one the installed fastlane has.

The three workflows that talk to Google Play (release.yml, play-listing.yml, play-promote.yml) run
only with the Play credentials, so a pull request never runs their `fastlane supply` lines. This
reads those lines and asks the fastlane that Gemfile.lock installs for the options its supply tool
takes: an option it does not know, or one it marks deprecated, fails here, on the pull request that
changed the workflow or bumped fastlane, instead of at the next tag.

    python3 scripts/check_fastlane_options.py     # needs `bundle exec` to work (setup-fastlane)

What it cannot show is the upload itself. "Play Listing Sync" with validate_only (its default) runs
supply against the Play API with the real credentials and commits nothing.
"""
import json
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WORKFLOWS = ROOT / ".github/workflows"
SUPPLY = "fastlane supply"
OPTION = re.compile(r"(?<![\w-])--([a-z][a-z0-9_]*)")
YAML_TO_JSON = (
    'require "date"; require "yaml"; require "json"; '
    "puts JSON.generate(YAML.safe_load(STDIN.read, permitted_classes: [Date, Time]))"
)
LIST_OPTIONS = (
    'require "fastlane"; require "supply"; '
    'Supply::Options.available_options.each { |o| puts [o.key, o.deprecated ? "deprecated" : "current"].join(" ") }'
)


def parse_workflow_yaml(workflow_text):
    """Parse a workflow YAML document using Ruby stdlib YAML.safe_load (0 PyYAML on CI)."""
    ruby = shutil.which("ruby")
    if ruby:
        out = subprocess.run(
            [ruby, "-e", YAML_TO_JSON],
            input=workflow_text,
            check=True,
            capture_output=True,
            text=True,
        )
        return json.loads(out.stdout)
    # Local fallback only when ruby is absent (e.g. Windows dev hosts without Ruby on PATH).
    import yaml  # noqa: PLC0415

    return yaml.safe_load(workflow_text)


def steps(workflow_text):
    """The `run` scripts of every step across all jobs in a workflow YAML document."""
    doc = parse_workflow_yaml(workflow_text)
    if not isinstance(doc, dict):
        return []
    jobs = doc.get("jobs")
    if not isinstance(jobs, dict):
        return []
    scripts = []
    for job in jobs.values():
        if not isinstance(job, dict):
            continue
        for step in job.get("steps") or ():
            if isinstance(step, dict) and isinstance(step.get("run"), str):
                scripts.append(step["run"])
    return scripts


def used_options(workflow_text):
    """The options of every step that runs `fastlane supply`, wherever in the step they are written."""
    supply_steps = [step for step in steps(workflow_text) if SUPPLY in step]
    return sorted({option for step in supply_steps for option in OPTION.findall(step)})


def parse_available(listing):
    """`key state` lines, as LIST_OPTIONS prints them, to {key: is_deprecated}."""
    pairs = [line.split() for line in listing.splitlines() if line.strip()]
    return {key: state == "deprecated" for key, state in pairs}


def problems(used, available):
    unknown = [f"--{option}: this fastlane's supply has no such option" for option in used if option not in available]
    deprecated = [f"--{option}: deprecated in this fastlane" for option in used if available.get(option)]
    return unknown + deprecated


def installed_options():
    listed = subprocess.run(
        ["bundle", "exec", "ruby", "-e", LIST_OPTIONS], cwd=ROOT, check=True, capture_output=True, text=True
    )
    return parse_available(listed.stdout)


def main():
    available = installed_options()
    if not available:
        print("check_fastlane_options: fastlane listed no supply options", file=sys.stderr)
        return 1
    failed = False
    for path in sorted(WORKFLOWS.glob("*.yml")):
        used = used_options(path.read_text(encoding="utf-8"))
        if not used:
            continue
        found = problems(used, available)
        print(f"{path.name}: {len(used)} supply options, {len(found)} problems")
        for line in found:
            print(f"  {line}")
        failed = failed or bool(found)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
