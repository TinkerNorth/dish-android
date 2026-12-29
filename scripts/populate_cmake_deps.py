#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Pre-populates a read-only FetchContent source cache from CMakeLists.txt pins.

    python3 scripts/populate_cmake_deps.py <cache_dir> [CMakeLists.txt ...]

Reads every FetchContent_Declare in app/src/main/cpp/CMakeLists.txt and
app/src/test/cpp/CMakeLists.txt (single source of truth via scripts/check_source_urls.py),
downloads each tarball if its <cache_dir>/<name>-src/.sha256 marker does not match the pinned
SHA-256, verifies the exact SHA-256, and safely extracts it into <cache_dir>/<name>-src.

CMake builds can then pass -DFETCHCONTENT_SOURCE_DIR_<UPPER>=<cache_dir>/<name>-src so all ABIs
and host targets share the verified source trees without network downloads or concurrent
subbuild/build-dir races.
"""
import hashlib
import io
import os
import shutil
import subprocess
import sys
import tarfile
from pathlib import Path, PurePosixPath

import check_source_urls as sources

ROOT = Path(__file__).resolve().parent.parent
MARKER = ".sha256"


def unique_pinned_sources(cmake_files):
    """Return {name: (urls, sha256)} across cmake_files, rejecting conflicting hashes."""
    resolved = {}
    for file_arg in cmake_files:
        path = Path(file_arg) if Path(file_arg).is_absolute() else ROOT / file_arg
        for name, urls, digest in sources.pinned_sources(path.read_text(encoding="utf-8")):
            if name in resolved:
                prev_urls, prev_digest = resolved[name]
                if prev_digest != digest:
                    raise ValueError(f"conflicting SHA-256 for {name}: {prev_digest} vs {digest}")
                merged_urls = list(dict.fromkeys(prev_urls + urls))
                resolved[name] = (merged_urls, digest)
            else:
                resolved[name] = (list(urls), digest)
    return resolved


def fetch_url(url):
    """Download URL bytes via curl (system CA bundle + retries), falling back to urllib."""
    if shutil.which("curl"):
        result = subprocess.run(
            ["curl", "-fsSL", "--retry", "3", "--connect-timeout", "30", "--max-time", "180", url],
            capture_output=True,
            check=False,
        )
        if result.returncode != 0:
            err = result.stderr.decode("utf-8", errors="replace").strip()
            raise OSError(f"curl exited {result.returncode}: {err}")
        return result.stdout
    return sources.download(url)


def download_verified(name, urls, expected_sha256, fetch=fetch_url):
    """Download from the first working URL in urls and verify its exact SHA-256."""
    errors = []
    for url in urls:
        try:
            data = fetch(url)
        except OSError as exc:
            errors.append(f"{url}: {exc}")
            continue
        actual = hashlib.sha256(data).hexdigest()
        if actual != expected_sha256:
            errors.append(f"{url}: sha256 {actual}, expected {expected_sha256}")
            continue
        return data
    detail = "; ".join(errors) if errors else "no URLs declared"
    raise RuntimeError(f"failed to fetch {name}: {detail}")


def _strip_leading_dot_slash(raw_name):
    while raw_name.startswith("./"):
        raw_name = raw_name[2:]
    return raw_name


def _reject_absolute_path(raw_name):
    if raw_name.startswith("/") or PurePosixPath(raw_name).is_absolute() or Path(raw_name).is_absolute():
        raise ValueError(f"absolute path in archive: {raw_name!r}")


def safe_extract_tar_bytes(data, dest_dir):
    """Safely extract tar.gz bytes into dest_dir using PEP 706 data_filter, stripping a single common root dir."""
    dest_dir.mkdir(parents=True, exist_ok=True)
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:*") as tf:
        members = tf.getmembers()
        for m in members:
            _reject_absolute_path(m.name)
        normalized = [
            (m, parts)
            for m in members
            if (parts := [p for p in Path(_strip_leading_dot_slash(m.name)).parts if p not in ("", ".")])
        ]
        top_levels = {parts[0] for _, parts in normalized}
        strip_top = len(top_levels) == 1 and all(len(parts) > 1 or m.isdir() for m, parts in normalized)
        top = next(iter(top_levels)) if strip_top else ""
        prefix = f"{top}/"

        def strip_and_filter(member, dest_path):
            _reject_absolute_path(member.name)
            try:
                filtered = tarfile.data_filter(member, dest_path)
            except tarfile.FilterError as exc:
                raise ValueError(str(exc)) from exc
            if filtered is None or not strip_top:
                return filtered
            cleaned = _strip_leading_dot_slash(filtered.name)
            cleaned_no_slash = cleaned.rstrip("/")
            if not cleaned_no_slash or cleaned_no_slash == top:
                return None
            if cleaned.startswith(prefix):
                filtered = filtered.replace(name=cleaned[len(prefix):])
            if filtered.islnk():
                link = _strip_leading_dot_slash(filtered.linkname)
                if link.startswith(prefix):
                    filtered = filtered.replace(linkname=link[len(prefix):])
            try:
                return tarfile.data_filter(filtered, dest_path)
            except tarfile.FilterError as exc:
                raise ValueError(str(exc)) from exc

        tf.extractall(dest_dir, filter=strip_and_filter)


def populate(cache_dir, cmake_files=None, fetch=fetch_url):
    """Populate cache_dir/<name>-src for every pinned source in cmake_files."""
    cache_path = Path(cache_dir)
    cache_path.mkdir(parents=True, exist_ok=True)
    deps = unique_pinned_sources(cmake_files or sources.DEFAULT_FILES)
    results = {}
    for name, (urls, digest) in sorted(deps.items()):
        src_dir = cache_path / f"{name}-src"
        marker = src_dir / MARKER
        if src_dir.is_dir() and marker.is_file() and marker.read_text(encoding="utf-8").strip() == digest:
            print(f"cached  {name} -> {src_dir}")
            results[name] = "cached"
            continue
        print(f"fetch   {name} ({digest[:12]}...)")
        data = download_verified(name, urls, digest, fetch=fetch)
        staging = cache_path / f".{name}-src.tmp-{os.getpid()}"
        if staging.exists():
            shutil.rmtree(staging)
        try:
            safe_extract_tar_bytes(data, staging)
            (staging / MARKER).write_text(f"{digest}\n", encoding="utf-8")
            if src_dir.exists():
                shutil.rmtree(src_dir)
            staging.rename(src_dir)
        except Exception:
            if staging.exists():
                shutil.rmtree(staging)
            raise
        print(f"ready   {name} -> {src_dir}")
        results[name] = "fetched"
    return results


def main(argv):
    if len(argv) < 2:
        print("usage: populate_cmake_deps.py <cache_dir> [CMakeLists.txt ...]", file=sys.stderr)
        return 2
    cache_dir = argv[1]
    cmake_files = argv[2:] or None
    populate(cache_dir, cmake_files=cmake_files)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
