// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.notification.STREAMING_CHANNEL
import com.tinkernorth.dish.source.notification.openDishAsItWasLeft
import com.tinkernorth.dish.source.notification.theLaunchersIntent
import com.tinkernorth.dish.ui.common.EXTRA_FLOAT_TILE

internal const val STREAMING_NOTIFICATION_ID = 0x1D15

// The stop and the microphone toggle are the tile menu's own requests, so both surfaces hold the
// same intents.
private const val OPEN_REQUEST = 0
private const val STOP_REQUEST = 1
private const val MIC_REQUEST = 2
private const val FLOAT_REQUEST = 3
private const val DISMISSED_REQUEST = 5

/**
 * Draws the streaming notification as [notice] decided it.
 *
 * It is posted at once: Android may hold a foreground service's notification back for ten
 * seconds, and a session a person has just started should not go that long unannounced. Its
 * words are private, since the body names the host, and the lock screen of a phone that hides
 * private notifications gets a version that says only what state Dish is in. A swipe is reported
 * back, so a notification a person sent away is not posted straight back at them.
 */
internal fun streamingNotification(
    context: Context,
    snapshot: StreamingSnapshot,
    notice: StreamingNotice,
): Notification {
    val words = streamingBody(context, snapshot, notice.kind)
    val builder =
        statusLine(context, notice.kind)
            .setContentText(words)
            .setStyle(NotificationCompat.BigTextStyle().bigText(words))
            .setContentIntent(openDishAsItWasLeft(context, OPEN_REQUEST))
            .setDeleteIntent(tellTheServiceItWasSwiped(context))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(statusLine(context, notice.kind).build())
            .setRequestPromotedOngoing(notice.isLive)
    micNotificationUiFor(snapshot.micState)?.let { mic -> builder.setSubText(context.getString(mic.stateRes)) }
    notice.actions.forEach { action -> builder.addAction(buttonFor(context, action)) }
    showTimeAway(builder, notice.awaySinceMs)
    fillChip(context, builder, notice.chip)
    return builder.build()
}

// What both the notification and its lock-screen version are: the state, as an ongoing status
// line that makes no sound.
private fun statusLine(
    context: Context,
    kind: StreamingBodyKind,
): NotificationCompat.Builder =
    NotificationCompat
        .Builder(context, STREAMING_CHANNEL)
        .setSmallIcon(R.drawable.ic_dish_connected)
        .setContentTitle(context.getString(streamingTitleRes(kind)))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

// With nothing streaming and nothing waiting the service is alive only for held Direct claims, so
// a zero count reads as the paused body rather than "0 streaming".
private fun streamingBody(
    context: Context,
    snapshot: StreamingSnapshot,
    kind: StreamingBodyKind,
): String {
    val count = snapshot.streamingSlots
    val unnamed = context.getString(R.string.satellite_fallback_name)
    val streamingTo = primaryLabelFor(snapshot.connections) ?: unnamed
    val waitingFor = snapshot.waitingHost ?: unnamed
    val resources = context.resources
    return when (kind) {
        StreamingBodyKind.STREAMING -> resources.getQuantityString(R.plurals.streaming_notification_body, count, count, streamingTo)
        StreamingBodyKind.BACKGROUND ->
            resources.getQuantityString(R.plurals.streaming_notification_body_background, count, count, streamingTo)
        StreamingBodyKind.RECONNECTING -> context.getString(R.string.streaming_notification_body_reconnecting, waitingFor)
        StreamingBodyKind.IDLE_STOPPED ->
            resources.getQuantityString(R.plurals.streaming_notification_body_idle_stopped, IDLE_STOP_MINUTES, IDLE_STOP_MINUTES)
        StreamingBodyKind.USB_HOLD -> context.getString(R.string.streaming_notification_body_usb_hold)
    }
}

// A timer that Android itself keeps running, so the notification is never posted just to count.
private fun showTimeAway(
    builder: NotificationCompat.Builder,
    awaySinceMs: Long?,
) {
    if (awaySinceMs == null) {
        builder.setShowWhen(false)
        return
    }
    builder.setWhen(awaySinceMs).setUsesChronometer(true).setShowWhen(true)
}

// The chip takes the timer by itself; only the wait needs words of its own.
private fun fillChip(
    context: Context,
    builder: NotificationCompat.Builder,
    chip: NoticeChip,
) {
    when (chip) {
        NoticeChip.NONE, NoticeChip.TIME_AWAY -> Unit
        NoticeChip.WAITING -> builder.setShortCriticalText(context.getString(R.string.streaming_chip_waiting))
    }
}

// A button that opens no screen says so, which is what lets Android run it without bringing
// anything forward. Unmuting asks for the lock first: a microphone is not something to switch on
// from a locked phone.
private fun buttonFor(
    context: Context,
    action: NoticeAction,
): NotificationCompat.Action =
    when (action) {
        NoticeAction.MUTE_MIC ->
            serviceButton(context, noticeActionGlyphFor(action), R.string.mic_action_mute, StreamingService.ACTION_TOGGLE_MIC, MIC_REQUEST)
                .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MUTE)
                .build()
        NoticeAction.UNMUTE_MIC ->
            serviceButton(
                context,
                noticeActionGlyphFor(action),
                R.string.mic_action_unmute,
                StreamingService.ACTION_TOGGLE_MIC,
                MIC_REQUEST,
            ).setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_UNMUTE)
                .setAuthenticationRequired(true)
                .build()
        NoticeAction.FLOAT ->
            NotificationCompat.Action
                .Builder(noticeActionGlyphFor(action), context.getString(R.string.streaming_notification_float), floatDish(context))
                .build()
        NoticeAction.STOP ->
            serviceButton(
                context,
                noticeActionGlyphFor(action),
                R.string.streaming_notification_stop,
                StreamingService.ACTION_STOP_ALL,
                STOP_REQUEST,
            ).build()
    }

@DrawableRes
internal fun noticeActionGlyphFor(action: NoticeAction): Int =
    when (action) {
        NoticeAction.MUTE_MIC -> R.drawable.ic_mic_off
        NoticeAction.UNMUTE_MIC -> R.drawable.ic_mic
        NoticeAction.FLOAT -> R.drawable.ic_float_tile
        NoticeAction.STOP -> R.drawable.ic_stop
    }

private fun serviceButton(
    context: Context,
    iconRes: Int,
    titleRes: Int,
    serviceAction: String,
    requestCode: Int,
): NotificationCompat.Action.Builder =
    NotificationCompat.Action
        .Builder(iconRes, context.getString(titleRes), askTheService(context, serviceAction, requestCode))
        .setShowsUserInterface(false)

private fun askTheService(
    context: Context,
    serviceAction: String,
    requestCode: Int,
): PendingIntent =
    PendingIntent.getService(
        context,
        requestCode,
        Intent(context, StreamingService::class.java).setAction(serviceAction),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

private fun tellTheServiceItWasSwiped(context: Context): PendingIntent =
    askTheService(context, StreamingService.ACTION_NOTICE_DISMISSED, DISMISSED_REQUEST)

// Opens the main screen and asks it to shrink to the tile at once, so background play is back in
// front of Android without the person's own app being covered. The main screen is brought to the
// top of Dish's own task for it, whatever screen was there: the tile shows the same status light
// over any of them.
private fun floatDish(context: Context): PendingIntent =
    PendingIntent.getActivity(
        context,
        FLOAT_REQUEST,
        theLaunchersIntent(context)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_FLOAT_TILE, true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
