#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
"""check_test_apk_manifest reads the providers out of aapt2's manifest dump.

    python3 -m unittest discover -s scripts -p 'check_test_apk_manifest_test.py' -t scripts
"""
import unittest

import check_test_apk_manifest as manifest

ANDROID = "http://schemas.android.com/apk/res/android"

# As `aapt2 dump xmltree` printed them for app-github-debug-androidTest.apk on 2026-11-29: the first
# with app/src/androidTest/AndroidManifest.xml as it is, the second with that file deleted.
WITH_THE_REMOVAL = f"""\
N: android={ANDROID} (line=2)
  E: manifest (line=2)
    A: package="com.tinkernorth.dish.test" (Raw: "com.tinkernorth.dish.test")
      E: instrumentation (line=9)
        A: {ANDROID}:name(0x01010003)="androidx.test.runner.AndroidJUnitRunner" (Raw: "androidx.test.runner.AndroidJUnitRunner")
      E: application (line=15)
        A: {ANDROID}:debuggable(0x0101000f)=true
          E: uses-library (line=16)
            A: {ANDROID}:name(0x01010003)="android.test.runner" (Raw: "android.test.runner")
"""

WITHOUT_THE_REMOVAL = (
    WITH_THE_REMOVAL
    + f"""\
          E: provider (line=54)
            A: {ANDROID}:name(0x01010003)="androidx.startup.InitializationProvider" (Raw: "androidx.startup.InitializationProvider")
            A: {ANDROID}:exported(0x01010010)=false
            A: {ANDROID}:authorities(0x01010018)="com.tinkernorth.dish.test.androidx-startup" (Raw: "com.tinkernorth.dish.test.androidx-startup")
              E: meta-data (line=58)
                A: {ANDROID}:name(0x01010003)="okhttp3.internal.platform.PlatformInitializer" (Raw: "okhttp3.internal.platform.PlatformInitializer")
                A: {ANDROID}:value(0x01010024)="androidx.startup" (Raw: "androidx.startup")
"""
)

ANOTHER_PROVIDER = (
    WITH_THE_REMOVAL
    + f"""\
          E: provider (line=20)
            A: {ANDROID}:authorities(0x01010018)="com.tinkernorth.dish.test.files" (Raw: "com.tinkernorth.dish.test.files")
            A: {ANDROID}:name(0x01010003)="androidx.core.content.FileProvider" (Raw: "androidx.core.content.FileProvider")
"""
)


class TestApkManifestTest(unittest.TestCase):
    def test_a_test_apk_built_with_the_removal_declares_no_provider(self):
        self.assertEqual([], manifest.providers(WITH_THE_REMOVAL))

    def test_a_test_apk_built_without_it_declares_the_startup_provider(self):
        self.assertEqual(["androidx.startup.InitializationProvider"], manifest.providers(WITHOUT_THE_REMOVAL))

    def test_the_startup_provider_is_one_the_test_process_cannot_load(self):
        self.assertEqual(
            ["androidx.startup.InitializationProvider"], manifest.unloadable_providers(WITHOUT_THE_REMOVAL)
        )

    def test_a_component_named_inside_a_provider_is_not_the_provider(self):
        self.assertNotIn("okhttp3.internal.platform.PlatformInitializer", manifest.providers(WITHOUT_THE_REMOVAL))

    def test_a_provider_the_test_apk_does_package_is_no_problem(self):
        self.assertEqual(["androidx.core.content.FileProvider"], manifest.providers(ANOTHER_PROVIDER))
        self.assertEqual([], manifest.unloadable_providers(ANOTHER_PROVIDER))


if __name__ == "__main__":
    unittest.main()
