// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.system

import android.os.Build

// What this phone can do with a tile: float one at all (picture-in-picture, API 26, where the
// device has the feature), and float one by itself when Dish is left (API 31).
data class TileSupport(
    val canFloat: Boolean,
    val floatsOnLeave: Boolean,
)

internal fun tileSupportFor(
    sdkInt: Int,
    hasPictureInPicture: Boolean,
): TileSupport {
    val canFloat = hasPictureInPicture && sdkInt >= Build.VERSION_CODES.O
    return TileSupport(canFloat = canFloat, floatsOnLeave = canFloat && sdkInt >= Build.VERSION_CODES.S)
}
