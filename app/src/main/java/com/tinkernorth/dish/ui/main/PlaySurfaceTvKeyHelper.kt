// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.view.KeyEvent
import com.tinkernorth.dish.ui.tv.TvMenuKeyAction
import com.tinkernorth.dish.ui.tv.TvPlayKeyAction
import com.tinkernorth.dish.ui.tv.classifyTvMenuKey
import com.tinkernorth.dish.ui.tv.classifyTvPlayKey

internal fun handlePlayTvOverlayKey(
    event: KeyEvent,
    commandBar: PlaySurfaceCommandBarBinder,
    onDismissOverlay: () -> Unit,
    onLeave: () -> Unit,
    onPassThrough: () -> Boolean,
): Boolean {
    val firstDown = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
    return when (classifyTvMenuKey(event.keyCode)) {
        TvMenuKeyAction.CLOSE_MENU -> {
            if (firstDown) onDismissOverlay()
            true
        }
        TvMenuKeyAction.LEAVE_SURFACE -> {
            if (firstDown) {
                onDismissOverlay()
                onLeave()
            }
            true
        }
        TvMenuKeyAction.ACTIVATE -> {
            if (firstDown) commandBar.activateFocusedTvAction()
            true
        }
        TvMenuKeyAction.MOVE_FOCUS -> {
            if (event.action == KeyEvent.ACTION_DOWN) commandBar.handleTvOverlayDpad(event.keyCode)
            true
        }
        TvMenuKeyAction.PASS_THROUGH -> onPassThrough()
    }
}

internal fun handlePlayTvKey(
    event: KeyEvent,
    onSummonOverlay: () -> Unit,
    onLeave: () -> Unit,
    onPassThrough: () -> Boolean,
): Boolean {
    val firstDown = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
    return when (classifyTvPlayKey(event.keyCode, event.source)) {
        TvPlayKeyAction.PASS_THROUGH -> onPassThrough()
        TvPlayKeyAction.LEAVE -> {
            if (firstDown) onLeave()
            true
        }
        TvPlayKeyAction.SUMMON_OVERLAY -> {
            if (firstDown) onSummonOverlay()
            true
        }
        TvPlayKeyAction.FORWARD_GAMEPAD -> onPassThrough()
    }
}
