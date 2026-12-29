// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import com.tinkernorth.dish.hotpath.overlay.GamepadActivityHost
import com.tinkernorth.dish.ui.kit.ShellModalRegistry

internal class GamepadGuardHandle(
    private val window: Window,
    private val wrapper: Window.Callback,
    private val original: Window.Callback,
) {
    fun detach() {
        if (window.callback === wrapper) {
            window.callback = original
        }
    }
}

/**
 * Registers an open Compose dialog/sheet in [ShellModalRegistry] and, on phone/tablet form factors,
 * installs a named [GamepadGuardWindowCallback] on the dialog's [Window] so connected physical
 * gamepads keep forwarding to [GamepadActivityHost] instead of driving Compose UI focus (LH-AND-03).
 */
@Composable
internal fun DishModalGamepadGuardEffect(
    gamepadHost: GamepadActivityHost?,
    modalRegistry: ShellModalRegistry?,
    guardGamepad: Boolean,
) {
    DisposableEffect(modalRegistry) {
        modalRegistry?.enter()
        onDispose { modalRegistry?.exit() }
    }
    if (!guardGamepad || gamepadHost == null) return
    val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    DisposableEffect(dialogWindow, gamepadHost) {
        val handle = installGamepadGuardOnWindow(dialogWindow, gamepadHost)
        onDispose { handle?.detach() }
    }
}

internal fun installGamepadGuardOnWindow(
    window: Window,
    gamepadHost: GamepadActivityHost,
): GamepadGuardHandle? {
    val original = window.callback ?: return null
    val wrapper = GamepadGuardWindowCallback(delegate = original, gamepadHost = gamepadHost)
    window.callback = wrapper
    return GamepadGuardHandle(window = window, wrapper = wrapper, original = original)
}

/**
 * Pure decision helper for [GamepadActivityHost.onWindowFocusChanged]: preserves window-fed pads
 * when focus leaves the Activity strictly because one of Dish's own Compose modals is active while
 * the Activity remains `RESUMED` (LH-AND-03).
 */
internal fun shouldPreserveWindowFedPadsOnFocusLoss(
    hasFocus: Boolean,
    hasActiveOwnModal: Boolean,
    isActivityResumed: Boolean,
): Boolean = !hasFocus && hasActiveOwnModal && isActivityResumed

internal class GamepadGuardWindowCallback(
    private val delegate: Window.Callback,
    private val gamepadHost: GamepadActivityHost,
) : Window.Callback by delegate {
    override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
        if (event != null && gamepadHost.dispatchKeyEvent(event)) return true
        return delegate.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent?): Boolean {
        if (event != null && gamepadHost.dispatchGenericMotionEvent(event)) return true
        return delegate.dispatchGenericMotionEvent(event)
    }
}
