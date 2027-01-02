// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

internal val STREAMING_BUTTON_ACTIONS =
    listOf(
        StreamingService.ACTION_STOP_ALL,
        StreamingService.ACTION_TOGGLE_MIC,
        StreamingService.ACTION_NOTICE_DISMISSED,
        StreamingService.ACTION_TOGGLE_SOUND_PLAY_PAUSE,
        StreamingService.ACTION_STOP_SOUND,
        StreamingService.ACTION_DISMISS_PAUSED_SOUND,
    )

/** What one start command asks of the service; every unknown action is a re-assert. */
internal enum class StreamingCommand {
    STOP_ALL,
    TOGGLE_MIC,
    NOTE_DISMISSAL,
    TOGGLE_SOUND_PLAY_PAUSE,
    STOP_SOUND,
    DISMISS_PAUSED_SOUND,
    REASSERT,
}

internal fun streamingCommandFor(action: String?): StreamingCommand =
    when (action) {
        StreamingService.ACTION_STOP_ALL -> StreamingCommand.STOP_ALL
        StreamingService.ACTION_TOGGLE_MIC -> StreamingCommand.TOGGLE_MIC
        StreamingService.ACTION_NOTICE_DISMISSED -> StreamingCommand.NOTE_DISMISSAL
        StreamingService.ACTION_TOGGLE_SOUND_PLAY_PAUSE -> StreamingCommand.TOGGLE_SOUND_PLAY_PAUSE
        StreamingService.ACTION_STOP_SOUND -> StreamingCommand.STOP_SOUND
        StreamingService.ACTION_DISMISS_PAUSED_SOUND -> StreamingCommand.DISMISS_PAUSED_SOUND
        else -> StreamingCommand.REASSERT
    }

internal enum class ServiceAnswer { PROMOTE, HAND_TO_THE_BUTTONS }

internal fun serviceAnswerFor(command: StreamingCommand): ServiceAnswer =
    when (command) {
        StreamingCommand.REASSERT -> ServiceAnswer.PROMOTE
        StreamingCommand.STOP_ALL,
        StreamingCommand.TOGGLE_MIC,
        StreamingCommand.NOTE_DISMISSAL,
        StreamingCommand.TOGGLE_SOUND_PLAY_PAUSE,
        StreamingCommand.STOP_SOUND,
        StreamingCommand.DISMISS_PAUSED_SOUND,
        -> ServiceAnswer.HAND_TO_THE_BUTTONS
    }

// A button's intent: a foreground-priority broadcast to Dish's own package, which reaches only a
// process that is up, never starts the service, and does not queue behind background broadcasts.
internal fun streamingButtonIntent(
    context: Context,
    action: String,
    requestCode: Int,
): PendingIntent =
    PendingIntent.getBroadcast(
        context,
        requestCode,
        Intent(action).setPackage(context.packageName).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

/**
 * What the notification's and the tile's buttons do, answered in one place: their broadcasts land
 * here, and the service hands over the same actions when an older build's notification still sends
 * them to it.
 */
@Singleton
class StreamingActions
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val stop: StreamingStop,
        private val micIndicator: MicIndicatorCoordinator,
        private val service: StreamingServiceHandle,
        private val soundAlone: SoundAloneCoordinator,
    ) {
        private val buttons = Buttons()

        // At process start, on the main thread, where the receiver then runs.
        fun install() {
            val filter = IntentFilter()
            STREAMING_BUTTON_ACTIONS.forEach(filter::addAction)
            ContextCompat.registerReceiver(context, buttons, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }

        internal fun handle(command: StreamingCommand) =
            when (command) {
                StreamingCommand.STOP_ALL -> stop.stopEverything()
                // The same all-armed-slots toggle the in-app chip lands, so the shade works outside
                // the app; the plan change flows back and repaints every microphone surface.
                StreamingCommand.TOGGLE_MIC -> micIndicator.toggleAll()
                // Nothing stops and nothing is posted: the service only remembers what it said, so it
                // does not post the same thing back at the person who swiped it away.
                StreamingCommand.NOTE_DISMISSAL -> service.noteDismissal()
                StreamingCommand.TOGGLE_SOUND_PLAY_PAUSE -> soundAlone.togglePlayPauseFromNotification()
                StreamingCommand.STOP_SOUND -> soundAlone.stopSoundAlone()
                StreamingCommand.DISMISS_PAUSED_SOUND -> soundAlone.dismissPaused()
                StreamingCommand.REASSERT -> Unit
            }

        private inner class Buttons : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) = handle(streamingCommandFor(intent.action))
        }
    }
