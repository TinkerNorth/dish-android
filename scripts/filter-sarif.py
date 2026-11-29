#!/usr/bin/env python3
"""Drop the SARIF results located in the paths a CodeQL config file ignores.

CodeQL's paths-ignore does not apply to a compiled language: the extractor reads every file the
build compiles, so third-party sources the build fetches or vendors, and the sources the build
generates, are analysed with the repository's own. codeql.yml therefore analyses without
uploading, passes the SARIF through this script, and uploads what remains, so code scanning holds
first-party code only. The ignore list is read from the config file, so it lives in one place.

An entry is a path from the repository root. Without a wildcard it names a file or a directory
and everything under it. `*` stands for any run of characters inside one path segment and `**` for
any run of characters across segments, as in the config file's own syntax.

    scripts/filter-sarif.py <config.yml> <in.sarif> <out.sarif>
"""
import json
import re
import sys


def ignored_paths(config_text):
    """The entries under the config's top-level `paths-ignore:` key, in order."""
    paths = []
    inside = False
    for line in config_text.splitlines():
        if re.match(r"^paths-ignore:\s*(#.*)?$", line):
            inside = True
            continue
        if not inside:
            continue
        entry = re.match(r"^\s+-\s+(['\"]?)([^\s'\"#]+)\1\s*(#.*)?$", line)
        if entry:
            paths.append(entry.group(2))
        elif line.strip() and not line.lstrip().startswith("#"):
            inside = False
    return paths


def pattern(entry):
    """The regular expression one entry stands for."""
    entry = entry.rstrip("/")
    if "*" not in entry:
        return re.compile(re.escape(entry) + r"(/.*)?")
    pieces = re.split(r"(\*\*/|\*\*|\*)", entry)
    translated = {"**/": r"(.*/)?", "**": r".*", "*": r"[^/]*"}
    return re.compile("".join(translated.get(piece, re.escape(piece)) for piece in pieces) + r"(/.*)?")


def location(result):
    """The repository path a result is reported at, or "" when it names none."""
    locations = result.get("locations") or [{}]
    uri = locations[0].get("physicalLocation", {}).get("artifactLocation", {}).get("uri", "")
    uri = uri.removeprefix("file://")
    while uri.startswith("./"):
        uri = uri[2:]
    return uri


def first_party(sarif, entries):
    """The SARIF without the results the entries ignore, and how many were kept and dropped."""
    patterns = [pattern(entry) for entry in entries]
    kept = dropped = 0
    for run in sarif.get("runs", []):
        results = []
        for result in run.get("results", []):
            if any(one.fullmatch(location(result)) for one in patterns):
                dropped += 1
            else:
                results.append(result)
                kept += 1
        run["results"] = results
    return sarif, kept, dropped


def main(arguments):
    if len(arguments) != 3:
        print(__doc__.strip().splitlines()[-1].strip(), file=sys.stderr)
        return 2
    config, source, target = arguments
    with open(config, encoding="utf-8") as handle:
        entries = ignored_paths(handle.read())
    if not entries:
        print(f"filter-sarif: no paths-ignore entries in {config}", file=sys.stderr)
        return 1
    with open(source, encoding="utf-8") as handle:
        sarif, kept, dropped = first_party(json.load(handle), entries)
    with open(target, "w", encoding="utf-8") as handle:
        json.dump(sarif, handle)
    print(f"filter-sarif: kept {kept} result(s), dropped {dropped} in {', '.join(entries)}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
