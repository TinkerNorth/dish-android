#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
"""The tools a tag needs to reach the stores are set up one way, and a pull request sets them up too.

2.8.0 reached GitHub and never reached Google Play: the Play job ran `bundle`, which no pull
request had ever run, on a runner that did not have it. These tests hold what that taught.

    python3 -m unittest discover -s scripts -p 'release_toolchain_test.py' -t scripts
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WORKFLOWS = sorted((ROOT / ".github/workflows").glob("*.yml"))
ACTION_PATH = ROOT / ".github/actions/setup-fastlane/action.yml"
ACTION_USE = "uses: ./.github/actions/setup-fastlane"
CHECKOUT_USE = "uses: actions/checkout@"


def read(path):
    return (ROOT / path).read_text(encoding="utf-8")


def text_or_empty(path):
    return path.read_text(encoding="utf-8") if path.exists() else ""


def job(workflow, name):
    """The text of one job of a workflow, from its key to the next job's key."""
    match = re.search(rf"^  {re.escape(name)}:\n(.*?)(?=^  [A-Za-z0-9_-]+:\n|\Z)", workflow, re.MULTILINE | re.DOTALL)
    return match.group(1) if match else ""


def jobs(workflow):
    """The name and the text of every job of a workflow."""
    body = workflow.split("\njobs:\n", 1)[1] if "\njobs:\n" in workflow else ""
    names = re.findall(r"^  ([A-Za-z0-9_-]+):\n", body, re.MULTILINE)
    return [(name, job(workflow, name)) for name in names]


def waited_for(job_text):
    """The jobs a job lists under `needs`."""
    needs = re.search(r"^    needs: \[([^\]]*)\]", job_text, re.MULTILINE)
    return {name.strip() for name in needs.group(1).split(",")} if needs else set()


def fastlane_workflows():
    return [path for path in WORKFLOWS if "fastlane supply" in path.read_text(encoding="utf-8")]


class OneSetupTest(unittest.TestCase):
    def test_three_workflows_talk_to_google_play(self):
        names = [path.name for path in fastlane_workflows()]

        self.assertEqual(["play-listing.yml", "play-promote.yml", "release.yml"], names)

    def test_each_of_them_sets_fastlane_up_through_the_one_action_before_it_runs_it(self):
        for path in fastlane_workflows():
            with self.subTest(workflow=path.name):
                text = path.read_text(encoding="utf-8")
                self.assertIn(ACTION_USE, text)
                self.assertLess(text.index(ACTION_USE), text.index("bundle exec fastlane"))

    def test_each_of_them_checks_the_repository_out_before_the_action_it_holds(self):
        for path in fastlane_workflows():
            with self.subTest(workflow=path.name):
                text = path.read_text(encoding="utf-8")
                before_the_action = text.split(ACTION_USE)[0]
                self.assertIn(CHECKOUT_USE, before_the_action.split("fastlane supply")[0])

    def test_no_workflow_installs_ruby_bundler_or_gems_on_its_own(self):
        for path in WORKFLOWS:
            with self.subTest(workflow=path.name):
                text = path.read_text(encoding="utf-8")
                for own_install in ("ruby/setup-ruby@", "ruby-version:", "bundler:", "bundle install", "gem install"):
                    self.assertNotIn(own_install, text)


class PinnedOnceTest(unittest.TestCase):
    def test_the_action_pins_setup_ruby_by_commit_with_its_release_named(self):
        self.assertRegex(text_or_empty(ACTION_PATH), r"uses: ruby/setup-ruby@[0-9a-f]{40} # v\d+\.\d+\.\d+")

    def test_the_action_names_no_ruby_and_no_bundler_version_of_its_own(self):
        action = text_or_empty(ACTION_PATH)

        self.assertNotEqual("", action)
        self.assertNotRegex(action, r"(?m)^\s*ruby-version:")
        self.assertNotRegex(action, r"(?m)^\s*bundler:")

    def test_the_action_installs_the_locked_gems_and_proves_fastlane_starts(self):
        action = text_or_empty(ACTION_PATH)

        self.assertIn("bundle config set --local frozen true", action)
        self.assertIn("bundle install", action)
        self.assertIn("bundle exec fastlane --version", action)

    def test_ruby_version_names_one_exact_release(self):
        self.assertRegex(text_or_empty(ROOT / ".ruby-version"), r"\A\d+\.\d+\.\d+\n\Z")

    def test_the_lockfile_names_the_bundler_that_reads_it(self):
        self.assertRegex(read("Gemfile.lock"), r"BUNDLED WITH\n\s+\d+\.\d+\.\d+\n")

    def test_the_lockfile_carries_a_checksum_for_every_gem_it_names(self):
        lockfile = read("Gemfile.lock")
        named = set(re.findall(r"^    ([A-Za-z0-9_.-]+) \(([^)]+)\)$", lockfile, re.MULTILINE))
        summed = set(re.findall(r"^  ([A-Za-z0-9_.-]+) \(([^)]+)\) sha256=[0-9a-f]{64}$", lockfile, re.MULTILINE))

        self.assertGreater(len(named), 0)
        self.assertEqual(set(), named - summed)

    def test_third_party_names_the_ruby_the_action_installs(self):
        ruby = text_or_empty(ROOT / ".ruby-version").strip()

        self.assertNotEqual("", ruby)
        self.assertTrue(f"**Ruby** (`{ruby}`" in read("THIRD_PARTY.md"), f"THIRD_PARTY.md does not name Ruby {ruby}")

    def test_third_party_sends_the_reader_to_the_lockfile_for_the_versions_dependabot_moves(self):
        third_party = read("THIRD_PARTY.md")

        self.assertTrue("**Bundler** (the version `Gemfile.lock` names" in third_party)
        self.assertTrue("**fastlane** (the version `Gemfile.lock` pins" in third_party)


class RehearsedOnPullRequestsTest(unittest.TestCase):
    def test_android_ci_runs_the_same_action_on_every_pull_request(self):
        rehearsal = job(read(".github/workflows/android-ci.yml"), "release-tooling")

        self.assertIn(CHECKOUT_USE, rehearsal)
        self.assertIn(ACTION_USE, rehearsal)

    def test_it_holds_the_workflows_supply_options_to_the_fastlane_it_installed(self):
        rehearsal = job(read(".github/workflows/android-ci.yml"), "release-tooling")

        self.assertIn("python3 scripts/check_fastlane_options.py", rehearsal)

    def test_dependabot_reads_the_action_as_well_as_the_workflows(self):
        self.assertIn('"/.github/actions/*"', read(".github/dependabot.yml"))


class NothingHalfPublishedTest(unittest.TestCase):
    """2.8.0 was published on GitHub by a run whose Play upload had failed."""

    # What a release makes or checks before anything leaves the runner. A store upload cannot be
    # taken back, so all of it is done first: a job that fails here fails with nothing published.
    PREPARED = ("release", "harden", "provenance", "measurements")
    SCREENSHOTS_OR_NO_PLAY = (
        "(needs.screenshots.result == 'success' || needs.play-inputs.outputs.enabled != 'true')"
    )

    def gate(self, name):
        """The jobs a release job waits for, and the condition it then runs under, on one line."""
        text = job(read(".github/workflows/release.yml"), name)
        condition = re.search(r"^    if: >-\n((?:      .*\n)+)", text, re.MULTILINE)
        self.assertTrue(waited_for(text))
        self.assertIsNotNone(condition)
        return waited_for(text), " ".join(condition.group(1).split())

    def test_a_store_gets_only_what_was_built_scanned_signed_attested_and_measured(self):
        for store in ("publish-play", "publish-amazon"):
            with self.subTest(store=store):
                needed, condition = self.gate(store)
                self.assertLessEqual(set(self.PREPARED), needed)
                self.assertIn("!cancelled()", condition)
                for passed in self.PREPARED:
                    self.assertIn(f"needs.{passed}.result == 'success'", condition)

    def test_play_still_waits_for_its_fresh_screenshots(self):
        needed, condition = self.gate("publish-play")

        self.assertIn("screenshots", needed)
        self.assertIn("needs.screenshots.result == 'success'", condition)

    def test_amazon_does_not_go_out_while_the_play_screenshots_can_still_fail(self):
        needed, condition = self.gate("publish-amazon")

        self.assertLessEqual({"play-inputs", "screenshots"}, needed)
        self.assertIn("needs.play-inputs.result == 'success'", condition)
        self.assertIn(self.SCREENSHOTS_OR_NO_PLAY, condition)

    def test_the_github_release_waits_for_both_store_uploads(self):
        needed, _ = self.gate("publish")

        self.assertEqual(
            {"harden", "provenance", "measurements", "play-inputs", "publish-play", "publish-amazon"}, needed
        )

    def test_it_publishes_what_was_built_hardened_and_measured(self):
        _, condition = self.gate("publish")

        self.assertIn("!cancelled()", condition)
        for built in ("harden", "provenance", "measurements"):
            self.assertIn(f"needs.{built}.result == 'success'", condition)

    def test_a_failed_or_missing_play_upload_holds_the_github_release_back(self):
        _, condition = self.gate("publish")

        self.assertIn("needs.play-inputs.result == 'success'", condition)
        self.assertIn(
            "(needs.publish-play.result == 'success' || needs.play-inputs.outputs.enabled != 'true')", condition
        )

    def test_a_failed_amazon_upload_holds_it_back_too(self):
        _, condition = self.gate("publish")

        self.assertIn("needs.publish-amazon.result == 'success'", condition)


class TheProfilesThatShipTest(unittest.TestCase):
    """The Android plugin calls a generator run a success when its tests never started or the process
    died between two journeys, and the profile plugin deletes a profile it then has no rules for. A
    release built from that tree ships without its ART profiles, and no step of the run is red."""

    GENERATE = "run: ./gradlew :app:generateBaselineProfile\n"
    CHECK = "run: ./gradlew :app:testGithubDebugUnitTest --tests '*BaselineProfileFreshnessTest'\n"
    BUILD = "./gradlew assembleGithubRelease"

    def test_the_release_checks_the_generated_profiles_before_it_builds_what_ships(self):
        steps = job(read(".github/workflows/release.yml"), "release")

        for step in (self.GENERATE, self.CHECK, self.BUILD):
            self.assertIn(step, steps)
        self.assertLess(steps.index(self.GENERATE), steps.index(self.CHECK))
        self.assertLess(steps.index(self.CHECK), steps.index(self.BUILD))

    def test_a_generator_run_that_leaves_a_profile_out_fails_where_it_is_copied(self):
        copy_hook = read("app/build.gradle.kts").split('it.name == "copyBaselineProfileIntoSrc"', 1)[1]

        self.assertIn("check(file.isFile)", copy_hook.split("\n}\n", 1)[0])


class EveryNeedIsDeclaredTest(unittest.TestCase):
    """`needs.x` in a job that does not list x under `needs` reads as empty: no error, the condition
    is false, the job is skipped and so is everything after it. Nothing but a tag runs release.yml,
    so such a slip would first show as a release that quietly published nothing."""

    def test_the_workflows_have_jobs_to_read(self):
        release = dict(jobs(read(".github/workflows/release.yml")))

        self.assertLessEqual({"gates", "release", "harden", "publish-play", "publish-amazon", "publish"}, set(release))

    def test_a_job_reads_the_result_and_outputs_of_no_job_it_does_not_wait_for(self):
        for path in WORKFLOWS:
            for name, text in jobs(path.read_text(encoding="utf-8")):
                with self.subTest(workflow=path.name, job=name):
                    read_from = set(re.findall(r"needs\.([A-Za-z0-9_-]+)\.(?:result|outputs)", text))
                    self.assertLessEqual(read_from, waited_for(text))


if __name__ == "__main__":
    unittest.main()
