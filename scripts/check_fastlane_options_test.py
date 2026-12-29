#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
"""check_fastlane_options reads the supply options out of the workflows and judges them.

    python3 -m unittest discover -s scripts -p 'check_fastlane_options_test.py' -t scripts
"""
import unittest
from pathlib import Path

import check_fastlane_options as options

ROOT = Path(__file__).resolve().parent.parent

A_WORKFLOW = """\
jobs:
  sync:
    steps:
      - name: Install something else
        run: tool --not_a_supply_option
      - name: Sync listing
        shell: bash
        run: |
          image_args=(--skip_upload_images true --skip_upload_screenshots true)
          bundle exec fastlane supply \\
            --json_key "${RUNNER_TEMP}/play-key.json" \\
            --package_name com.tinkernorth.dish \\
            "${image_args[@]}" \\
            --validate_only "${VALIDATE_ONLY}"
      - name: After
        run: echo --also_not_one
"""


def workflow(name):
    return (ROOT / ".github/workflows" / name).read_text(encoding="utf-8")


class UsedOptionsTest(unittest.TestCase):
    def test_it_reads_the_options_on_the_command_and_in_the_arrays_the_step_builds(self):
        self.assertEqual(
            ["json_key", "package_name", "skip_upload_images", "skip_upload_screenshots", "validate_only"],
            options.used_options(A_WORKFLOW),
        )

    def test_a_workflow_that_never_runs_supply_uses_none(self):
        self.assertEqual([], options.used_options("jobs:\n  a:\n    steps:\n      - run: tool --flag\n"))

    def test_handles_alternate_indentation_and_ignores_comments(self):
        alt = (
            "jobs:\n"
            "  deploy:\n"
            "    steps:\n"
            "    # fastlane supply --commented_out_flag\n"
            "    - name: Upload\n"
            "      run: bundle exec fastlane supply --track beta\n"
        )
        self.assertEqual(["track"], options.used_options(alt))

    def test_the_release_uploads_the_bundle_its_mapping_and_the_listing_to_a_track(self):
        used = options.used_options(workflow("release.yml"))

        for needed in ("json_key", "package_name", "track", "release_status", "aab", "mapping", "metadata_path"):
            with self.subTest(option=needed):
                self.assertIn(needed, used)

    def test_the_listing_sync_can_validate_without_committing(self):
        self.assertIn("validate_only", options.used_options(workflow("play-listing.yml")))

    def test_the_promotion_names_the_track_it_promotes_to(self):
        used = options.used_options(workflow("play-promote.yml"))

        for needed in ("track", "track_promote_to", "track_promote_release_status", "version_code", "rollout"):
            with self.subTest(option=needed):
                self.assertIn(needed, used)


class JudgingTest(unittest.TestCase):
    AVAILABLE = options.parse_available("json_key current\ntrack current\napk_paths deprecated\n")

    def test_the_listing_is_read_into_keys_and_whether_each_is_deprecated(self):
        self.assertEqual({"json_key": False, "track": False, "apk_paths": True}, self.AVAILABLE)

    def test_options_the_tool_has_are_no_problem(self):
        self.assertEqual([], options.problems(["json_key", "track"], self.AVAILABLE))

    def test_an_option_the_tool_does_not_have_is_named(self):
        self.assertEqual(
            ["--trakc: this fastlane's supply has no such option"], options.problems(["trakc"], self.AVAILABLE)
        )

    def test_a_deprecated_option_is_named(self):
        self.assertEqual(["--apk_paths: deprecated in this fastlane"], options.problems(["apk_paths"], self.AVAILABLE))


if __name__ == "__main__":
    unittest.main()
