#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
"""Every parallel native build names how many compiles it runs at once.

    python3 -m unittest discover -s scripts -p 'native_build_jobs_test.py' -t scripts

`cmake --build --parallel` and `make -j` without a number start every compile at once under Make.
The native tests have enough of them to take a CI runner's whole memory, and the runner with it.
"""
import re
import subprocess
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
READ = ("*.kts", "*.sh", "*.yml", "*.yaml", "*.md", "*CMakeLists.txt", "*.cmake")
SHELL_BUILD = re.compile(r"\bcmake\s+--build\b|\b(?:make|ninja)\s.*-j")
GRADLE_COMMAND = re.compile(r"\bcommandLine\((.*?)^\s*\)", re.DOTALL | re.MULTILINE)
ATTACHED_JOBS = re.compile(r"-j\S+|--parallel=\S+")


def shell_commands(text):
    whole_lines = re.sub(r"\\\n\s*", " ", text)
    return [line.strip() for line in whole_lines.splitlines() if SHELL_BUILD.search(line)]


def gradle_commands(text):
    """The build commands a Gradle task is given word by word, as one line each."""
    commands = (re.sub(r'[\s",]+', " ", words).strip() for words in GRADLE_COMMAND.findall(text))
    return [command for command in commands if command.startswith("cmake --build")]


def is_unbounded(command):
    words = [word.strip("`") for word in command.split()]
    for at, word in enumerate(words):
        if ATTACHED_JOBS.fullmatch(word):
            continue
        following = words[at + 1] if at + 1 < len(words) else "-"
        if word in ("--parallel", "-j") and re.match(r"[-&|;)#]", following):
            return True
    return False


def unbounded(text):
    return [command for command in shell_commands(text) + gradle_commands(text) if is_unbounded(command)]


def tracked_files():
    listed = subprocess.run(["git", "ls-files", "-z", *READ], cwd=ROOT, capture_output=True, text=True, check=True)
    return [ROOT / name for name in listed.stdout.split("\0") if name]


class NativeBuildJobsTest(unittest.TestCase):
    def test_no_build_in_the_repository_is_unbounded(self):
        found = {}
        for path in tracked_files():
            commands = unbounded(path.read_text(encoding="utf-8"))
            if commands:
                found[path.relative_to(ROOT).as_posix()] = commands

        self.assertEqual({}, found)

    def test_the_builds_of_gradle_and_of_the_script_are_among_those_read(self):
        gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
        script = (ROOT / "scripts/native-tests.sh").read_text(encoding="utf-8")

        self.assertEqual(1, len(gradle_commands(gradle)))
        self.assertNotEqual([], shell_commands(script))

    def test_a_shell_build_without_a_number_is_found(self):
        for command in ("cmake --build b --parallel", "cmake --build b --parallel --target t", "cmake --build b -j && ctest", "make -j"):
            with self.subTest(command=command):
                self.assertEqual([command], unbounded(command))

    def test_a_number_on_the_next_line_bounds_a_build(self):
        self.assertEqual([], unbounded('cmake --build b --parallel \\\n    "$JOBS"\n'))
        self.assertEqual(1, len(unbounded("cmake --build b --parallel \\\n    --target t\n")))

    def test_a_shell_build_with_a_number_or_no_parallelism_passes(self):
        for command in ("cmake --build b", 'cmake --build b --parallel "$JOBS"', "cmake --build b --parallel=4", "make -j8", "ninja -j 4"):
            with self.subTest(command=command):
                self.assertEqual([], unbounded(command))

    def test_a_gradle_build_without_a_number_is_found(self):
        bare = 'commandLine(\n    "cmake",\n    "--build",\n    dir.path,\n    "--parallel",\n)\n'
        bounded = bare.replace('"--parallel",\n', '"--parallel",\n    jobs.toString(),\n')

        self.assertEqual(1, len(unbounded(bare)))
        self.assertEqual([], unbounded(bounded))


if __name__ == "__main__":
    unittest.main()
