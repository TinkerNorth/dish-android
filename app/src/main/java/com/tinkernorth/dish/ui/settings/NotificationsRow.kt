// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.settings

import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.notification.NotificationAccess
import com.tinkernorth.dish.ui.common.NotificationsRoute

// The Notifications card: whether Android shows Dish's notifications, and what its one button does
// about it. Each of Android's two switches is turned on in a different place, and once Android stops
// showing its prompt the button says it leads to Android's settings.
internal data class NotificationsRow(
    @param:StringRes val stateRes: Int,
    @param:StringRes val actionRes: Int,
)

internal fun notificationsRowFor(
    access: NotificationAccess,
    route: NotificationsRoute,
): NotificationsRow = NotificationsRow(notificationsStateFor(access), notificationsActionFor(access, route))

@StringRes
private fun notificationsStateFor(access: NotificationAccess): Int =
    when (access) {
        NotificationAccess.ALLOWED -> R.string.settings_notifications_on
        NotificationAccess.OFF_FOR_DISH -> R.string.settings_notifications_off
        NotificationAccess.OFF_FOR_STREAMING -> R.string.settings_notifications_streaming_off
    }

@StringRes
private fun notificationsActionFor(
    access: NotificationAccess,
    route: NotificationsRoute,
): Int =
    when {
        access == NotificationAccess.ALLOWED -> R.string.settings_notifications_manage
        route == NotificationsRoute.PROMPT -> R.string.settings_notifications_turn_on
        else -> R.string.settings_notifications_turn_on_in_android
    }
