#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
"""scripts/filter-sarif.py keeps first-party results and drops the ones a config's paths-ignore names.

    python3 -m unittest discover -s scripts -p 'filter_sarif_test.py' -t scripts
"""
import importlib.util
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent / "filter-sarif.py"
SPEC = importlib.util.spec_from_file_location("filter_sarif", SCRIPT)
filter_sarif = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(filter_sarif)

CONFIG = """\
name: example
# A comment before the list.
paths-ignore:
  - lib/httplib.h
  - lib/libsodium/      # a directory, with a trailing slash
  # a comment inside the list
  - 'app/.cxx/**/_deps/opus-src/**'
  - "app/build/**"
  - docs/*.generated.md
queries:
  - uses: security-extended
"""


def result(uri):
    return {"ruleId": "example/rule", "locations": [{"physicalLocation": {"artifactLocation": {"uri": uri}}}]}


def sarif(*uris):
    return {"version": "2.1.0", "runs": [{"tool": {"driver": {"name": "CodeQL"}}, "results": [result(uri) for uri in uris]}]}


def kept_uris(document):
    return [filter_sarif.location(one) for run in document["runs"] for one in run["results"]]


class IgnoredPathsTest(unittest.TestCase):
    def test_it_reads_the_list_under_paths_ignore_and_stops_at_the_next_key(self):
        self.assertEqual(
            ["lib/httplib.h", "lib/libsodium/", "app/.cxx/**/_deps/opus-src/**", "app/build/**", "docs/*.generated.md"],
            filter_sarif.ignored_paths(CONFIG),
        )

    def test_a_config_without_the_key_has_no_entries(self):
        self.assertEqual([], filter_sarif.ignored_paths("name: example\nqueries:\n  - uses: security-extended\n"))

    def test_a_list_under_another_key_is_not_read(self):
        self.assertEqual([], filter_sarif.ignored_paths("paths:\n  - src\n"))


class FirstPartyTest(unittest.TestCase):
    def filtered(self, *uris):
        document, kept, dropped = filter_sarif.first_party(sarif(*uris), filter_sarif.ignored_paths(CONFIG))
        self.assertEqual(len(uris), kept + dropped)
        self.assertEqual(kept, len(kept_uris(document)))
        return kept_uris(document)

    def test_a_named_file_is_dropped_and_its_neighbours_are_kept(self):
        self.assertEqual(["lib/httplib.hpp", "lib/other.h"], self.filtered("lib/httplib.h", "lib/httplib.hpp", "lib/other.h"))

    def test_a_named_directory_is_dropped_whole_and_a_longer_name_is_not_it(self):
        self.assertEqual(
            ["lib/libsodium-extras/x.c"],
            self.filtered("lib/libsodium/src/a.c", "lib/libsodium/b.h", "lib/libsodium-extras/x.c"),
        )

    def test_two_stars_cross_directories(self):
        self.assertEqual(
            ["app/.cxx/Debug/1a2b/arm64-v8a/_deps/opus-srcs/x.c", "app/src/main/cpp/dish_jni.cpp"],
            self.filtered(
                "app/.cxx/Debug/1a2b/arm64-v8a/_deps/opus-src/cmake/cpu_info_by_c.c",
                "app/.cxx/_deps/opus-src/celt/bands.c",
                "app/.cxx/Debug/1a2b/arm64-v8a/_deps/opus-srcs/x.c",
                "app/src/main/cpp/dish_jni.cpp",
            ),
        )

    def test_generated_sources_under_the_build_directory_are_dropped(self):
        self.assertEqual(
            ["app/builder/Thing.kt", "app/src/main/java/com/example/Screen.kt"],
            self.filtered(
                "app/build/generated/data_binding_base_class_source_out/playDebug/out/com/example/ViewBinding.java",
                "app/builder/Thing.kt",
                "app/src/main/java/com/example/Screen.kt",
            ),
        )

    def test_one_star_stays_inside_a_path_segment(self):
        self.assertEqual(["docs/sub/x.generated.md", "docs/x.md"], self.filtered("docs/x.generated.md", "docs/sub/x.generated.md", "docs/x.md"))

    def test_a_file_uri_and_a_dot_slash_prefix_name_the_same_path(self):
        self.assertEqual([], self.filtered("file://lib/httplib.h", "./lib/httplib.h"))

    def test_a_result_without_a_location_is_kept(self):
        document, kept, dropped = filter_sarif.first_party(
            {"runs": [{"results": [{"ruleId": "example/rule"}]}]}, filter_sarif.ignored_paths(CONFIG)
        )

        self.assertEqual((1, 0), (kept, dropped))
        self.assertEqual(1, len(document["runs"][0]["results"]))

    def test_everything_else_in_the_document_is_left_as_it_was(self):
        document = sarif("lib/httplib.h", "src/main.cpp")
        document["runs"][0]["properties"] = {"semmle.formatSpecifier": "sarif-latest"}

        filtered, _, _ = filter_sarif.first_party(document, filter_sarif.ignored_paths(CONFIG))

        self.assertEqual("2.1.0", filtered["version"])
        self.assertEqual({"driver": {"name": "CodeQL"}}, filtered["runs"][0]["tool"])
        self.assertEqual({"semmle.formatSpecifier": "sarif-latest"}, filtered["runs"][0]["properties"])


class CommandLineTest(unittest.TestCase):
    def run_script(self, config_text, document):
        with tempfile.TemporaryDirectory() as directory:
            config, source, target = (Path(directory) / name for name in ("config.yml", "in.sarif", "out.sarif"))
            config.write_text(config_text, encoding="utf-8")
            source.write_text(json.dumps(document), encoding="utf-8")
            done = subprocess.run(
                [sys.executable, str(SCRIPT), str(config), str(source), str(target)],
                check=False,
                capture_output=True,
                text=True,
            )
            written = json.loads(target.read_text(encoding="utf-8")) if target.exists() else None
            return done, written

    def test_it_writes_the_first_party_results_and_says_what_it_dropped(self):
        done, written = self.run_script(CONFIG, sarif("lib/httplib.h", "src/main.cpp"))

        self.assertEqual(0, done.returncode)
        self.assertEqual(["src/main.cpp"], kept_uris(written))
        self.assertIn("kept 1 result(s), dropped 1", done.stdout)

    def test_a_config_that_ignores_nothing_is_an_error_and_nothing_is_written(self):
        done, written = self.run_script("name: example\n", sarif("src/main.cpp"))

        self.assertEqual(1, done.returncode)
        self.assertIn("no paths-ignore entries", done.stderr)
        self.assertIsNone(written)

    def test_it_says_how_it_is_called_when_called_wrongly(self):
        done = subprocess.run([sys.executable, str(SCRIPT)], check=False, capture_output=True, text=True)

        self.assertEqual(2, done.returncode)
        self.assertIn("filter-sarif.py <config.yml> <in.sarif> <out.sarif>", done.stderr)


if __name__ == "__main__":
    unittest.main()
