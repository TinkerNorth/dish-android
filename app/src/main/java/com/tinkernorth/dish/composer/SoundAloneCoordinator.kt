// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.session.MediaSession
import android.util.Log
import androidx.core.content.ContextCompat
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.system.TvFormFactor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * State of a PC's sound taken alone on this device (without a picture here), driving the separate
 * sound notification and platform [MediaSession] (D-91).
 */
sealed interface SoundAloneState {
    data object Hidden : SoundAloneState

    data class Playing(
        val connectionId: String,
        val pcName: String,
    ) : SoundAloneState

    data class Paused(
        val connectionId: String,
        val pcName: String,
    ) : SoundAloneState
}

internal fun soundAloneStateAfter(
    current: SoundAloneState,
    screens: Map<String, PcScreen>,
    connections: List<ConnectionSummary>,
    ignoringStreamId: Long? = null,
): SoundAloneState {
    val labelById = connections.associate { it.id to it.label }
    val playingEntry =
        screens.entries.firstOrNull { (_, screen) ->
            val v = screen.viewing
            v != null && v.picture == null && v.sound && v.streamId != ignoringStreamId
        }
    if (playingEntry != null) {
        val id = playingEntry.key
        return SoundAloneState.Playing(id, labelById[id] ?: id)
    }
    val paused = current as? SoundAloneState.Paused ?: return SoundAloneState.Hidden
    val screen = screens[paused.connectionId]
    return if (canKeepPausedSound(screen)) {
        paused.copy(pcName = labelById[paused.connectionId] ?: paused.pcName)
    } else {
        SoundAloneState.Hidden
    }
}

// A paused control stays until the person dismisses it, another device takes the sound, this
// device starts showing the picture, or the PC can no longer give sound (grant refused, session
// lost, or the app closed). Sound taken alone with no Dish-launched app stays paused too.
internal fun canKeepPausedSound(screen: PcScreen?): Boolean {
    val state = screen?.takeIf { it.grant.granted && it.viewing?.picture == null }?.state ?: return false
    val reason = screen.ended?.reason
    val sessionOver =
        reason == EndReason.APP_EXITED ||
            reason == EndReason.CLOSED ||
            reason == EndReason.DISABLED_BY_HOST ||
            reason == EndReason.SHUTDOWN
    val audio = state.audio
    val soundTakenElsewhere = audio.route != SoundRoute.OFF && audio.on != ScreenPlace.Nowhere && audio.on != ScreenPlace.Here
    return !sessionOver && !soundTakenElsewhere
}

/**
 * Coordinates the sound-alone session lifecycle, platform [MediaSession], and paused-state cleanup
 * outside [StreamingService] so a paused media control survives foreground release until dismissed
 * or invalidated (D-91).
 */
@Singleton
class SoundAloneCoordinator
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val screenController: ScreenController,
        private val hub: ConnectionCoordinator,
        private val mediaSession: SoundMediaSession,
        private val serviceLiveness: StreamingServiceLiveness,
        private val scope: CoroutineScope,
        private val tvFormFactor: TvFormFactor,
    ) {
        internal constructor(
            context: Context,
            screenController: ScreenController,
            hub: ConnectionCoordinator,
            mediaSession: SoundMediaSession,
            serviceLiveness: StreamingServiceLiveness,
            scope: CoroutineScope,
        ) : this(
            context = context,
            screenController = screenController,
            hub = hub,
            mediaSession = mediaSession,
            serviceLiveness = serviceLiveness,
            scope = scope,
            tvFormFactor = TvFormFactor(isTelevision = false),
        )

        private val _state = MutableStateFlow<SoundAloneState>(SoundAloneState.Hidden)
        val state: StateFlow<SoundAloneState> = _state.asStateFlow()

        @Volatile private var pendingPauseStreamId: Long? = null
        private var job: Job? = null

        fun start() {
            if (tvFormFactor.isTelevision || job != null) return
            mediaSession.setCallbacks(onPlay = ::playFromControl, onPause = ::pauseFromControl)
            job =
                scope.launch {
                    combine(screenController.screens.state, hub.connections, ::Pair).collect(::reconcile)
                }
        }

        fun syncSessionToken(current: SoundAloneState): MediaSession.Token? =
            if (tvFormFactor.isTelevision) null else mediaSession.sync(current)

        fun togglePlayPauseFromNotification() {
            if (tvFormFactor.isTelevision) return
            when (_state.value) {
                is SoundAloneState.Playing -> pauseFromControl()
                is SoundAloneState.Paused -> playFromControl()
                SoundAloneState.Hidden -> Unit
            }
        }

        fun pauseFromControl() {
            if (tvFormFactor.isTelevision) return
            val playing = _state.value as? SoundAloneState.Playing ?: return
            pause(playing.connectionId, playing.pcName)
        }

        fun pauseFromSystem(connectionId: String) {
            if (tvFormFactor.isTelevision) return
            val playing = _state.value as? SoundAloneState.Playing
            if (playing != null && playing.connectionId == connectionId) {
                pause(playing.connectionId, playing.pcName)
                return
            }
            scope.launch { screenController.silenceTheSound(connectionId) }
        }

        fun playFromControl() {
            if (tvFormFactor.isTelevision) return
            val paused = _state.value as? SoundAloneState.Paused ?: return
            pendingPauseStreamId = null
            scope.launch { screenController.takeTheSoundHere(paused.connectionId) }
        }

        fun stopSoundAlone() {
            val id =
                when (val current = _state.value) {
                    is SoundAloneState.Playing -> current.connectionId
                    is SoundAloneState.Paused -> current.connectionId
                    SoundAloneState.Hidden -> null
                }
            pendingPauseStreamId = null
            _state.value = SoundAloneState.Hidden
            mediaSession.release()
            cancelSoundNotification()
            if (id != null) {
                scope.launch { screenController.silenceTheSound(id) }
            }
        }

        fun dismissPaused() {
            if (_state.value !is SoundAloneState.Paused) return
            pendingPauseStreamId = null
            _state.value = SoundAloneState.Hidden
            mediaSession.release()
            cancelSoundNotification()
        }

        fun clearOnStopAll() {
            pendingPauseStreamId = null
            _state.value = SoundAloneState.Hidden
            mediaSession.release()
            cancelSoundNotification()
        }

        private fun pause(
            connectionId: String,
            pcName: String,
        ) {
            pendingPauseStreamId =
                screenController.screens
                    .screenOf(connectionId)
                    ?.viewing
                    ?.streamId
            val next = SoundAloneState.Paused(connectionId, pcName)
            _state.value = next
            mediaSession.sync(next)
            scope.launch { screenController.silenceTheSound(connectionId) }
        }

        private fun reconcile(pair: Pair<Map<String, PcScreen>, List<ConnectionSummary>>) {
            if (tvFormFactor.isTelevision) return
            val (screens, connections) = pair
            val ignoring = pendingPauseStreamId
            if (ignoring != null && screens.values.none { it.viewing?.streamId == ignoring }) {
                pendingPauseStreamId = null
            }
            val previous = _state.value
            val next = soundAloneStateAfter(previous, screens, connections, ignoringStreamId = pendingPauseStreamId)
            if (next == previous) return
            _state.value = next
            val token = mediaSession.sync(next)
            if (next is SoundAloneState.Playing && serviceLiveness.state.value == ServiceLife.GONE) {
                startServiceForSound()
            } else if (serviceLiveness.state.value == ServiceLife.GONE) {
                syncDetachedNotification(next, token)
            }
        }

        private fun startServiceForSound() {
            serviceLiveness.markStarting()
            try {
                ContextCompat.startForegroundService(context, Intent(context, StreamingService::class.java))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "foreground service start refused for sound: ${e.message}")
                serviceLiveness.markGone()
            }
        }

        private fun syncDetachedNotification(
            next: SoundAloneState,
            token: MediaSession.Token?,
        ) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            when (next) {
                SoundAloneState.Hidden -> nm.cancel(SOUND_NOTIFICATION_ID)
                is SoundAloneState.Paused -> nm.notify(SOUND_NOTIFICATION_ID, soundNotification(context, next, token))
                is SoundAloneState.Playing -> Unit
            }
        }

        private fun cancelSoundNotification() {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.cancel(SOUND_NOTIFICATION_ID)
        }

        private companion object {
            const val TAG = "SoundAloneCoordinator"
        }
    }
