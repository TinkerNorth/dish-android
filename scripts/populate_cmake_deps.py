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
from pathlib import Path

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


def _validate_member_path(dest_root, rel_parts):
    if not rel_parts:
        return None
    for part in rel_parts:
        if part in ("", ".", ".."):
            raise ValueError(f"unsafe archive member path component: {part!r}")
    target = (dest_root / Path(*rel_parts)).resolve()
    root_resolved = dest_root.resolve()
    if target != root_resolved and root_resolved not in target.parents:
        raise ValueError(f"archive member escapes destination: {target}")
    return target


def _strip_leading_dot_slash(raw_name):
    while raw_name.startswith("./"):
        raw_name = raw_name[2:]
    return raw_name


def safe_extract_tar_bytes(data, dest_dir):
    """Safely extract tar.gz bytes into dest_dir, stripping a single common top-level directory."""
    dest_dir.mkdir(parents=True, exist_ok=True)
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:*") as tf:
        members = tf.getmembers()
        normalized = []
        top_levels = set()
        for member in members:
            raw_path = Path(member.name)
            if raw_path.is_absolute() or ".." in raw_path.parts:
                raise ValueError(f"unsafe archive member path: {member.name!r}")
            cleaned = _strip_leading_dot_slash(member.name)
            if not cleaned or cleaned == ".":
                continue
            parts = [p for p in Path(cleaned).parts if p not in ("", ".")]
            if not parts:
                continue
            if ".." in parts:
                raise ValueError(f"unsafe archive member path: {member.name!r}")
            top_levels.add(parts[0])
            normalized.append((member, parts))

        strip_top = len(top_levels) == 1 and all(len(parts) > 1 or member.isdir() for member, parts in normalized)
        root_resolved = dest_dir.resolve()
        for member, parts in normalized:
            rel_parts = parts[1:] if strip_top else parts
            target = _validate_member_path(dest_dir, rel_parts)
            if target is None:
                continue
            if member.isdir():
                target.mkdir(parents=True, exist_ok=True)
            elif member.isfile():
                target.parent.mkdir(parents=True, exist_ok=True)
                extracted = tf.extractfile(member)
                if extracted is None:
                    raise ValueError(f"cannot read archive member: {member.name}")
                with extracted, open(target, "wb") as out:
                    shutil.copyfileobj(extracted, out)
                if member.mode & 0o111:
                    os.chmod(target, 0o755)
            elif member.issym():
                link_target = (target.parent / member.linkname).resolve()
                if link_target != root_resolved and root_resolved not in link_target.parents:
                    raise ValueError(f"unsafe symlink target in archive: {member.name} -> {member.linkname}")
                target.parent.mkdir(parents=True, exist_ok=True)
                os.symlink(member.linkname, target)
            elif member.islnk():
                link_raw = Path(member.linkname)
                if link_raw.is_absolute() or ".." in link_raw.parts:
                    raise ValueError(f"unsafe hardlink target in archive: {member.name} -> {member.linkname}")
                link_parts = [p for p in Path(_strip_leading_dot_slash(member.linkname)).parts if p not in ("", ".")]
                if strip_top and link_parts and link_parts[0] in top_levels:
                    link_parts = link_parts[1:]
                link_target = _validate_member_path(dest_dir, link_parts)
                if link_target is None:
                    raise ValueError(f"unsafe hardlink target in archive: {member.name} -> {member.linkname}")
                target.parent.mkdir(parents=True, exist_ok=True)
                os.link(link_target, target)
            else:
                raise ValueError(f"unsupported archive member type: {member.name}")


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
