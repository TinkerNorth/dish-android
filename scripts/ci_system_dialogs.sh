#!/usr/bin/env bash
# SPDX-License-Identifier: LGPL-3.0-or-later
# Android's system error dialogs on a CI emulator. A home app that stops
# responding while the emulator boots, or later, gets an "isn't responding"
# dialog drawn over whatever is in front, and the dialog takes the taps meant
# for the app: it cost the 2.2.0 release four whole legs of screenshots, and
# on 2026-12-04 the API 35 test lane's taps went to one ("not directed at a
# window owned by uid").
#
# Run, it does both steps below before the tests. Sourced, it gives the
# screenshot capture the same steps, which it repeats for each locale.
#
# The step that hides them comes too late for a dialog the boot already put
# up, so a dialog already showing is dismissed by stopping its process (a
# home app starts again on its own). Hiding them papers over nothing in the
# app: its tests fail on its own crashes, and the screenshot capture checks
# the crash log.

# Hide ANR and crash dialogs system-wide from now on, and disable ADB package verification
# so Play-enabled images (such as Android TV) cannot stall `adb install` on test utility APKs.
hide_error_dialogs() {
  adb shell settings put global hide_error_dialogs 1
  adb shell settings put global verifier_verify_adb_installs 0 >/dev/null 2>&1 || true
  adb shell settings put global package_verifier_enable 0 >/dev/null 2>&1 || true
}

# The window titles Android gives its system error dialogs.
error_dialogs() {
  adb shell dumpsys window windows | grep -oE "Application (Not Responding|Error): [A-Za-z0-9_.]+" | sort -u || true
}

dismiss_error_dialogs() {
  local attempt found line pkg
  for attempt in 1 2 3 4 5; do
    found="$(error_dialogs)"
    [ -n "$found" ] || return 0
    while IFS= read -r line; do
      pkg="${line##*: }"
      echo "dismissing '${line}' by stopping ${pkg} (attempt ${attempt}/5)"
      adb shell am force-stop "$pkg"
    done <<< "$found"
    adb shell input keyevent KEYCODE_HOME >/dev/null 2>&1 || true
    sleep 3
  done
}

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  set -euo pipefail
  hide_error_dialogs
  # After a QuickBoot snapshot resume, a launcher ANR queued before hide_error_dialogs took
  # effect can surface right after the first check; re-check and dismiss if it appears.
  found=""
  for _ in 1 2 3; do
    dismiss_error_dialogs
    found="$(error_dialogs)"
    [ -z "$found" ] && exit 0
    sleep 2
  done
  echo "::error::a system error dialog is still up: ${found}"
  exit 1
fi
