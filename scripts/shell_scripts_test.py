#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
"""The shell scripts run under the bash a Mac ships, as well as the runner's.

macOS still ships bash 3.2, where expanding an empty array under `set -u` is an error
("flags[@]: unbound variable"); bash 4.4 and later expand it to nothing. An array read from an
environment variable that may be unset is empty exactly when a script is run by hand, without
scripts/ci-local.sh setting the variable, so the bare expansion fails there and nowhere else.

    python3 -m unittest discover -s scripts -p 'shell_scripts_test.py' -t scripts
"""
import re
import subprocess
import unittest
from pathlib import Path

SCRIPTS = sorted(Path(__file__).resolve().parent.glob("*.sh"))
READ_FROM_OPTIONAL_VARIABLE = re.compile(r'^read -r -a (\w+) <<< "\$\{\w+:-\}"', re.MULTILINE)


def arrays_that_may_be_empty(text):
    return READ_FROM_OPTIONAL_VARIABLE.findall(text)


def bare_expansions(text, name):
    """Uses of "${name[@]}" that are not inside ${name[@]+"${name[@]}"}."""
    guarded = f'${{{name}[@]+"${{{name}[@]}}"}}'
    return text.replace(guarded, "").count(f'"${{{name}[@]}}"')


class EmptyArrayTest(unittest.TestCase):
    def test_some_script_reads_an_array_from_a_variable_that_may_be_unset(self):
        found = [path.name for path in SCRIPTS if arrays_that_may_be_empty(path.read_text(encoding="utf-8"))]

        self.assertIn("check-builds.sh", found)
        self.assertIn("check-dependency-locks.sh", found)

    def test_such_an_array_is_expanded_in_the_form_that_survives_being_empty(self):
        for path in SCRIPTS:
            text = path.read_text(encoding="utf-8")
            for name in arrays_that_may_be_empty(text):
                with self.subTest(script=path.name, array=name):
                    self.assertEqual(0, bare_expansions(text, name))

    def test_the_guarded_form_passes_no_argument_when_empty_and_each_word_otherwise(self):
        script = 'set -euo pipefail; read -r -a flags <<< "${GRADLE_FLAGS:-}"; printf "[%s]" start ${flags[@]+"${flags[@]}"} end'
        for value, expected in (("", "[start][end]"), ("--no-daemon --offline", "[start][--no-daemon][--offline][end]")):
            with self.subTest(value=value):
                done = subprocess.run(
                    ["bash", "-c", script], env={"GRADLE_FLAGS": value, "PATH": "/usr/bin:/bin"}, check=False, capture_output=True, text=True
                )
                self.assertEqual((0, expected), (done.returncode, done.stdout))


if __name__ == "__main__":
    unittest.main()
