// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.lowpower

import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import java.util.Locale

// The pre-dim countdown; countdownSecondsShown says what each tick reads.
private class DimCountdown(
    seconds: Int,
    private val label: android.widget.TextView,
    private val onFinished: () -> Unit,
) : CountDownTimer(seconds * MS_PER_SECOND, MS_PER_SECOND) {
    override fun onTick(millisUntilFinished: Long) {
        val secondsRemaining = countdownSecondsShown(millisUntilFinished)
        label.text = String.format(Locale.getDefault(), "%d", secondsRemaining)
    }

    override fun onFinish() = onFinished()
}

class LowPowerManager(
    private val window: Window,
    private val uptimeMs: () -> Long = SystemClock::uptimeMillis,
) : AbstractStateSource<LowPowerManager.State>(State.IDLE) {
    data class Views(
        val llCountdownBanner: LinearLayout,
        val tvCountdownSeconds: TextView,
        val llStreamingHint: LinearLayout,
    )

    var views: Views? = null

    enum class State { IDLE, COUNTDOWN, ACTIVE }

    private var isStreaming = false
    private var dimsEnabled = false
    private var streamingHintSuppressed = false
    private var inactivityDelayMs: Long? = INACTIVITY_DELAY_MS
    private var lastIdleResetAtMs = Long.MIN_VALUE

    private var savedBrightness = -1f
    private val inactivityHandler = Handler(Looper.getMainLooper())
    private var countdownTimer: CountDownTimer? = null

    private val inactivityRunnable = Runnable { startCountdown() }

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
        views?.llStreamingHint?.visibility = View.GONE
    }

    /** Manually enters the OLED dim overlay right away (e.g. from the session bar's Dim button). */
    fun dimNow() {
        if (!isStreaming) return
        inactivityHandler.removeCallbacks(inactivityRunnable)
        countdownTimer?.cancel()
        countdownTimer = null
        enter()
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
        applyStreamingHintVisibility()
    }

    fun onUserInteraction() {
        when (state.value) {
            State.ACTIVE -> {
                lastIdleResetAtMs = Long.MIN_VALUE
                exit()
                resetInactivityTimer()
            }
            State.COUNTDOWN -> {
                lastIdleResetAtMs = Long.MIN_VALUE
                countdownTimer?.cancel()
                countdownTimer = null
                views?.llCountdownBanner?.visibility = View.GONE
                setState(State.IDLE)
                resetInactivityTimer()
                applyStreamingHintVisibility()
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
        inactivityHandler.removeCallbacks(inactivityRunnable)
        exit()
    }

    private fun resetInactivityTimer() {
        inactivityHandler.removeCallbacks(inactivityRunnable)
        val delay = inactivityDelayMs ?: return
        if (state.value == State.IDLE) {
            inactivityHandler.postDelayed(inactivityRunnable, delay)
        }
    }

    private fun startCountdown() {
        val v = views ?: return
        setState(State.COUNTDOWN)
        v.llCountdownBanner.visibility = View.VISIBLE
        applyStreamingHintVisibility()
        v.tvCountdownSeconds.text = String.format(Locale.getDefault(), "%d", COUNTDOWN_SECONDS)
        countdownTimer?.cancel()
        countdownTimer = DimCountdown(COUNTDOWN_SECONDS, v.tvCountdownSeconds, ::enter).start()
    }

    private fun enter() {
        setState(State.ACTIVE)
        val v = views ?: return
        v.llCountdownBanner.visibility = View.GONE
        applyStreamingHintVisibility()
        val lp = window.attributes
        savedBrightness = lp.screenBrightness
        lp.screenBrightness = MIN_BRIGHTNESS
        window.attributes = lp
    }

    private fun exit() {
        if (state.value == State.IDLE) return
        setState(State.IDLE)
        countdownTimer?.cancel()
        countdownTimer = null
        views?.llCountdownBanner?.visibility = View.GONE
        val lp = window.attributes
        lp.screenBrightness = if (savedBrightness >= 0) savedBrightness else -1f
        window.attributes = lp
        savedBrightness = -1f
        applyStreamingHintVisibility()
    }

    private fun applyStreamingHintVisibility() {
        val v = views ?: return
        v.llStreamingHint.visibility =
            if (!streamingHintSuppressed && isStreaming && state.value == State.IDLE) View.VISIBLE else View.GONE
    }

    companion object {
        private const val INACTIVITY_DELAY_MS = 15_000L
        internal const val INTERACTION_DEBOUNCE_MS = 500L
        private const val COUNTDOWN_SECONDS = 5
        private const val MIN_BRIGHTNESS = 0.01f
    }
}

private const val MS_PER_SECOND = 1000L

// Counts the second in progress: a tick lands just after its whole second (4999 ms left reads
// "5", 999 ms reads "1"), and one landing exactly on it (3000 ms) already reads the next up, "4".
internal fun countdownSecondsShown(millisUntilFinished: Long): Long {
    val wholeSecondsLeft = millisUntilFinished / MS_PER_SECOND
    return wholeSecondsLeft + 1
}
