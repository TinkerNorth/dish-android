// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.settings

import androidx.annotation.IdRes
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.IDLE_STOP_MINUTES
import com.tinkernorth.dish.source.notification.NotificationAccess
import com.tinkernorth.dish.source.notification.hasNotificationPrompt
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.system.TileSupport

private const val SCHEME_HTTPS = "https://"
private const val SCHEME_HTTP = "http://"
private const val PATH_SEPARATOR = "/"

// Null for an id that is not a theme chip, which a configuration-change rebind can briefly hand
// over as an empty selection.
internal fun themeModeForChip(
    @IdRes chipId: Int?,
): ThemeMode? =
    when (chipId) {
        R.id.chipThemeLight -> ThemeMode.LIGHT
        R.id.chipThemeDark -> ThemeMode.DARK
        R.id.chipThemeSystem -> ThemeMode.SYSTEM
        else -> null
    }

@IdRes
internal fun chipForThemeMode(mode: ThemeMode): Int =
    when (mode) {
        ThemeMode.LIGHT -> R.id.chipThemeLight
        ThemeMode.DARK -> R.id.chipThemeDark
        ThemeMode.SYSTEM -> R.id.chipThemeSystem
    }

// Null for an id that is not a leave chip, for the same rebind reason as the theme chips.
internal fun leaveBehaviorForChip(
    @IdRes chipId: Int?,
): LeaveBehavior? =
    when (chipId) {
        R.id.chipLeavePause -> LeaveBehavior.PAUSE
        R.id.chipLeaveTile -> LeaveBehavior.TILE
        R.id.chipLeaveBackground -> LeaveBehavior.BACKGROUND
        else -> null
    }

@IdRes
internal fun chipForLeaveBehavior(behavior: LeaveBehavior): Int =
    when (behavior) {
        LeaveBehavior.PAUSE -> R.id.chipLeavePause
        LeaveBehavior.TILE -> R.id.chipLeaveTile
        LeaveBehavior.BACKGROUND -> R.id.chipLeaveBackground
    }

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

// The ongoing notification is how Dish shows it is still streaming off screen, and where its Stop
// button lives. Android also blocks a background toast while notifications are off, so with them
// off a behavior that carries on would do so with nothing to show for it. The warning says which
// of Android's two switches is off, since each is turned on in a different place.
internal enum class LeaveWarning { NONE, NOTIFICATIONS_OFF, STREAMING_NOTICE_OFF }

internal fun leaveWarningFor(
    behavior: LeaveBehavior,
    access: NotificationAccess,
): LeaveWarning {
    if (behavior == LeaveBehavior.PAUSE) return LeaveWarning.NONE
    return when (access) {
        NotificationAccess.ALLOWED -> LeaveWarning.NONE
        NotificationAccess.OFF_FOR_DISH -> LeaveWarning.NOTIFICATIONS_OFF
        NotificationAccess.OFF_FOR_STREAMING -> LeaveWarning.STREAMING_NOTICE_OFF
    }
}

// Android 13 put notifications behind a permission an app has only by asking. The moment a person
// chooses a behavior that carries on is when its notification starts to matter, so that is when
// Dish asks. A channel a person switched off is theirs to switch back on: no prompt reaches it.
internal fun asksForNotifications(
    behavior: LeaveBehavior,
    access: NotificationAccess,
    sdkInt: Int,
): Boolean {
    val isHiddenForAllOfDish = leaveWarningFor(behavior, access) == LeaveWarning.NOTIFICATIONS_OFF
    return isHiddenForAllOfDish && hasNotificationPrompt(sdkInt)
}

internal fun hostOf(url: String): String =
    url
        .removePrefix(SCHEME_HTTPS)
        .removePrefix(SCHEME_HTTP)
        .removeSuffix(PATH_SEPARATOR)
