// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.lowpower

import android.os.SystemClock
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.function.LongSupplier

class LowPowerManager(
    private val scope: CoroutineScope,
    private val uptimeMs: LongSupplier = LongSupplier { SystemClock.uptimeMillis() },
) : AbstractStateSource<LowPowerManager.State>(State.IDLE) {
    enum class State { IDLE, COUNTDOWN, ACTIVE }

    data class ChromeState(
        val phase: State = State.IDLE,
        val countdownSeconds: Int = 0,
        val showStreamingHint: Boolean = false,
    )

    private val _chrome = MutableStateFlow(ChromeState())
    val chrome: StateFlow<ChromeState> = _chrome.asStateFlow()

    private var isStreaming = false
    private var dimsEnabled = false
    private var streamingHintSuppressed = false
    private var inactivityDelayMs: Long? = INACTIVITY_DELAY_MS
    private var lastIdleResetAtMs = Long.MIN_VALUE
    private var idleDeadlineMs = 0L
    private var timerJob: Job? = null

    fun setInactivityDelayMs(delayMs: Long?) {
        inactivityDelayMs = delayMs
        lastIdleResetAtMs = Long.MIN_VALUE
        if (state.value == State.IDLE && dimsEnabled) {
            stopTimer()
            resetInactivityTimer()
        }
    }

    /** Suppresses the legacy XML streaming pill on screens whose Compose chrome owns session actions. */
    fun suppressStreamingHint() {
        streamingHintSuppressed = true
        publishChrome()
    }

    /** Manually enters the OLED dim overlay right away (e.g. from the session bar's Dim button). */
    fun dimNow() {
        if (!isStreaming) return
        stopTimer()
        updatePhase(State.ACTIVE)
    }

    fun onLockStateChanged(
        active: Boolean,
        streaming: Boolean = active,
    ) {
        dimsEnabled = active
        isStreaming = streaming
        lastIdleResetAtMs = Long.MIN_VALUE
        if (active && state.value == State.IDLE) {
            resetInactivityTimer()
        } else if (!active) {
            cancel()
        }
        publishChrome()
    }

    fun onUserInteraction() {
        if (state.value != State.IDLE) {
            cancel()
            resetInactivityTimer()
            return
        }
        val now = uptimeMs.asLong
        if (lastIdleResetAtMs != Long.MIN_VALUE && now - lastIdleResetAtMs < INTERACTION_DEBOUNCE_MS) return
        lastIdleResetAtMs = now
        resetInactivityTimer()
    }

    // Teardown is driven explicitly by the host activity via cancel(); this is not a registered
    // lifecycle observer, so it deliberately does not override onStop.
    fun cancel() {
        lastIdleResetAtMs = Long.MIN_VALUE
        stopTimer()
        if (state.value != State.IDLE) {
            updatePhase(State.IDLE)
        }
    }

    private fun stopTimer() {
        timerJob?.cancel()
        timerJob = null
    }

    private fun resetInactivityTimer() {
        val delayMs = inactivityDelayMs
        if (delayMs == null || !dimsEnabled || state.value != State.IDLE) return stopTimer()
        idleDeadlineMs = uptimeMs.asLong + delayMs
        if (timerJob?.isActive != true) timerJob = scope.launch { dimOnceLeftAlone() }
    }

    private suspend fun dimOnceLeftAlone() {
        while (true) {
            val leftMs = idleDeadlineMs - uptimeMs.asLong
            if (leftMs <= 0L) break
            delay(leftMs)
        }
        for (remaining in COUNTDOWN_SECONDS downTo 1) {
            updatePhase(State.COUNTDOWN, countdownSeconds = remaining)
            delay(MS_PER_SECOND)
        }
        updatePhase(State.ACTIVE)
    }

    private fun updatePhase(
        phase: State,
        countdownSeconds: Int = 0,
    ) {
        setState(phase)
        publishChrome(countdownSeconds)
    }

    private fun publishChrome(countdownSeconds: Int = _chrome.value.countdownSeconds) {
        val phase = state.value
        val showHint = !streamingHintSuppressed && isStreaming && phase == State.IDLE
        val seconds = if (phase == State.COUNTDOWN) countdownSeconds else 0
        _chrome.value = ChromeState(phase = phase, countdownSeconds = seconds, showStreamingHint = showHint)
    }

    companion object {
        internal const val INACTIVITY_DELAY_MS = 15_000L
        internal const val INTERACTION_DEBOUNCE_MS = 500L
        internal const val COUNTDOWN_SECONDS = 5
        internal const val MS_PER_SECOND = 1_000L
    }
}
