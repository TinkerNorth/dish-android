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

class LowPowerManager(
    private val scope: CoroutineScope,
    private val uptimeMs: () -> Long = SystemClock::uptimeMillis,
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
    private var timerJob: Job? = null

    fun setInactivityDelayMs(delayMs: Long?) {
        inactivityDelayMs = delayMs
        lastIdleResetAtMs = Long.MIN_VALUE
        if (state.value == State.IDLE && dimsEnabled) {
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
        when (state.value) {
            State.ACTIVE, State.COUNTDOWN -> {
                lastIdleResetAtMs = Long.MIN_VALUE
                stopTimer()
                updatePhase(State.IDLE)
                resetInactivityTimer()
            }
            State.IDLE -> {
                val now = uptimeMs()
                if (lastIdleResetAtMs != Long.MIN_VALUE && now - lastIdleResetAtMs < INTERACTION_DEBOUNCE_MS) {
                    return
                }
                lastIdleResetAtMs = now
                resetInactivityTimer()
            }
        }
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
        stopTimer()
        val delayMs = inactivityDelayMs ?: return
        if (!dimsEnabled || state.value != State.IDLE) return
        timerJob =
            scope.launch {
                delay(delayMs)
                for (remaining in COUNTDOWN_SECONDS downTo 1) {
                    updatePhase(State.COUNTDOWN, countdownSeconds = remaining)
                    delay(MS_PER_SECOND)
                }
                updatePhase(State.ACTIVE)
            }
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
