#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Fails when an instrumented-test APK declares a provider its own process cannot load.

OkHttp 5 registers an App Startup initializer, and okhttp-tls (androidTest only) merges its
androidx.startup.InitializationProvider into the test APK's manifest. The test APK packages no
androidx.startup classes, because the build strips what the app already ships, so the test package's
own process, which ActivityScenario starts on every launch, dies loading the provider.
app/src/androidTest/AndroidManifest.xml removes it.

The manifest merger warns that the removal has nothing to remove. It has: the warning comes from the
first of the merger's two passes over a test manifest, and a test APK built without the removal
carries the provider (built both ways and read with this script on 2026-11-29). So the warning is not
a reason to delete the removal, and this check is what says so when someone tries.

    scripts/check_test_apk_manifest.py <androidTest.apk> [<androidTest.apk> ...]

aapt2 is found as scripts/check_apk_abis.py finds it.
"""
import re
import subprocess
import sys

from check_apk_abis import aapt2_path

UNLOADABLE = ("androidx.startup.InitializationProvider",)
NAME = re.compile(r'^\s*A: http://schemas\.android\.com/apk/res/android:name\(0x01010003\)="([^"]+)"')
ELEMENT = re.compile(r"^\s*E: (\w[\w-]*)")


def providers(xmltree):
    """The android:name of every <provider> in `aapt2 dump xmltree` output."""
    names = []
    in_provider = False
    for line in xmltree.splitlines():
        element = ELEMENT.match(line)
        if element:
            in_provider = element.group(1) == "provider"
            continue
        name = NAME.match(line)
        if in_provider and name:
            names.append(name.group(1))
            in_provider = False
    return names


def unloadable_providers(xmltree):
    return [name for name in providers(xmltree) if name in UNLOADABLE]


def manifest_tree(apk):
    return subprocess.run(
        [aapt2_path(), "dump", "xmltree", "--file", "AndroidManifest.xml", apk],
        check=True,
        capture_output=True,
        text=True,
    ).stdout


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    failed = False
    for apk in sys.argv[1:]:
        found = unloadable_providers(manifest_tree(apk))
        if found:
            print(f"::error::{apk} declares {', '.join(found)}, which the test process cannot load")
            failed = True
        else:
            print(f"{apk}: no provider the test process cannot load")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
