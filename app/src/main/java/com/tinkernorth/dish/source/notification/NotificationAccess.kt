// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.notification

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

// The permission Android 13 put notifications behind, and the first Android that has a prompt
// for it. Spelled out here: javac inlines either spelling, and lint cannot see an sdkInt
// parameter as the gate for the platform's own constant.
const val NOTIFICATIONS_PERMISSION: String = "android.permission.POST_NOTIFICATIONS"
private const val PROMPT_SDK = 33

fun hasNotificationPrompt(sdkInt: Int): Boolean = sdkInt >= PROMPT_SDK

// The value of NotificationManager.IMPORTANCE_NONE: a channel a person switched off.
internal const val IMPORTANCE_NONE = 0

// Whether a person can see the streaming notification, and if not, which of Android's two
// switches hides it: the one for all of Dish, or the one for the streaming channel alone.
enum class NotificationAccess { ALLOWED, OFF_FOR_DISH, OFF_FOR_STREAMING }

// [streamingImportance] is null where there is no channel to ask: before Android 8, or before
// the channel is declared.
internal fun notificationAccessFor(
    appEnabled: Boolean,
    streamingImportance: Int?,
): NotificationAccess =
    when {
        !appEnabled -> NotificationAccess.OFF_FOR_DISH
        streamingImportance == IMPORTANCE_NONE -> NotificationAccess.OFF_FOR_STREAMING
        else -> NotificationAccess.ALLOWED
    }

/**
 * Whether Android shows Dish's streaming notification. Both switches live in Android's settings
 * and can move at any time, so this is read at process start, each time a screen of Dish comes
 * back (the way home from those settings), when a screen asks, and, from Android 9, whenever
 * Android says a block changed.
 */
@Singleton
class NotificationAccessSource
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) : AbstractStateSource<NotificationAccess>(NotificationAccess.ALLOWED) {
        private val blockChanges = BlockChanges()

        fun install() {
            refresh()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) listenForBlockChanges()
        }

        override fun onStart(owner: LifecycleOwner) = refresh()

        fun refresh() {
            val notifications = NotificationManagerCompat.from(context)
            val streaming = notifications.getNotificationChannelCompat(STREAMING_CHANNEL)
            setState(notificationAccessFor(notifications.areNotificationsEnabled(), streaming?.importance))
        }

        // Android sends these to the app they are about and to nobody else.
        @RequiresApi(Build.VERSION_CODES.P)
        private fun listenForBlockChanges() {
            val changes =
                IntentFilter().apply {
                    addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
                    addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
                }
            ContextCompat.registerReceiver(context, blockChanges, changes, ContextCompat.RECEIVER_NOT_EXPORTED)
        }

        private inner class BlockChanges : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) = refresh()
        }
    }
