#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""The media lane's vectors are what the reference writes, and the gate runs that check.

    python3 -m unittest discover -s scripts -p 'screen_reference_test.py' -t scripts
"""
import hashlib
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REFERENCE = ROOT / "tools" / "screen-reference" / "screen_reference.py"
VECTORS = ROOT / "app" / "src" / "test" / "cpp" / "screen-vectors"
FILES = ("screen_vectors.h", "screen-v1.json")
# The PC's side owns the reference and its vectors; this repository holds copies. These are the
# files' Git object ids in the satellite's commit 6f6c2c76b17319ae56b5b008352c51d27ba05edf.
# `git rev-parse <commit>:<path>` there answers them.
PCS_FILES = {
    VECTORS / "screen-v1.json": "45f54aefac3565eef67c06ee7f9c6d3ecb373504",
    VECTORS / "screen_vectors.h": "4524468f20e9340c5617b1e9c50db4ba9dcbbcba",
    REFERENCE: "5c25fc99f1a5ecd1a34435d669ddfd5f055a8d9d",
}
GATE = "tools/screen-reference/screen_reference.py --check --dir app/src/test/cpp/screen-vectors"


def check(directory):
    command = [sys.executable, "-B", str(REFERENCE), "--check", "--dir", str(directory)]
    return subprocess.run(command, capture_output=True, text=True, check=False)


def object_id(content):
    return hashlib.sha1(b"blob %d\0" % len(content) + content, usedforsecurity=False).hexdigest()


class ScreenReferenceTest(unittest.TestCase):
    def test_the_copies_are_the_files_of_the_pcs_side(self):
        for path, expected in PCS_FILES.items():
            with self.subTest(path=path.name):
                self.assertEqual(object_id(path.read_bytes()), expected)

    def test_the_committed_vectors_are_what_the_reference_writes(self):
        result = check(VECTORS)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_one_changed_byte_in_either_file_fails_the_check(self):
        for changed in FILES:
            with self.subTest(changed=changed), tempfile.TemporaryDirectory() as directory:
                for name in FILES:
                    content = (VECTORS / name).read_bytes()
                    flipped = content[:-2] + b"?" + content[-1:]
                    (Path(directory) / name).write_bytes(flipped if name == changed else content)
                self.assertNotEqual(check(directory).returncode, 0)

    def test_the_workflow_and_the_local_gate_run_the_check(self):
        for path in (".github/workflows/android-ci.yml", "scripts/ci-local.sh"):
            with self.subTest(path=path):
                self.assertTrue(GATE in (ROOT / path).read_text(encoding="utf-8"), f"{path} does not run {GATE}")


if __name__ == "__main__":
    unittest.main()
