// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.hotpath.overlay.TouchpadState
import com.tinkernorth.dish.ui.common.GamepadTouchView

/**
 * Reusable zero-allocation latch for the UI-thread -> resend-thread handoff of a
 * [GamepadTouchView.GamepadState], mirroring [MouseReportLatch]. Neither thread calls `copy()`.
 */
internal class GamepadReportLatch {
    @Volatile private var reported: GamepadTouchView.GamepadState? = null

    private val snapshot = GamepadTouchView.GamepadState()
    private var snapshotTaken = false

    val hasReported: Boolean get() = reported != null
    val resent: GamepadTouchView.GamepadState get() = snapshot

    fun record(state: GamepadTouchView.GamepadState) {
        reported = state
    }

    fun refreshResendSnapshot(): Boolean {
        val live = reported ?: return false
        val changed = !snapshotTaken || live != snapshot
        if (!changed) return false
        snapshot.buttons = live.buttons
        snapshot.hatSwitch = live.hatSwitch
        snapshot.leftX = live.leftX
        snapshot.leftY = live.leftY
        snapshot.rightX = live.rightX
        snapshot.rightY = live.rightY
        snapshot.leftTrigger = live.leftTrigger
        snapshot.rightTrigger = live.rightTrigger
        snapshotTaken = true
        return true
    }
}

/**
 * Reusable zero-allocation latch for the UI-thread -> resend-thread handoff of a [TouchpadState],
 * mirroring [MouseReportLatch]. Replaces `state.copy()` on both button clicks and 125 Hz resends.
 */
internal class TouchpadReportLatch {
    @Volatile private var reported: TouchpadState? = null

    private val clickFrame = TouchpadState()
    private val emptyFingers = TouchpadState()
    private val snapshot = TouchpadState()
    private var snapshotTaken = false

    val hasReported: Boolean get() = reported != null
    val resent: TouchpadState get() = snapshot

    fun record(state: TouchpadState) {
        reported = state
    }

    fun latestClickFrame(
        buttonPressed: Boolean,
        nowMs: Long,
    ): TouchpadState {
        clickFrame.copyFrom(reported ?: emptyFingers)
        clickFrame.buttonPressed = buttonPressed
        clickFrame.eventTimeMs = nowMs
        return clickFrame
    }

    fun refreshResendSnapshot(): Boolean {
        val live = reported ?: return false
        val changed = !snapshotTaken || live != snapshot
        if (!changed) return false
        snapshot.copyFrom(live)
        snapshotTaken = true
        return true
    }
}
