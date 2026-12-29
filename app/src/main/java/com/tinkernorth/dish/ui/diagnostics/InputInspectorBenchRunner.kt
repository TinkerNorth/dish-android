// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.diagnostics

import com.tinkernorth.dish.hotpath.input.FeedbackRouter
import com.tinkernorth.dish.hotpath.input.RumbleRouter
import com.tinkernorth.dish.source.audio.MicLevelProbe
import com.tinkernorth.dish.source.audio.MicProbeReading
import com.tinkernorth.dish.source.audio.PlayoutLane
import com.tinkernorth.dish.source.audio.SpeakerTestTone
import com.tinkernorth.dish.source.store.BenchTest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Runs timed hardware output and microphone bench tests on behalf of [InputInspectorViewModel].
 */
internal class InputInspectorBenchRunner(
    private val slotId: String,
    private val rumble: RumbleRouter,
    private val feedback: FeedbackRouter,
    private val micProbe: MicLevelProbe,
    private val testTone: SpeakerTestTone,
    private val askCallback: (BenchTest) -> Unit,
) {
    suspend fun buzzThenAsk(
        strong: Int,
        weak: Int,
        asking: BenchTest,
    ) {
        rumble.testBuzz(slotId, strong, weak, TEST_BUZZ_MS)
        delay(TEST_BUZZ_MS.toLong())
        askCallback(asking)
    }

    suspend fun triggerRumbleThenAsk(
        left: Int,
        right: Int,
        asking: BenchTest,
    ) {
        try {
            feedback.testTriggerRumble(slotId, left, right)
            delay(TEST_BUZZ_MS.toLong())
        } finally {
            feedback.testTriggerRumble(slotId, TRIGGERS_STOPPED, TRIGGERS_STOPPED)
        }
        askCallback(asking)
    }

    suspend fun lightbarCycle() {
        try {
            for ((r, g, b) in LIGHTBAR_CYCLE) {
                feedback.testLightbar(slotId, r, g, b)
                delay(CYCLE_STEP_MS)
            }
        } finally {
            feedback.endLightbarTest(slotId)
        }
        askCallback(BenchTest.LIGHTBAR_CYCLE)
    }

    suspend fun playerLedCycle() {
        try {
            for (mask in PLAYER_LED_CYCLE) {
                feedback.testPlayerLeds(slotId, mask)
                delay(CYCLE_STEP_MS)
            }
        } finally {
            feedback.endPlayerLedsTest(slotId)
        }
        askCallback(BenchTest.PLAYER_LEDS_CYCLE)
    }

    suspend fun triggerPulse() {
        try {
            feedback.testTriggerEffects(slotId, rigidTriggerBlocks())
            delay(STATE_HOLD_MS)
        } finally {
            feedback.endTriggerEffectsTest(slotId)
        }
        askCallback(BenchTest.TRIGGER_PULSE)
    }

    suspend fun lampTest(
        state: Int,
        asking: BenchTest,
    ) {
        try {
            feedback.testMicLed(slotId, state)
            delay(STATE_HOLD_MS)
        } finally {
            feedback.endMicLedTest(slotId)
        }
        askCallback(asking)
    }

    suspend fun playTone(
        lane: PlayoutLane,
        state: MutableStateFlow<ToneTestUi>,
        asking: BenchTest,
    ) {
        state.value = ToneTestUi.Playing
        val played = testTone.play(slotId, lane)
        state.value = if (played) ToneTestUi.Idle else ToneTestUi.Unavailable
        if (played) askCallback(asking)
    }

    suspend fun listenThenAsk(micTestState: MutableStateFlow<MicTestUi>) {
        micTestState.value = MicTestUi.Running(meterPercent = 0, peakPercent = 0)
        val collector = MicReadingCollector(micTestState)
        withTimeoutOrNull(MIC_TEST_MS) {
            micProbe.readings(slotId).collect(collector::onReading)
        }
        val listenedToTheEnd = micTestState.value is MicTestUi.Running
        if (!listenedToTheEnd) return
        micTestState.value = MicTestUi.Idle
        askCallback(BenchTest.MIC)
    }

    private class MicReadingCollector(
        private val micTestState: MutableStateFlow<MicTestUi>,
    ) {
        private var meter = 0f
        private var peak = 0f

        fun onReading(reading: MicProbeReading) {
            when (reading) {
                MicProbeReading.Unavailable -> micTestState.value = MicTestUi.Unavailable
                is MicProbeReading.Level -> {
                    meter = max(reading.meter, meter - METER_DECAY)
                    peak = max(peak, reading.peak)
                    micTestState.value = MicTestUi.Running(percent(meter), percent(peak))
                }
            }
        }

        private fun percent(fraction: Float): Int = (fraction * PERCENT).roundToInt().coerceIn(0, PERCENT)
    }

    private companion object {
        const val TEST_BUZZ_MS = 400
        const val TRIGGERS_STOPPED = 0
        const val CYCLE_STEP_MS = 400L
        const val STATE_HOLD_MS = 2000L
        const val MIC_TEST_MS = 8000L
        const val METER_DECAY = 0.04f
        const val PERCENT = 100

        val LIGHTBAR_CYCLE =
            listOf(
                Triple(0xFF, 0x00, 0x00),
                Triple(0x00, 0xFF, 0x00),
                Triple(0x00, 0x00, 0xFF),
            )
        val PLAYER_LED_CYCLE = listOf(0x01, 0x02, 0x04, 0x08, 0x10)
    }
}
