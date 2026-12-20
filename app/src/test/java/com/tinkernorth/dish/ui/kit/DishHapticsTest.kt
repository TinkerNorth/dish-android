// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import org.junit.Assert.assertEquals
import org.junit.Test

class DishHapticsTest {
    private class RecordingHapticFeedback : HapticFeedback {
        val events = mutableListOf<HapticFeedbackType>()

        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            events.add(hapticFeedbackType)
        }
    }

    @Test
    fun `DishHaptics emits exact semantic M3 haptic types`() {
        val haptics = RecordingHapticFeedback()

        haptics.dishToggle(true)
        haptics.dishToggle(false)
        haptics.dishSegmentTick()
        haptics.dishSegmentFrequentTick()
        haptics.dishConfirm()
        haptics.dishReject()
        haptics.dishContextClick()
        haptics.dishLongPress()

        assertEquals(
            listOf(
                HapticFeedbackType.ToggleOn,
                HapticFeedbackType.ToggleOff,
                HapticFeedbackType.SegmentTick,
                HapticFeedbackType.SegmentFrequentTick,
                HapticFeedbackType.Confirm,
                HapticFeedbackType.Reject,
                HapticFeedbackType.ContextClick,
                HapticFeedbackType.LongPress,
            ),
            haptics.events,
        )
    }

    @Test
    fun `dishSliderStepHaptic fires strictly when integer percentage changes`() {
        val haptics = RecordingHapticFeedback()

        dishSliderStepHaptic(previousPercent = 10, nextPercent = 10, haptics = haptics)
        dishSliderStepHaptic(previousPercent = 10, nextPercent = 11, haptics = haptics)
        dishSliderStepHaptic(previousPercent = 11, nextPercent = 11, haptics = haptics)
        dishSliderStepHaptic(previousPercent = 11, nextPercent = 12, haptics = haptics)

        assertEquals(
            listOf(HapticFeedbackType.SegmentFrequentTick, HapticFeedbackType.SegmentFrequentTick),
            haptics.events,
        )
    }
}
