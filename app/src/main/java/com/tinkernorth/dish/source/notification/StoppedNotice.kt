// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.IDLE_STOP_MINUTES
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The line background play leaves behind when it ends by itself with nothing left to hold. The
 * streaming notification goes with its service, and without this nothing would say why input
 * stopped. It is an ordinary notification a person can swipe away, and it is taken down as soon
 * as a screen of Dish is in front, where the screen itself says what streams.
 */
@Singleton
class StoppedNotice
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) : DefaultLifecycleObserver {
        private val notifications = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        fun post() = notifications.notify(STOPPED_NOTICE_ID, notice())

        override fun onStart(owner: LifecycleOwner) = notifications.cancel(STOPPED_NOTICE_ID)

        private fun notice(): Notification {
            val why =
                context.resources.getQuantityString(
                    R.plurals.streaming_notification_body_idle_stopped,
                    IDLE_STOP_MINUTES,
                    IDLE_STOP_MINUTES,
                )
            return NotificationCompat
                .Builder(context, STREAMING_CHANNEL)
                .setSmallIcon(R.drawable.ic_dish_connected)
                .setContentTitle(context.getString(R.string.streaming_notification_title_stopped))
                .setContentText(why)
                .setStyle(NotificationCompat.BigTextStyle().bigText(why))
                .setContentIntent(openDishAsItWasLeft(context, OPEN_REQUEST))
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .build()
        }

        private companion object {
            const val OPEN_REQUEST = 6
        }
    }

const val STOPPED_NOTICE_ID = 0x1D18
