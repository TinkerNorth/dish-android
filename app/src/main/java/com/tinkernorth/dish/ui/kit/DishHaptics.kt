// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType

/**
 * Pure Compose UI tactile haptics helpers backed by [HapticFeedback].
 * Never used on native Canvas play surfaces or low-latency input hot paths.
 */
fun HapticFeedback.dishToggle(checked: Boolean) {
    performHapticFeedback(if (checked) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
}

fun HapticFeedback.dishSegmentTick() {
    performHapticFeedback(HapticFeedbackType.SegmentTick)
}

fun HapticFeedback.dishSegmentFrequentTick() {
    performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
}

fun HapticFeedback.dishConfirm() {
    performHapticFeedback(HapticFeedbackType.Confirm)
}

fun HapticFeedback.dishReject() {
    performHapticFeedback(HapticFeedbackType.Reject)
}

fun HapticFeedback.dishContextClick() {
    performHapticFeedback(HapticFeedbackType.ContextClick)
}

fun HapticFeedback.dishLongPress() {
    performHapticFeedback(HapticFeedbackType.LongPress)
}

/**
 * Fires a subtle [HapticFeedbackType.SegmentFrequentTick] strictly when a slider crosses a new
 * integer percentage step, avoiding redundant haptic bursts on sub-percent pointer jitter.
 */
fun dishSliderStepHaptic(
    previousPercent: Int,
    nextPercent: Int,
    haptics: HapticFeedback,
) {
    if (nextPercent != previousPercent) {
        haptics.dishSegmentFrequentTick()
    }
}

internal fun HapticFeedback.dishInvokeWithHaptic(
    type: HapticFeedbackType,
    shouldPerform: Boolean = true,
    action: () -> Unit,
) {
    if (shouldPerform) performHapticFeedback(type)
    action()
}
