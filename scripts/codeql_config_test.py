#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
"""Code scanning holds the app's own code: what the build fetches and generates is filtered out.

    python3 -m unittest discover -s scripts -p 'codeql_config_test.py' -t scripts
"""
import importlib.util
import re
import unittest
from pathlib import Path

import check_source_urls as sources

ROOT = Path(__file__).resolve().parent.parent
FILTER_SPEC = importlib.util.spec_from_file_location("filter_sarif", ROOT / "scripts/filter-sarif.py")
filter_sarif = importlib.util.module_from_spec(FILTER_SPEC)
FILTER_SPEC.loader.exec_module(filter_sarif)
BUILD_DIRECTORY = "app/build/**"
CONFIG = (ROOT / ".github/codeql/codeql-config.yml").read_text(encoding="utf-8")
WORKFLOW = (ROOT / ".github/workflows/codeql.yml").read_text(encoding="utf-8")
THIRD_PARTY = (ROOT / "THIRD_PARTY.md").read_text(encoding="utf-8")


def fetched_names():
    names = set()
    for cmake in ("app/src/main/cpp/CMakeLists.txt", "app/src/test/cpp/CMakeLists.txt"):
        names.update(name for name, _, _ in sources.pinned_sources((ROOT / cmake).read_text(encoding="utf-8")))
    return names


def gradle_arguments(workflow):
    lines = workflow.split("./gradlew ", 1)[1].split("\n")
    command = []
    for line in lines:
        command.append(line.rstrip("\\").strip())
        if not line.rstrip().endswith("\\"):
            break
    return " ".join(command).split()


def ignored_names():
    return set(re.findall(r"^\s*-\s*['\"]?app/\.cxx/\*\*/_deps/(\w+)-src/\*\*['\"]?\s*$", CONFIG, re.MULTILINE))


def step(workflow, name):
    """The text of one step of the workflow, from its name to the next step's."""
    match = re.search(rf"^      - name: {re.escape(name)}\n(.*?)(?=^      - name: |\Z)", workflow, re.MULTILINE | re.DOTALL)
    return match.group(1) if match else ""


def action_pin(step_text):
    match = re.search(r"uses: github/codeql-action/[a-z-]+@([0-9a-f]{40}) # (v[0-9.]+)", step_text)
    return match.groups() if match else None


class CodeqlConfigTest(unittest.TestCase):
    def test_it_ignores_each_fetched_source(self):
        self.assertEqual(fetched_names(), ignored_names())

    def test_it_ignores_what_the_gradle_build_generates(self):
        self.assertIn(BUILD_DIRECTORY, filter_sarif.ignored_paths(CONFIG))

    def test_it_ignores_nothing_else_so_the_list_cannot_grow_over_the_apps_own_code(self):
        fetched = {f"app/.cxx/**/_deps/{name}-src/**" for name in fetched_names()}

        self.assertEqual(fetched | {BUILD_DIRECTORY}, set(filter_sarif.ignored_paths(CONFIG)))

    def test_no_entry_reaches_a_source_set(self):
        patterns = [filter_sarif.pattern(entry) for entry in filter_sarif.ignored_paths(CONFIG)]
        own = (
            "app/src/main/java/com/tinkernorth/dish/DishApplication.kt",
            "app/src/main/cpp/CMakeLists.txt",
            "app/src/play/java/com/tinkernorth/dish/source/billing/BillingGateway.kt",
            "app/src/test/cpp/CMakeLists.txt",
            "app/build.gradle.kts",
            "scripts/sbom.py",
        )
        for path in own:
            with self.subTest(path=path):
                self.assertTrue((ROOT / path).exists())
                self.assertFalse(any(one.fullmatch(path) for one in patterns))

    def test_every_ignored_source_is_attributed_in_third_party(self):
        for name in sorted(ignored_names()):
            with self.subTest(name=name):
                self.assertRegex(THIRD_PARTY.lower(), rf"\b(lib)?{name}\b")

    def test_the_cpp_analysis_reads_the_config(self):
        self.assertIn("config-file: ./.github/codeql/codeql-config.yml", WORKFLOW)


class FirstPartyUploadTest(unittest.TestCase):
    """paths-ignore does not filter a compiled language's results, so the workflow does."""

    ANALYZE = "Perform CodeQL analysis"
    FILTER = "Keep first-party results only"
    UPLOAD = "Upload the first-party results"

    def test_the_analysis_itself_uploads_nothing(self):
        analyze = step(WORKFLOW, self.ANALYZE)

        self.assertIn("uses: github/codeql-action/analyze@", analyze)
        self.assertRegex(analyze, r"(?m)^          upload: never$")
        self.assertRegex(analyze, r"(?m)^          output: sarif-results$")
        self.assertEqual(1, WORKFLOW.count("github/codeql-action/analyze@"))

    def test_the_results_pass_through_the_filter_which_reads_the_config(self):
        filtered = step(WORKFLOW, self.FILTER)

        self.assertIn("python3 scripts/filter-sarif.py .github/codeql/codeql-config.yml", filtered)
        self.assertIn("first-party.sarif", filtered)

    def test_only_the_filtered_results_are_uploaded_under_the_language_s_category(self):
        upload = step(WORKFLOW, self.UPLOAD)

        self.assertIn("uses: github/codeql-action/upload-sarif@", upload)
        self.assertRegex(upload, r"(?m)^          sarif_file: first-party\.sarif$")
        self.assertIn('category: "/language:${{ matrix.language }}"', upload)
        self.assertEqual(1, WORKFLOW.count("github/codeql-action/upload-sarif@"))

    def test_the_three_steps_run_in_that_order(self):
        positions = [WORKFLOW.find(f"- name: {name}\n") for name in (self.ANALYZE, self.FILTER, self.UPLOAD)]

        self.assertNotIn(-1, positions)
        self.assertEqual(sorted(positions), positions)

    def test_init_analyze_and_upload_are_one_release_of_the_action(self):
        pins = {action_pin(step(WORKFLOW, name)) for name in ("Initialize CodeQL", self.ANALYZE, self.UPLOAD)}

        self.assertEqual(1, len(pins))
        self.assertNotIn(None, pins)


KOTLIN_MISREADINGS = (
    "java/deprecated-call",
    "java/field-masks-super-field",
    "java/local-variable-is-never-read",
    "java/whitespace-contradicts-precedence",
)

CPP_RULE_CONFLICTS = (
    "cpp/poorly-documented-function",
)

EXCLUDED_RULES = KOTLIN_MISREADINGS + CPP_RULE_CONFLICTS


def query_filters():
    """The text of the config's top-level `query-filters:` block, without its comments."""
    block = re.search(r"^query-filters:\n((?:[ \t].*\n|\n)*)", CONFIG + "\n", re.MULTILINE)
    lines = block.group(1).splitlines() if block else []
    return "\n".join(line for line in lines if line.strip() and not line.lstrip().startswith("#"))


def excluded_rule_ids():
    return re.findall(r"^\s+-\s+([a-z]+/[\w/-]+)\s*$", query_filters(), re.MULTILINE)


class KotlinMisreadingsTest(unittest.TestCase):
    """Four Java rules misread Kotlin/Compose synthetic constructs or repeat compiler errors, and
    one C++ comment-ratio rule conflicts with CONTRIBUTING.md's prefer-a-test-to-a-comment rule.
    They are left out by exact id; the list is held here so it cannot grow quietly."""

    def test_exactly_those_five_rules_are_left_out(self):
        self.assertEqual(sorted(EXCLUDED_RULES), sorted(excluded_rule_ids()))

    def test_every_excluded_rule_is_explicitly_categorized(self):
        java_rules = [rule for rule in excluded_rule_ids() if rule.startswith("java/")]
        cpp_rules = [rule for rule in excluded_rule_ids() if rule.startswith("cpp/")]
        self.assertEqual(sorted(KOTLIN_MISREADINGS), sorted(java_rules))
        self.assertEqual(sorted(CPP_RULE_CONFLICTS), sorted(cpp_rules))

    def test_rules_are_left_out_one_by_one_never_by_tag_severity_or_kind(self):
        keys = set(re.findall(r"^\s*(?:-\s+)?([A-Za-z.\-]+):", query_filters(), re.MULTILINE))

        self.assertEqual({"exclude", "id"}, keys)

    def test_the_compiler_still_fails_the_build_on_what_two_of_them_repeat(self):
        build = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")

        self.assertIn("allWarningsAsErrors.set(true)", build)

    def test_the_paths_the_upload_filters_are_read_as_before(self):
        self.assertEqual(4, len(filter_sarif.ignored_paths(CONFIG)))


class CodeqlBuildTest(unittest.TestCase):
    """CodeQL reads only what it watches a compiler compile."""

    JAVA_STEP = "Build Java/Kotlin across every flavor, taking nothing from the build cache"
    CPP_STEP = "Build native C++ (JNI), taking nothing from the build cache"

    def java_command(self):
        return gradle_arguments(step(WORKFLOW, self.JAVA_STEP))

    def cpp_command(self):
        return gradle_arguments(step(WORKFLOW, self.CPP_STEP))

    def test_both_language_builds_take_nothing_from_the_build_cache(self):
        for name, command in (("java-kotlin", self.java_command()), ("cpp", self.cpp_command())):
            with self.subTest(language=name):
                self.assertIn("--no-build-cache", command)
                self.assertIn("--no-daemon", command)
                self.assertIn("--no-configuration-cache", command)

    def test_java_kotlin_build_compiles_every_distribution_flavor(self):
        tasks = [word for word in self.java_command() if not word.startswith("-")]

        self.assertEqual(
            [
                ":app:compileGithubDebugJavaWithJavac",
                ":app:compilePlayDebugJavaWithJavac",
                ":app:compileAmazonDebugJavaWithJavac",
            ],
            tasks,
        )

    def test_cpp_build_compiles_native_code_without_ccache_or_external_deps_cache(self):
        tasks = [word for word in self.cpp_command() if not word.startswith("-")]
        setup = step(WORKFLOW, "Set up Android build environment")

        self.assertEqual([":app:externalNativeBuildGithubDebug"], tasks)
        self.assertIn('with-ccache: "false"', setup)
        self.assertIn('with-cmake-deps: "false"', setup)
        self.assertNotIn("dish.ccache", WORKFLOW)
        self.assertNotIn("dish.cmakeDepsCache", WORKFLOW)


if __name__ == "__main__":
    unittest.main()
