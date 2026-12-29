// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.SoundAloneState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

internal const val MEDIA_SESSION_TAG = "dish-pc-sound"
internal const val EXTRA_SLOT_RESERVATION_PREV = "android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_PREVIOUS"
internal const val EXTRA_SLOT_RESERVATION_NEXT = "android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_NEXT"

internal const val SOUND_MEDIA_ACTIONS: Long =
    PlaybackState.ACTION_PLAY or
        PlaybackState.ACTION_PAUSE or
        PlaybackState.ACTION_PLAY_PAUSE

internal fun soundMediaMetadata(context: Context): MediaMetadata =
    MediaMetadata
        .Builder()
        .putString(MediaMetadata.METADATA_KEY_TITLE, context.getString(R.string.dish_pc_sound))
        .putString(MediaMetadata.METADATA_KEY_ARTIST, context.getString(R.string.app_name))
        .build()

internal fun soundPlaybackState(isPlaying: Boolean): PlaybackState {
    val state = if (isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
    val speed = if (isPlaying) 1f else 0f
    return PlaybackState
        .Builder()
        .setActions(SOUND_MEDIA_ACTIONS)
        .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, speed)
        .build()
}

internal fun soundSessionSlotReservationExtras(): Bundle =
    Bundle().apply {
        putBoolean(EXTRA_SLOT_RESERVATION_PREV, true)
        putBoolean(EXTRA_SLOT_RESERVATION_NEXT, true)
    }

/**
 * Owns the single platform [MediaSession] for a PC's sound taken alone (D-91).
 *
 * Neither metadata line ever carries the PC's name (`PC sound` / `Dish`), because Android renders
 * system media controls on the lock screen regardless of the notification's privacy setting.
 * No duration is set, so Android draws no seek bar, and the skip-previous / skip-next slots are
 * reserved empty so no extra action slides into them.
 */
@Singleton
class SoundMediaSession
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        private var session: MediaSession? = null
        private var onPlay: (() -> Unit)? = null
        private var onPause: (() -> Unit)? = null

        val token: MediaSession.Token? get() = session?.sessionToken

        fun setCallbacks(
            onPlay: () -> Unit,
            onPause: () -> Unit,
        ) {
            this.onPlay = onPlay
            this.onPause = onPause
        }

        @Synchronized
        fun sync(state: SoundAloneState): MediaSession.Token? =
            when (state) {
                SoundAloneState.Hidden -> {
                    release()
                    null
                }
                is SoundAloneState.Playing -> updateSession(isPlaying = true)
                is SoundAloneState.Paused -> updateSession(isPlaying = false)
            }

        @Synchronized
        fun release() {
            val existing = session ?: return
            session = null
            existing.isActive = false
            existing.release()
        }

        private fun updateSession(isPlaying: Boolean): MediaSession.Token {
            val active = session ?: createSession().also { session = it }
            active.setMetadata(soundMediaMetadata(context))
            active.setPlaybackState(soundPlaybackState(isPlaying))
            active.isActive = true
            return active.sessionToken
        }

        private fun createSession(): MediaSession =
            MediaSession(context, MEDIA_SESSION_TAG).apply {
                setExtras(soundSessionSlotReservationExtras())
                setCallback(SessionCallback(), Handler(Looper.getMainLooper()))
            }

        private inner class SessionCallback : MediaSession.Callback() {
            override fun onPlay() {
                onPlay?.invoke()
            }

            override fun onPause() {
                onPause?.invoke()
            }
        }
    }
