// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.Leave
import com.tinkernorth.dish.composer.StreamingLifecycle
import com.tinkernorth.dish.di.MainDispatcher
import com.tinkernorth.dish.ui.main.MainActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

// What a person is told at the moment Dish leaves the screen with controllers streaming.
enum class LeaveAnnouncement { STILL_STREAMING, STILL_STREAMING_SLOWER, SOME_PAUSED, PAUSED }

// Nothing is said when nothing was streaming, or when the screen went dark: nobody is looking, and
// the notification on the lock screen says it. From API 34 Android applies its low-latency Wi-Fi
// only to the app in front, so replies may come slower there; below it a second lock covers that.
internal fun leaveAnnouncementFor(
    leave: Leave,
    screenOn: Boolean,
    sdkInt: Int,
): LeaveAnnouncement? {
    val wasStreaming = leave.before.playing.isNotEmpty()
    if (!wasStreaming || !screenOn) return null
    if (!leave.keepsStreaming) return LeaveAnnouncement.PAUSED
    val somePadsPaused = (leave.before.playing - leave.after.playing).isNotEmpty()
    val losesFastWifi = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    return when {
        somePadsPaused -> LeaveAnnouncement.SOME_PAUSED
        losesFastWifi -> LeaveAnnouncement.STILL_STREAMING_SLOWER
        else -> LeaveAnnouncement.STILL_STREAMING
    }
}

@StringRes
internal fun leaveAnnouncementTextFor(announcement: LeaveAnnouncement): Int =
    when (announcement) {
        LeaveAnnouncement.STILL_STREAMING -> R.string.leave_still_streaming
        LeaveAnnouncement.STILL_STREAMING_SLOWER -> R.string.leave_still_streaming_slower
        LeaveAnnouncement.SOME_PAUSED -> R.string.leave_some_paused
        LeaveAnnouncement.PAUSED -> R.string.leave_paused
    }

internal enum class ToastFallback { NONE, NOTIFY }

// Android limits toasts from an app that is not on screen and may block one. From API 30 a toast
// says when it was shown; one that did not is replaced by a notification. Below that it cannot be
// asked, so nothing follows it.
internal fun toastFallbackFor(
    shown: Boolean,
    sdkInt: Int,
): ToastFallback {
    val canAskWhetherItShowed = sdkInt >= Build.VERSION_CODES.R
    return if (canAskWhetherItShowed && !shown) ToastFallback.NOTIFY else ToastFallback.NONE
}

/**
 * Says, at the moment Dish leaves the screen, what its controllers are doing: a two-line toast,
 * the one message that appears over whatever the person opened next. The ongoing streaming
 * notification carries the same state for as long as it lasts, with the buttons a toast cannot
 * have.
 */
@Singleton
class LeaveAnnouncer
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val streaming: StreamingLifecycle,
        private val scope: CoroutineScope,
        @param:MainDispatcher private val main: CoroutineDispatcher,
    ) {
        private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        private val notifications = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        private var job: Job? = null

        fun install() {
            if (job != null) return
            job = scope.launch(main) { streaming.leaves.collect(::announce) }
        }

        private suspend fun announce(leave: Leave) {
            val announcement = leaveAnnouncementFor(leave, power.isInteractive, Build.VERSION.SDK_INT) ?: return
            val words = context.getString(leaveAnnouncementTextFor(announcement))
            val shown = toast(words)
            when (toastFallbackFor(shown, Build.VERSION.SDK_INT)) {
                ToastFallback.NONE -> Unit
                ToastFallback.NOTIFY -> notifyInstead(words)
            }
        }

        // True once Android says the toast is on screen; false when it has not within the grace,
        // or on an Android that cannot say.
        private suspend fun toast(words: String): Boolean {
            val toast = Toast.makeText(context, words, Toast.LENGTH_LONG)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                toast.show()
                return false
            }
            val shown = CompletableDeferred<Unit>()
            toast.addCallback(ShownSignal(shown, notifications))
            toast.show()
            return withTimeoutOrNull(TOAST_GRACE_MS) { shown.await() } != null
        }

        private fun notifyInstead(words: String) {
            ensureChannel()
            notifications.notify(FALLBACK_NOTIFICATION_ID, fallbackNotification(words))
        }

        private fun fallbackNotification(words: String): Notification =
            NotificationCompat
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_dish_connected)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(words)
                .setStyle(NotificationCompat.BigTextStyle().bigText(words))
                .setContentIntent(openDish())
                .setAutoCancel(true)
                .setTimeoutAfter(FALLBACK_SHOWN_MS)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .build()

        private fun openDish(): PendingIntent =
            PendingIntent.getActivity(
                context,
                OPEN_REQUEST,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        // High importance so it pops up as the toast would have, and silent: it is a status line,
        // not an alert.
        private fun ensureChannel() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            if (notifications.getNotificationChannel(CHANNEL_ID) != null) return
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.leave_channel_name),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = context.getString(R.string.leave_channel_description)
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                }
            notifications.createNotificationChannel(channel)
        }

        // A toast that shows after its grace ran out takes back the notification that stood in
        // for it, so the two never say the same thing side by side.
        @RequiresApi(Build.VERSION_CODES.R)
        private class ShownSignal(
            private val shown: CompletableDeferred<Unit>,
            private val notifications: NotificationManager,
        ) : Toast.Callback() {
            override fun onToastShown() {
                notifications.cancel(FALLBACK_NOTIFICATION_ID)
                shown.complete(Unit)
            }
        }

        private companion object {
            const val CHANNEL_ID = "dish.leaving"
            const val FALLBACK_NOTIFICATION_ID = 0x1D17
            const val OPEN_REQUEST = 4
            const val TOAST_GRACE_MS = 2_000L
            const val FALLBACK_SHOWN_MS = 8_000L
        }
    }
