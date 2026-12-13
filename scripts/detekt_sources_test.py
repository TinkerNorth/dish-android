#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
"""detekt reads every Kotlin file of every module, so a new module, flavor or source set cannot fall outside it.

    python3 -m unittest discover -s scripts -p 'detekt_sources_test.py' -t scripts

detekt runs from its command-line tool in the root build script (build.gradle.kts), over the whole
`src` directory of each module that script lists. A module settings.gradle.kts includes and the list
leaves out would be outside the gate, and so would Kotlin a module keeps outside its `src`.
"""
import re
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SETTINGS = (ROOT / "settings.gradle.kts").read_text(encoding="utf-8")
ROOT_BUILD_SCRIPT = (ROOT / "build.gradle.kts").read_text(encoding="utf-8")


def modules(settings):
    return re.findall(r'^include\("(:[\w-]+)"\)', settings, re.MULTILINE)


def detekt_modules(build_script):
    """The modules whose whole `src` the detekt task is given as input, or none if it is given less."""
    sources = re.search(r'^val detektSources = listOf\(([^)]*)\)\.map \{ "\$it/src" \}$', build_script, re.MULTILINE)
    passed = re.search(r'^\s*args\("--input", detektSources\.joinToString\(","\)\)$', build_script, re.MULTILINE)
    if sources is None or passed is None:
        return []
    return [":" + one for one in re.findall(r'"([^"]+)"', sources.group(1))]


def modules_outside(settings, build_script):
    return sorted(set(modules(settings)) - set(detekt_modules(build_script)))


def kotlin_outside_src(module_dir):
    """A module's Kotlin sources that are not under its `src`, its build output aside."""
    return sorted(
        path.relative_to(module_dir).as_posix()
        for top in module_dir.iterdir()
        if top.name not in ("src", "build")
        for path in (top.rglob("*.kt") if top.is_dir() else [top])
        if path.suffix == ".kt"
    )


class DetektSourcesTest(unittest.TestCase):
    def test_detekt_reads_the_whole_src_of_every_module(self):
        self.assertNotEqual([], detekt_modules(ROOT_BUILD_SCRIPT), "the detekt task reads no module's whole src")
        self.assertEqual([], modules_outside(SETTINGS, ROOT_BUILD_SCRIPT), "modules detekt does not read")

    def test_every_module_keeps_its_kotlin_under_src(self):
        for module in modules(SETTINGS):
            module_dir = ROOT / module.lstrip(":").replace(":", "/")
            with self.subTest(module=module):
                self.assertEqual([], kotlin_outside_src(module_dir), "Kotlin detekt does not read")

    def test_kotlin_outside_src_is_found_and_build_output_is_not(self):
        with tempfile.TemporaryDirectory() as scratch:
            module_dir = Path(scratch)
            for relative in ("src/main/java/A.kt", "src/testPlay/kotlin/B.kt", "build/generated/C.kt", "tools/D.kt", "E.kt", "F.kts"):
                (module_dir / relative).parent.mkdir(parents=True, exist_ok=True)
                (module_dir / relative).write_text("", encoding="utf-8")

            self.assertEqual(["E.kt", "tools/D.kt"], kotlin_outside_src(module_dir))

    def test_the_settings_reader_finds_both_modules(self):
        self.assertEqual([":app", ":baselineprofile"], modules(SETTINGS))

    def test_a_module_the_list_leaves_out_is_outside(self):
        script = 'val detektSources = listOf("app").map { "$it/src" }\n    args("--input", detektSources.joinToString(","))\n'

        self.assertEqual([":baselineprofile"], modules_outside(SETTINGS, script))

    def test_sources_narrower_than_src_read_no_module_whole(self):
        script = 'val detektSources = listOf("app", "baselineprofile").map { "$it/src/main" }\n'
        script += '    args("--input", detektSources.joinToString(","))\n'

        self.assertEqual([], detekt_modules(script))
        self.assertEqual([":app", ":baselineprofile"], modules_outside(SETTINGS, script))

    def test_sources_not_passed_as_input_are_not_read(self):
        script = 'val detektSources = listOf("app", "baselineprofile").map { "$it/src" }\n    args("--input", "app/src/main")\n'

        self.assertEqual([], detekt_modules(script))


if __name__ == "__main__":
    unittest.main()
