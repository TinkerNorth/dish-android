// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.settings

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.IDLE_STOP_MINUTES
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.TileSupport

private const val SCHEME_HTTPS = "https://"
private const val SCHEME_HTTP = "http://"
private const val PATH_SEPARATOR = "/"

// A tile chosen on another phone and restored onto one with no picture-in-picture pauses when
// Dish is left, so pause is what the screen shows.
internal fun leaveBehaviorShown(
    stored: LeaveBehavior,
    tile: TileSupport,
): LeaveBehavior {
    val isATileThisPhoneCannotFloat = stored == LeaveBehavior.TILE && !tile.canFloat
    return if (isATileThisPhoneCannotFloat) LeaveBehavior.PAUSE else stored
}

// What the chosen leave behavior does, in words: plain ones, or ones that name the idle stop.
internal sealed interface LeaveDetail {
    data class Plain(
        @param:StringRes val textRes: Int,
    ) : LeaveDetail

    data class WithMinutes(
        @param:PluralsRes val textRes: Int,
        val minutes: Int,
    ) : LeaveDetail
}

internal fun leaveDetailFor(
    behavior: LeaveBehavior,
    tile: TileSupport,
): LeaveDetail =
    when (behavior) {
        LeaveBehavior.PAUSE -> LeaveDetail.Plain(R.string.settings_leave_pause_detail)
        LeaveBehavior.TILE -> LeaveDetail.Plain(tileDetailFor(tile))
        LeaveBehavior.BACKGROUND -> LeaveDetail.WithMinutes(R.plurals.settings_leave_background_detail, IDLE_STOP_MINUTES)
    }

@StringRes
private fun tileDetailFor(tile: TileSupport): Int =
    if (tile.floatsOnLeave) R.string.settings_leave_tile_detail else R.string.settings_leave_tile_detail_by_hand

internal fun hostOf(url: String): String =
    url
        .removePrefix(SCHEME_HTTPS)
        .removePrefix(SCHEME_HTTP)
        .removeSuffix(PATH_SEPARATOR)
