// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import com.tinkernorth.dish.source.notification.NOTIFICATIONS_PERMISSION
import com.tinkernorth.dish.source.notification.NotificationAccess
import com.tinkernorth.dish.source.notification.NotificationAccessSource
import com.tinkernorth.dish.source.notification.STREAMING_CHANNEL
import com.tinkernorth.dish.source.notification.hasNotificationPrompt
import com.tinkernorth.dish.source.store.NotificationAskStore
import javax.inject.Inject
import javax.inject.Singleton

// Where turning Dish's notifications on goes from here: Android's prompt, Dish's page of
// notification settings, or the streaming channel's own page.
internal enum class NotificationsRoute { PROMPT, DISH_SETTINGS, CHANNEL_SETTINGS }

// Android shows its notifications prompt to an app that has not asked yet, and once more after one
// refusal, when it offers a rationale. After a second refusal it answers by itself.
internal fun androidStillPrompts(
    askedBefore: Boolean,
    offersRationale: Boolean,
): Boolean = !askedBefore || offersRationale

internal fun notificationsRouteFor(
    access: NotificationAccess,
    sdkInt: Int,
    stillPrompts: Boolean,
): NotificationsRoute =
    when (access) {
        NotificationAccess.ALLOWED -> NotificationsRoute.DISH_SETTINGS
        NotificationAccess.OFF_FOR_STREAMING -> NotificationsRoute.CHANNEL_SETTINGS
        NotificationAccess.OFF_FOR_DISH -> routeForDishsSwitch(sdkInt, stillPrompts)
    }

private fun routeForDishsSwitch(
    sdkInt: Int,
    stillPrompts: Boolean,
): NotificationsRoute {
    val canPrompt = hasNotificationPrompt(sdkInt) && stillPrompts
    return if (canPrompt) NotificationsRoute.PROMPT else NotificationsRoute.DISH_SETTINGS
}

internal fun dishsNotificationSettings(context: Context): Intent =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    }

// A channel exists only from Android 8, which is also the first Android that can switch one off.
internal fun streamingChannelSettings(context: Context): Intent =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, STREAMING_CHANNEL)
    } else {
        dishsNotificationSettings(context)
    }

// Hands a screen the way to turn Dish's notifications on that Android still allows there.
@Singleton
class NotificationsAsks
    @Inject
    constructor(
        private val access: NotificationAccessSource,
        private val asks: NotificationAskStore,
    ) {
        // While the screen is being created: Android takes a result callback only before it starts.
        fun register(
            activity: ComponentActivity,
            onRefused: () -> Unit = {},
        ): NotificationsAsk = NotificationsAsk(activity, access, asks, onRefused)
    }

class NotificationsAsk internal constructor(
    private val activity: ComponentActivity,
    private val access: NotificationAccessSource,
    private val asks: NotificationAskStore,
    private val onRefused: () -> Unit,
) {
    private val prompt = activity.registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onPromptAnswered)

    internal fun routeNow(): NotificationsRoute {
        val stillPrompts = androidStillPrompts(asks.state.value.promptShown, offersRationale())
        return notificationsRouteFor(access.state.value, Build.VERSION.SDK_INT, stillPrompts)
    }

    fun turnOn() =
        when (routeNow()) {
            NotificationsRoute.PROMPT -> showThePrompt()
            NotificationsRoute.DISH_SETTINGS -> activity.startActivity(dishsNotificationSettings(activity))
            NotificationsRoute.CHANNEL_SETTINGS -> activity.startActivity(streamingChannelSettings(activity))
        }

    private fun showThePrompt() {
        asks.notePromptShown()
        prompt.launch(NOTIFICATIONS_PERMISSION)
    }

    private fun onPromptAnswered(granted: Boolean) {
        access.refresh()
        if (!granted) onRefused()
    }

    private fun offersRationale(): Boolean = ActivityCompat.shouldShowRequestPermissionRationale(activity, NOTIFICATIONS_PERMISSION)
}
