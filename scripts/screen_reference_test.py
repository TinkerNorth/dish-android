#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""The media lane's vectors are what the reference writes, and the gate runs that check.

    python3 -m unittest discover -s scripts -p 'screen_reference_test.py' -t scripts
"""
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REFERENCE = ROOT / "tools" / "screen-reference" / "screen_reference.py"
VECTORS = ROOT / "app" / "src" / "test" / "cpp" / "screen-vectors"
FILES = ("screen_vectors.h", "screen-v1.json")
GATE = "tools/screen-reference/screen_reference.py --check --dir app/src/test/cpp/screen-vectors"


def check(directory):
    command = [sys.executable, "-B", str(REFERENCE), "--check", "--dir", str(directory)]
    return subprocess.run(command, capture_output=True, text=True, check=False)


class ScreenReferenceTest(unittest.TestCase):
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
