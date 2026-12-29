// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.drawable.Icon
import android.media.session.MediaSession
import android.os.Build
import android.os.Bundle
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.SoundAloneState
import com.tinkernorth.dish.source.notification.SOUND_CHANNEL
import com.tinkernorth.dish.source.notification.SOUND_NOTIFICATION_ID
import com.tinkernorth.dish.source.notification.openDishAsItWasLeft

// Android posts and takes down a service's own notification late, under its bare id, over whatever is
// there by then. The sound's notification that Dish posts itself has this tag too, out of its reach.
internal const val POSTED_SOUND_TAG = "dish.sound.posted"

private const val SOUND_NOTIFICATION_GROUP = "dish.sound"
private const val SOUND_OPEN_REQUEST = 10
private const val SOUND_TOGGLE_REQUEST = 11
private const val SOUND_STOP_REQUEST = 12
private const val SOUND_DISMISS_REQUEST = 13

internal fun NotificationManager.postSound(notification: Notification) {
    notify(POSTED_SOUND_TAG, SOUND_NOTIFICATION_ID, notification)
    cancel(SOUND_NOTIFICATION_ID)
}

internal fun NotificationManager.cancelSound() {
    cancel(POSTED_SOUND_TAG, SOUND_NOTIFICATION_ID)
    cancel(SOUND_NOTIFICATION_ID)
}

// Android 13+ (API 33+) builds the system media control directly from MediaSession.PlaybackState;
// Android 7-12 (API 24-32) draws MediaStyle from the notification's own actions (Pause/Play in
// compact slot 0, followed by Stop).
internal fun includesLegacyMediaActions(sdkInt: Int): Boolean = sdkInt < Build.VERSION_CODES.TIRAMISU

/**
 * Separate notification for a PC's sound taken alone (D-91).
 *
 * The controllers' ongoing notification never changes because of sound, and this notification
 * carries its own title (`Dish · Playing sound`), body (`Sound from <PC>`, PC name last),
 * lock-screen public version (omitting the PC's name), and [MediaSession] token.
 */
internal fun soundNotification(
    context: Context,
    state: SoundAloneState,
    token: MediaSession.Token?,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Notification {
    val pcName = soundPcNameFor(context, state)
    val isPlaying = state is SoundAloneState.Playing
    return if (hasNotificationChannels(sdkInt)) {
        soundNotificationApi26(context, pcName, isPlaying, token, sdkInt)
    } else {
        soundNotificationPre26(context, pcName, isPlaying, token)
    }
}

@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.O)
private fun hasNotificationChannels(sdkInt: Int): Boolean = sdkInt >= Build.VERSION_CODES.O

@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
private fun hasForegroundServiceBehavior(sdkInt: Int): Boolean = sdkInt >= Build.VERSION_CODES.S

private fun soundPcNameFor(
    context: Context,
    state: SoundAloneState,
): String =
    when (state) {
        is SoundAloneState.Playing -> state.pcName
        is SoundAloneState.Paused -> state.pcName
        SoundAloneState.Hidden -> context.getString(R.string.satellite_fallback_name)
    }

@RequiresApi(Build.VERSION_CODES.O)
private fun soundNotificationApi26(
    context: Context,
    pcName: String,
    isPlaying: Boolean,
    token: MediaSession.Token?,
    sdkInt: Int,
): Notification {
    val title = context.getString(R.string.dish_dish_playing_sound)
    val body = context.getString(R.string.dish_sound_from_s, pcName)
    val publicVersion =
        Notification
            .Builder(context, SOUND_CHANNEL)
            .setSmallIcon(R.drawable.ic_dish_connected)
            .setContentTitle(title)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .build()
    val builder =
        Notification
            .Builder(context, SOUND_CHANNEL)
            .setSmallIcon(R.drawable.ic_dish_connected)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openDishAsItWasLeft(context, SOUND_OPEN_REQUEST))
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setGroup(SOUND_NOTIFICATION_GROUP)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
    if (hasForegroundServiceBehavior(sdkInt)) {
        builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    }
    if (!isPlaying) {
        builder.setDeleteIntent(streamingButtonIntent(context, StreamingService.ACTION_DISMISS_PAUSED_SOUND, SOUND_DISMISS_REQUEST))
    }
    val style = Notification.MediaStyle()
    if (token != null) style.setMediaSession(token)
    if (includesLegacyMediaActions(sdkInt)) {
        addLegacyActionsApi26(context, builder, isPlaying)
        style.setShowActionsInCompactView(0)
    }
    builder.setStyle(style)
    return builder.build()
}

@RequiresApi(Build.VERSION_CODES.O)
private fun addLegacyActionsApi26(
    context: Context,
    builder: Notification.Builder,
    isPlaying: Boolean,
) {
    val toggleIcon = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow
    val toggleLabel = if (isPlaying) R.string.sound_notification_pause else R.string.sound_notification_play
    val toggleIntent = streamingButtonIntent(context, StreamingService.ACTION_TOGGLE_SOUND_PLAY_PAUSE, SOUND_TOGGLE_REQUEST)
    builder.addAction(
        Notification.Action
            .Builder(Icon.createWithResource(context, toggleIcon), context.getString(toggleLabel), toggleIntent)
            .build(),
    )
    val stopIntent = streamingButtonIntent(context, StreamingService.ACTION_STOP_SOUND, SOUND_STOP_REQUEST)
    builder.addAction(
        Notification.Action
            .Builder(Icon.createWithResource(context, R.drawable.ic_stop), context.getString(R.string.dish_stop), stopIntent)
            .build(),
    )
}

private fun soundNotificationPre26(
    context: Context,
    pcName: String,
    isPlaying: Boolean,
    token: MediaSession.Token?,
): Notification {
    val title = context.getString(R.string.dish_dish_playing_sound)
    val body = context.getString(R.string.dish_sound_from_s, pcName)
    val toggleIcon = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow
    val toggleLabel = if (isPlaying) R.string.sound_notification_pause else R.string.sound_notification_play
    val publicVersion =
        NotificationCompat
            .Builder(context, SOUND_CHANNEL)
            .setSmallIcon(R.drawable.ic_dish_connected)
            .setContentTitle(title)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .build()
    val extras =
        Bundle().apply {
            putString(Notification.EXTRA_TEMPLATE, Notification.MediaStyle::class.java.name)
            putIntArray(Notification.EXTRA_COMPACT_ACTIONS, intArrayOf(0))
            if (token != null) putParcelable(Notification.EXTRA_MEDIA_SESSION, token)
        }
    val builder =
        NotificationCompat
            .Builder(context, SOUND_CHANNEL)
            .setSmallIcon(R.drawable.ic_dish_connected)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openDishAsItWasLeft(context, SOUND_OPEN_REQUEST))
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setGroup(SOUND_NOTIFICATION_GROUP)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .addExtras(extras)
            .addAction(
                toggleIcon,
                context.getString(toggleLabel),
                streamingButtonIntent(context, StreamingService.ACTION_TOGGLE_SOUND_PLAY_PAUSE, SOUND_TOGGLE_REQUEST),
            ).addAction(
                R.drawable.ic_stop,
                context.getString(R.string.dish_stop),
                streamingButtonIntent(context, StreamingService.ACTION_STOP_SOUND, SOUND_STOP_REQUEST),
            )
    if (!isPlaying) {
        builder.setDeleteIntent(streamingButtonIntent(context, StreamingService.ACTION_DISMISS_PAUSED_SOUND, SOUND_DISMISS_REQUEST))
    }
    return builder.build()
}
