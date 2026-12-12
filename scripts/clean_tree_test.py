#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
"""What the local checks write into the checkout is ignored, so a run leaves `git status` clean.

`scripts/check-builds.sh stage` copies the unsigned release build into dist/ for the hardening dry
run, and the fastlane setup installs its gems under vendor/bundle. An unsigned APK or a bundle of
gems that shows up as untracked is one `git add -A` from being committed.

    python3 -m unittest discover -s scripts -p 'clean_tree_test.py' -t scripts
"""
import subprocess
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WRITTEN_BY_THE_CHECKS = (
    "dist/dish-unsigned-play-mapping.txt",
    "dist/dish-android-components.spdx.json",
    "vendor/bundle/ruby/3.4.0/gems/fastlane/README.md",
    ".bundle/config",
    "build/tools/clang-format",
)


def is_ignored(path):
    return subprocess.run(["git", "check-ignore", "--quiet", "--no-index", path], cwd=ROOT, check=False).returncode == 0


class CleanTreeTest(unittest.TestCase):
    def test_a_source_file_is_not_ignored(self):
        self.assertFalse(is_ignored("scripts/check-builds.sh"))

    def test_what_the_checks_write_is_ignored(self):
        for path in WRITTEN_BY_THE_CHECKS:
            with self.subTest(path=path):
                self.assertTrue(is_ignored(path))


if __name__ == "__main__":
    unittest.main()
