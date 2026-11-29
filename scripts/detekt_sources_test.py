#!/usr/bin/env python3
"""detekt reads every Kotlin file of every module, so a new flavor or source set cannot fall outside it.

    python3 -m unittest discover -s scripts -p 'detekt_sources_test.py' -t scripts

The detekt Gradle plugin reads src/main and src/test only, unless a module's `detekt { }` block sets
`source`. Under AGP's built-in Kotlin it registers no per-variant task that would read the flavor
directories, so a file in src/play or src/testGithub was outside the gate until each module named its
sources itself.
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SETTINGS = (ROOT / "settings.gradle.kts").read_text(encoding="utf-8")
# DetektExtension.DEFAULT_SRC_DIR_JAVA, DEFAULT_TEST_SRC_DIR_JAVA and their Kotlin twins, in 1.23.8.
PLUGIN_DEFAULT_DIRECTORIES = ("src/main/java", "src/test/java", "src/main/kotlin", "src/test/kotlin")


def modules(settings):
    return re.findall(r'^include\("(:[\w-]+)"\)', settings, re.MULTILINE)


def detekt_block(build_script):
    match = re.search(r"^detekt \{\n(.*?)^\}", build_script, re.MULTILINE | re.DOTALL)
    return match.group(1) if match else None


def ant_pattern(pattern):
    """The regular expression of a Gradle include pattern: `**` crosses directories, `*` does not."""
    out = ""
    rest = pattern
    while rest:
        if rest.startswith("**/"):
            out += "(?:.*/)?"
            rest = rest[3:]
        elif rest.startswith("**"):
            out += ".*"
            rest = rest[2:]
        elif rest[0] == "*":
            out += "[^/]*"
            rest = rest[1:]
        else:
            out += re.escape(rest[0])
            rest = rest[1:]
    return re.compile(out)


def read_by_detekt(block):
    """A predicate on a path relative to the module: whether the module's detekt task reads it."""
    source = re.search(r'source\.setFrom\(fileTree\("([^"]+)"\) \{ include\(([^)]*)\) \}\)', block)
    if source is None:
        def in_default_directories(relative):
            return any(relative.startswith(directory + "/") for directory in PLUGIN_DEFAULT_DIRECTORIES)

        return in_default_directories
    tree = source.group(1).rstrip("/") + "/"
    patterns = [ant_pattern(one) for one in re.findall(r'"([^"]+)"', source.group(2))]

    def in_the_tree(relative):
        inside = relative[len(tree):] if relative.startswith(tree) else None
        return inside is not None and any(one.fullmatch(inside) for one in patterns)

    return in_the_tree


def kotlin_files(module_dir):
    return sorted(p.relative_to(module_dir).as_posix() for p in (module_dir / "src").rglob("*.kt"))


def source_directory(relative):
    """`src/testPlay/java/com/...` is in `src/testPlay/java`."""
    return "/".join(relative.split("/")[:3])


def directories_outside(module_dir, build_script):
    block = detekt_block(build_script)
    reads = read_by_detekt(block) if block is not None else (lambda relative: False)
    return sorted({source_directory(one) for one in kotlin_files(module_dir) if not reads(one)})


class DetektSourcesTest(unittest.TestCase):
    def test_every_source_directory_with_kotlin_is_read_by_detekt(self):
        for module in modules(SETTINGS):
            module_dir = ROOT / module.lstrip(":").replace(":", "/")
            build_script = (module_dir / "build.gradle.kts").read_text(encoding="utf-8")
            with self.subTest(module=module):
                self.assertIn("alias(libs.plugins.detekt)", build_script)
                self.assertNotEqual([], kotlin_files(module_dir))
                self.assertEqual([], directories_outside(module_dir, build_script))

    def test_the_settings_reader_finds_both_modules(self):
        self.assertEqual([":app", ":baselineprofile"], modules(SETTINGS))

    def test_without_a_source_detekt_reads_the_plugin_default_directories_only(self):
        reads = read_by_detekt("    buildUponDefaultConfig = true\n")

        self.assertTrue(reads("src/main/java/com/tinkernorth/dish/DishApplication.kt"))
        self.assertTrue(reads("src/test/java/com/tinkernorth/dish/AnyTest.kt"))
        self.assertFalse(reads("src/play/java/com/tinkernorth/dish/ui/donate/SupporterStatus.kt"))
        self.assertFalse(reads("src/testPlay/java/com/tinkernorth/dish/AnyTest.kt"))
        self.assertFalse(reads("src/androidTest/java/com/tinkernorth/dish/integration/FakeSatellite.kt"))

    def test_a_source_tree_reads_what_its_patterns_name_and_nothing_else(self):
        block = '    source.setFrom(fileTree("src") { include("*/java/**/*.kt", "*/kotlin/**/*.kt") })\n'
        reads = read_by_detekt(block)

        self.assertTrue(reads("src/play/java/com/tinkernorth/dish/ui/donate/SupporterStatus.kt"))
        self.assertTrue(reads("src/testStoreUpdates/kotlin/Any.kt"))
        self.assertFalse(reads("src/main/cpp/Any.kt"))
        self.assertFalse(reads("src/main/java/Any.java"))
        self.assertFalse(reads("build/generated/Any.kt"))

    def test_a_module_without_a_detekt_block_reads_nothing(self):
        self.assertEqual(["src/main/java"], directories_outside(ROOT / "baselineprofile", "plugins {}\n"))


if __name__ == "__main__":
    unittest.main()
