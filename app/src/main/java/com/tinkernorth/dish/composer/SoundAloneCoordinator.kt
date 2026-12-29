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
import com.tinkernorth.dish.source.screen.ScreenResult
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
            reason == EndReason.SHUTDOWN ||
            reason == EndReason.ADMIN_STOPPED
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

        private val lock = Any()
        private val _state = MutableStateFlow<SoundAloneState>(SoundAloneState.Hidden)
        val state: StateFlow<SoundAloneState> = _state.asStateFlow()

        private var pendingPauseStreamId: Long? = null
        private var pendingResumeConnectionId: String? = null
        private var job: Job? = null

        fun start() {
            synchronized(lock) {
                if (tvFormFactor.isTelevision || job != null) return
                mediaSession.setCallbacks(onPlay = ::playFromControl, onPause = ::pauseFromControl)
                job =
                    scope.launch {
                        combine(screenController.screens.state, hub.connections, ::Pair).collect(::reconcile)
                    }
            }
        }

        fun syncSessionToken(current: SoundAloneState): MediaSession.Token? =
            if (tvFormFactor.isTelevision) null else synchronized(lock) { mediaSession.sync(current) }

        fun togglePlayPauseFromNotification() {
            if (tvFormFactor.isTelevision) return
            when (synchronized(lock) { _state.value }) {
                is SoundAloneState.Playing -> pauseFromControl()
                is SoundAloneState.Paused -> playFromControl()
                SoundAloneState.Hidden -> Unit
            }
        }

        fun pauseFromControl() {
            if (tvFormFactor.isTelevision) return
            val playing = synchronized(lock) { _state.value as? SoundAloneState.Playing } ?: return
            pause(playing.connectionId, playing.pcName)
        }

        fun pauseFromSystem(connectionId: String) {
            if (tvFormFactor.isTelevision) return
            screenController.setLocalSoundMuted(connectionId, true)
            val playing = synchronized(lock) { _state.value as? SoundAloneState.Playing }
            if (playing != null && playing.connectionId == connectionId) {
                pause(playing.connectionId, playing.pcName)
                return
            }
            scope.launch { screenController.silenceTheSound(connectionId) }
        }

        fun playFromControl() {
            if (tvFormFactor.isTelevision) return
            val paused = startResumeFromPausedLocked() ?: return
            scope.launch {
                val result = screenController.takeTheSoundHere(paused.connectionId)
                finishResumeAttempt(paused.connectionId, result)
            }
        }

        private fun startResumeFromPausedLocked(): SoundAloneState.Paused? =
            synchronized(lock) {
                val paused = _state.value as? SoundAloneState.Paused ?: return null
                pendingPauseStreamId = null
                val playing = SoundAloneState.Playing(paused.connectionId, paused.pcName)
                // Start the foreground service inside the MediaSession/notification allowlist window
                // before awaiting the HTTP write so Android 15+ never refuses background promotion.
                if (serviceLiveness.state.value == ServiceLife.GONE) {
                    pendingResumeConnectionId = paused.connectionId
                    _state.value = playing
                    mediaSession.sync(playing)
                    if (!startServiceForSound()) {
                        pendingResumeConnectionId = null
                        _state.value = paused
                        val token = mediaSession.sync(paused)
                        syncDetachedNotification(paused, token)
                        return null
                    }
                } else {
                    pendingResumeConnectionId = paused.connectionId
                    _state.value = playing
                    mediaSession.sync(playing)
                }
                paused
            }

        private fun finishResumeAttempt(
            connectionId: String,
            result: ScreenResult,
        ) {
            synchronized(lock) {
                if (pendingResumeConnectionId == connectionId) {
                    pendingResumeConnectionId = null
                }
                if (result != ScreenResult.DONE) {
                    val current = _state.value as? SoundAloneState.Playing
                    if (current != null && current.connectionId == connectionId) {
                        val reverted = SoundAloneState.Paused(connectionId, current.pcName)
                        _state.value = reverted
                        val token = mediaSession.sync(reverted)
                        if (serviceLiveness.state.value == ServiceLife.GONE) {
                            syncDetachedNotification(reverted, token)
                        }
                    }
                }
            }
            reconcile(screenController.screens.state.value to hub.connections.value)
        }

        fun stopSoundAlone() {
            val id =
                synchronized(lock) {
                    val targetId =
                        when (val current = _state.value) {
                            is SoundAloneState.Playing -> current.connectionId
                            is SoundAloneState.Paused -> current.connectionId
                            SoundAloneState.Hidden -> null
                        }
                    pendingPauseStreamId = null
                    pendingResumeConnectionId = null
                    _state.value = SoundAloneState.Hidden
                    mediaSession.release()
                    cancelSoundNotification()
                    targetId
                }
            if (id != null) {
                screenController.setLocalSoundMuted(id, true)
                scope.launch { screenController.silenceTheSound(id) }
            }
        }

        fun dismissPaused() {
            synchronized(lock) {
                if (_state.value !is SoundAloneState.Paused) return
                pendingPauseStreamId = null
                pendingResumeConnectionId = null
                _state.value = SoundAloneState.Hidden
                mediaSession.release()
                cancelSoundNotification()
            }
        }

        fun clearOnStopAll() {
            synchronized(lock) {
                pendingPauseStreamId = null
                pendingResumeConnectionId = null
                _state.value = SoundAloneState.Hidden
                mediaSession.release()
                cancelSoundNotification()
            }
        }

        private fun pause(
            connectionId: String,
            pcName: String,
        ) {
            screenController.setLocalSoundMuted(connectionId, true)
            synchronized(lock) {
                pendingResumeConnectionId = null
                pendingPauseStreamId =
                    screenController.screens
                        .screenOf(connectionId)
                        ?.viewing
                        ?.streamId
                val next = SoundAloneState.Paused(connectionId, pcName)
                _state.value = next
                mediaSession.sync(next)
            }
            scope.launch { screenController.silenceTheSound(connectionId) }
        }

        private fun reconcile(pair: Pair<Map<String, PcScreen>, List<ConnectionSummary>>) {
            if (tvFormFactor.isTelevision) return
            val silenceAfterRefusal = reconcileLocked(pair)
            if (silenceAfterRefusal != null) {
                screenController.setLocalSoundMuted(silenceAfterRefusal, true)
                scope.launch { screenController.silenceTheSound(silenceAfterRefusal) }
            }
        }

        private fun reconcileLocked(pair: Pair<Map<String, PcScreen>, List<ConnectionSummary>>): String? =
            synchronized(lock) {
                val (screens, connections) = pair
                val ignoring = pendingPauseStreamId
                if (ignoring != null && screens.values.none { it.viewing?.streamId == ignoring }) {
                    pendingPauseStreamId = null
                }
                val previous = _state.value
                val resumingId = pendingResumeConnectionId
                if (resumingId != null && previous is SoundAloneState.Playing && previous.connectionId == resumingId) {
                    val liveHere = screens[resumingId]?.viewing?.let { it.picture == null && it.sound } == true
                    if (!liveHere) return null
                    pendingResumeConnectionId = null
                }
                val next = soundAloneStateAfter(previous, screens, connections, ignoringStreamId = pendingPauseStreamId)
                if (next == previous) return null
                applyReconciledStateLocked(next, screens)
            }

        private fun applyReconciledStateLocked(
            next: SoundAloneState,
            screens: Map<String, PcScreen>,
        ): String? {
            _state.value = next
            val token = mediaSession.sync(next)
            if (next is SoundAloneState.Playing && serviceLiveness.state.value == ServiceLife.GONE) {
                if (!startServiceForSound()) {
                    pendingPauseStreamId = screens[next.connectionId]?.viewing?.streamId
                    val reverted = SoundAloneState.Paused(next.connectionId, next.pcName)
                    _state.value = reverted
                    val pausedToken = mediaSession.sync(reverted)
                    syncDetachedNotification(reverted, pausedToken)
                    return next.connectionId
                }
            } else if (serviceLiveness.state.value == ServiceLife.GONE) {
                syncDetachedNotification(next, token)
            }
            return null
        }

        private fun startServiceForSound(): Boolean {
            serviceLiveness.markStarting()
            return try {
                ContextCompat.startForegroundService(context, Intent(context, StreamingService::class.java))
                true
            } catch (e: IllegalStateException) {
                Log.w(TAG, "foreground service start refused for sound: ${e.message}")
                serviceLiveness.markGone()
                false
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
