// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.R

@Immutable
enum class DishPlace(
    @StringRes val labelRes: Int,
    @DrawableRes val iconRes: Int,
) {
    HOME(R.string.nav_home, R.drawable.ic_dish_connected),
    CONTROLLERS(R.string.nav_controllers, R.drawable.ic_gamepad),
    CONNECTIONS(R.string.nav_connections, R.drawable.ic_satellite),
    SETTINGS(R.string.nav_settings, R.drawable.ic_settings),
}
