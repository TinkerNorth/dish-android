// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

/**
 * Result of reconciling Android's API 26+ `View.requestPointerCapture()` / `releasePointerCapture()`
 * state cleanly without holding any `android.view.View` reference (`A-3`).
 */
enum class CaptureTransition {
    NONE,
    REQUEST,
    RELEASE,
}

/**
 * Pure zero-allocation pointer-capture arbiter coordinating `PadTouchpadCapture` (`SOURCE_TOUCHPAD`
 * on DualSense/PlayStation pads) AND hardware mice (`SOURCE_MOUSE` / `SOURCE_MOUSE_RELATIVE`) over
 * the Play surface (D-106).
 */
class PointerCaptureArbiter {
    var captureHeld: Boolean = false
        private set

    fun syncCaptureHeld(held: Boolean) {
        captureHeld = held
    }

    fun reconcile(
        windowHasFocus: Boolean,
        padTouchpadNeedsCapture: Boolean,
        hardwareMouseConnected: Boolean,
        chromeOrImeBlocking: Boolean,
    ): CaptureTransition {
        val wantCapture =
            windowHasFocus &&
                !chromeOrImeBlocking &&
                (padTouchpadNeedsCapture || hardwareMouseConnected)
        return when {
            wantCapture && !captureHeld -> {
                captureHeld = true
                CaptureTransition.REQUEST
            }
            !wantCapture && captureHeld -> {
                captureHeld = false
                CaptureTransition.RELEASE
            }
            else -> CaptureTransition.NONE
        }
    }
}
