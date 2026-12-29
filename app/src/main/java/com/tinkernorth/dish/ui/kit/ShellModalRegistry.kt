// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Tracks how many Dish-owned Compose modals (sheets, dialogs, drawers) are currently mounted
 * inside an Activity so `MainActivity.onWindowFocusChanged(false)` preserves held gamepad inputs
 * while focus moves to Dish's own dialog window, and shell-level `Escape` handling yields cleanly.
 */
@Stable
class ShellModalRegistry {
    private val mutableActiveCount = MutableStateFlow(0)

    val activeCount: StateFlow<Int> = mutableActiveCount.asStateFlow()

    fun hasActiveModal(): Boolean = mutableActiveCount.value > 0

    fun enter() {
        mutableActiveCount.update { it + 1 }
    }

    fun exit() {
        mutableActiveCount.update { (it - 1).coerceAtLeast(0) }
    }
}

private val NoopModalGuard: @Composable () -> Unit = {}

/**
 * Activity-scoped hook installed inside every [DishModalBottomSheet] and shell dialog window
 * (`ui/common/DishModalGamepadGuard.kt`) to register modal presence and forward known-gamepad
 * events back to `GamepadActivityHost` without leaking controller navigation into Compose UI.
 */
val LocalDishModalGuard = staticCompositionLocalOf<@Composable () -> Unit> { NoopModalGuard }

/** Activity-scoped registry of open Dish Compose modals. */
val LocalShellModalRegistry = staticCompositionLocalOf<ShellModalRegistry?> { null }
