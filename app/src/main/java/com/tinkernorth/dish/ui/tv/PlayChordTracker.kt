// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.tv

import android.view.KeyEvent

/** Chord outcome detected on a physical gamepad during Play (D-97, D-99, D-100). */
enum class PlayChordEvent {
    NONE,
    SUMMON_OVERLAY,
    TOGGLE_SESSION_MODE,
}

/**
 * Tracks D-97 / D-99 / D-100 controller chords on TV and handheld Play surfaces:
 * - `LB + RB + Select + Start` simultaneously -> [PlayChordEvent.SUMMON_OVERLAY]
 * - `Hold Select + Start >= 600 ms` -> [PlayChordEvent.SUMMON_OVERLAY]
 * - `Hold Start >= 800 ms` (with no other chord button held) -> [PlayChordEvent.TOGGLE_SESSION_MODE]
 */
class PlayChordTracker(
    private val overlayHoldMs: Long = OVERLAY_HOLD_MS,
    private val modeToggleHoldMs: Long = MODE_TOGGLE_HOLD_MS,
) {
    private var lbDown = false
    private var rbDown = false
    private var selectDown = false
    private var startDown = false
    private var selectStartDownAtMs: Long? = null
    private var startOnlyDownAtMs: Long? = null
    private var overlayFiredForHold = false
    private var modeFiredForHold = false

    fun reset() {
        lbDown = false
        rbDown = false
        selectDown = false
        startDown = false
        selectStartDownAtMs = null
        startOnlyDownAtMs = null
        overlayFiredForHold = false
        modeFiredForHold = false
    }

    fun onKeyEvent(
        keyCode: Int,
        isDown: Boolean,
        nowMs: Long,
    ): PlayChordEvent {
        if (!updateTrackedButton(keyCode, isDown)) {
            if (isDown) startOnlyDownAtMs = null
            return PlayChordEvent.NONE
        }
        val allFour = lbDown && rbDown && selectDown && startDown
        if (allFour && !overlayFiredForHold) {
            overlayFiredForHold = true
            startOnlyDownAtMs = null
            selectStartDownAtMs = null
            return PlayChordEvent.SUMMON_OVERLAY
        }
        updateHoldStarts(nowMs)
        return checkHoldTimers(nowMs)
    }

    /** Polled periodically (~16 ms) while buttons are held so holds fire even without key-repeat events. */
    fun checkHoldTimers(nowMs: Long): PlayChordEvent {
        val ssStart = selectStartDownAtMs
        if (ssStart != null && !overlayFiredForHold && nowMs - ssStart >= overlayHoldMs) {
            overlayFiredForHold = true
            return PlayChordEvent.SUMMON_OVERLAY
        }
        val startOnly = startOnlyDownAtMs
        if (startOnly != null && !modeFiredForHold && nowMs - startOnly >= modeToggleHoldMs) {
            modeFiredForHold = true
            return PlayChordEvent.TOGGLE_SESSION_MODE
        }
        return PlayChordEvent.NONE
    }

    private fun updateTrackedButton(
        keyCode: Int,
        isDown: Boolean,
    ): Boolean =
        when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_L1 -> {
                lbDown = isDown
                true
            }
            KeyEvent.KEYCODE_BUTTON_R1 -> {
                rbDown = isDown
                true
            }
            KeyEvent.KEYCODE_BUTTON_SELECT -> {
                selectDown = isDown
                true
            }
            KeyEvent.KEYCODE_BUTTON_START -> {
                startDown = isDown
                true
            }
            else -> false
        }

    private fun updateHoldStarts(nowMs: Long) {
        if (selectDown && startDown) {
            if (selectStartDownAtMs == null) selectStartDownAtMs = nowMs
            startOnlyDownAtMs = null
        } else {
            selectStartDownAtMs = null
            if (!selectDown && !startDown) overlayFiredForHold = false
        }
        val startAlone = startDown && !selectDown && !lbDown && !rbDown
        if (startAlone) {
            if (startOnlyDownAtMs == null) startOnlyDownAtMs = nowMs
        } else {
            startOnlyDownAtMs = null
            if (!startDown) modeFiredForHold = false
        }
    }

    companion object {
        const val OVERLAY_HOLD_MS = 600L
        const val MODE_TOGGLE_HOLD_MS = 800L
    }
}
