#!/usr/bin/env bash
# SPDX-License-Identifier: LGPL-3.0-or-later
# Drives the DishScreenshots harness on a booted emulator: forces the
# form factor via wm overrides, loops the requested locales, and pulls
# each capture set into captures/. Invoked as a single command by
# store-screenshots.yml because android-emulator-runner executes every
# script line as its own shell.
# Env: CAPTURE_SIZE (WxH), CAPTURE_DENSITY, CAPTURE_LOCALES (space-separated).
set -euo pipefail

adb shell wm size "${CAPTURE_SIZE}"
adb shell wm density "${CAPTURE_DENSITY}"
adb shell cmd uimode night yes
adb shell settings put secure immersive_mode_confirmations confirmed
# Android's error dialogs would be in the screenshots: they are hidden from
# now on and any already up is dismissed (scripts/ci_system_dialogs.sh says
# why), each locale dismisses them again, and a dialog still up after a
# locale's capture fails the leg, since the crash check below only knows the
# app's own processes.
# shellcheck source=scripts/ci_system_dialogs.sh
source "$(dirname "$0")/ci_system_dialogs.sh"
hide_error_dialogs
dismiss_error_dialogs

adb install -r -g app/build/outputs/apk/play/debug/app-play-debug.apk
adb install -r app/build/outputs/apk/androidTest/play/debug/app-play-debug-androidTest.apk
mkdir -p captures

for LOC in ${CAPTURE_LOCALES}; do
  echo "=== capturing ${LOC} ==="
  dismiss_error_dialogs
  adb shell cmd locale set-app-locales com.tinkernorth.dish --locales "$LOC"
  adb shell am force-stop com.tinkernorth.dish
  adb shell run-as com.tinkernorth.dish rm -rf files/screengrab || true
  # The crash log buffer is separate from main and small, so it cannot wrap
  # over a long locale; cleared here so only this locale's crashes count.
  adb logcat -c -b crash
  adb shell am instrument -w -e testLocale "$LOC" \
    -e class com.tinkernorth.dish.screenshots.DishScreenshots \
    com.tinkernorth.dish.test/com.tinkernorth.dish.integration.DishHermeticTestRunner | tee /tmp/instrument.log
  # am instrument exits 0 even on test failures or 0 executed tests; require at least one executed test.
  grep -qE "OK \([1-9][0-9]* tests?\)" /tmp/instrument.log
  # A crash in ANY process of the app or the test package puts Android's
  # "keeps stopping" dialog over the next capture, while the runner still
  # reports OK because the instrumented process itself survived. Those
  # screenshots must never leave this job.
  if adb logcat -d -b crash | grep -qE "AndroidRuntime: Process: com\.tinkernorth\.dish(\.test)?, PID:"; then
    adb logcat -d -b crash | head -60
    echo "::error::A process crashed during the ${LOC} capture; its dialog would be in the screenshots. See the crash log above."
    exit 1
  fi
  if found="$(error_dialogs)" && [ -n "$found" ]; then
    echo "::error::A system error dialog was up during the ${LOC} capture (${found}); it would be in the screenshots."
    exit 1
  fi
  adb exec-out run-as com.tinkernorth.dish tar cf - -C files screengrab > captures/grab.tar
  tar xf captures/grab.tar -C captures
  rm captures/grab.tar
done

find captures -name '*.png' | sort
