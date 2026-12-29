#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Unit tests for scripts/populate_cmake_deps.py."""
import hashlib
import io
import tarfile
import tempfile
import unittest
from pathlib import Path

import populate_cmake_deps as pop


def make_tar_gz(entries):
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w:gz") as tf:
        for name, content in entries.items():
            raw = content.encode("utf-8")
            info = tarfile.TarInfo(name=name)
            info.size = len(raw)
            tf.addfile(info, io.BytesIO(raw))
    return buf.getvalue()


class PopulateCmakeDepsTest(unittest.TestCase):
    def test_populates_and_reuses_cache_on_second_run(self):
        archive = make_tar_gz({"demo-1.0/src/hello.c": "int x = 1;\n"})
        digest = hashlib.sha256(archive).hexdigest()
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            cmake = tmp_path / "CMakeLists.txt"
            cmake.write_text(
                f"FetchContent_Declare(\n"
                f"    demo\n"
                f"    URL https://primary.example/demo.tar.gz\n"
                f"        https://fallback.example/demo.tar.gz\n"
                f"    URL_HASH SHA256={digest}\n"
                f")\n",
                encoding="utf-8",
            )
            calls = []

            def fake_fetch(url):
                calls.append(url)
                if "primary" in url:
                    raise OSError("primary down")
                return archive

            cache_dir = tmp_path / "cache"
            first = pop.populate(cache_dir, cmake_files=[str(cmake)], fetch=fake_fetch)
            self.assertEqual({"demo": "fetched"}, first)
            self.assertEqual(2, len(calls))
            self.assertEqual("int x = 1;\n", (cache_dir / "demo-src/src/hello.c").read_text(encoding="utf-8"))

            second = pop.populate(cache_dir, cmake_files=[str(cmake)], fetch=fake_fetch)
            self.assertEqual({"demo": "cached"}, second)
            self.assertEqual(2, len(calls))

    def test_rejects_mismatched_sha256(self):
        archive = make_tar_gz({"demo-1.0/a.c": "int a;\n"})
        wrong_hash = "0" * 64
        with self.assertRaises(RuntimeError):
            pop.download_verified("demo", ["https://example.test/a.tar.gz"], wrong_hash, fetch=lambda _u: archive)

    def test_rejects_path_traversal_in_tarball(self):
        bad_tar = make_tar_gz({"../escape.txt": "nope"})
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaises(ValueError):
                pop.safe_extract_tar_bytes(bad_tar, Path(tmp) / "out")

    def test_rejects_absolute_paths_and_skips_trailing_slash_root_dir(self):
        for bad_name in ("/etc/passwd", "/demo-1.0/a.txt"):
            with tempfile.TemporaryDirectory() as tmp:
                with self.assertRaises(ValueError):
                    pop.safe_extract_tar_bytes(make_tar_gz({bad_name: "nope"}), Path(tmp) / "out")

        buf = io.BytesIO()
        with tarfile.open(fileobj=buf, mode="w:gz") as tf:
            root = tarfile.TarInfo(name="demo-1.0/")
            root.type = tarfile.DIRTYPE
            root.mode = 0o555
            tf.addfile(root)
            raw = b"int ok;\n"
            f = tarfile.TarInfo(name="demo-1.0/a.c")
            f.size = len(raw)
            tf.addfile(f, io.BytesIO(raw))
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "out"
            pop.safe_extract_tar_bytes(buf.getvalue(), out)
            self.assertEqual("int ok;\n", (out / "a.c").read_text(encoding="utf-8"))
            (out / "writable_check").write_text("ok", encoding="utf-8")

    def test_rejects_symlink_escape_and_preserves_dot_prefixed_files(self):
        buf = io.BytesIO()
        with tarfile.open(fileobj=buf, mode="w:gz") as tf:
            link = tarfile.TarInfo(name="demo-1.0/badlink")
            link.type = tarfile.SYMTYPE
            link.linkname = "../../etc/passwd"
            tf.addfile(link)
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaises(ValueError):
                pop.safe_extract_tar_bytes(buf.getvalue(), Path(tmp) / "out")

        dot_tar = make_tar_gz({"./demo-1.0/.hidden": "ok\n", "./demo-1.0/src/a.c": "int a;\n"})
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "out"
            pop.safe_extract_tar_bytes(dot_tar, out)
            self.assertEqual("ok\n", (out / ".hidden").read_text(encoding="utf-8"))
            self.assertEqual("int a;\n", (out / "src/a.c").read_text(encoding="utf-8"))

    def test_real_cmake_files_have_consistent_pins(self):
        deps = pop.unique_pinned_sources(["app/src/main/cpp/CMakeLists.txt", "app/src/test/cpp/CMakeLists.txt"])
        self.assertEqual({"googletest", "libsodium", "opus"}, set(deps))


if __name__ == "__main__":
    unittest.main()
