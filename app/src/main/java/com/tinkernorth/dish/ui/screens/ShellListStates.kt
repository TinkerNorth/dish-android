// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable

@Stable
internal class ShellListStates(
    val home: LazyListState,
    val controllers: LazyListState,
    val connections: LazyListState,
    val settings: LazyListState,
) {
    fun forPlace(place: DishPlace): LazyListState =
        when (place) {
            DishPlace.HOME -> home
            DishPlace.CONTROLLERS -> controllers
            DishPlace.CONNECTIONS -> connections
            DishPlace.SETTINGS -> settings
        }
}
