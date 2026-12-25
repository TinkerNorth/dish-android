// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ScreenController
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Pure decision for one OS audio-focus callback on an active PC sound session (D-91). */
internal enum class SoundFocusAction {
    NONE,
    MUTE_LOCALLY,
    UNMUTE_LOCALLY,
    STOP_SOUND_HERE,
}

internal fun soundFocusActionFor(focusChange: Int): SoundFocusAction =
    when (focusChange) {
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
        -> SoundFocusAction.MUTE_LOCALLY
        AudioManager.AUDIOFOCUS_GAIN -> SoundFocusAction.UNMUTE_LOCALLY
        AudioManager.AUDIOFOCUS_LOSS -> SoundFocusAction.STOP_SOUND_HERE
        else -> SoundFocusAction.NONE
    }

internal data class ActiveSoundTarget(
    val connectionId: String,
    val withPicture: Boolean,
)

internal fun activeSoundTargetOf(screens: Map<String, PcScreen>): ActiveSoundTarget? {
    val entry = screens.entries.firstOrNull { (_, screen) -> screen.viewing?.sound == true } ?: return null
    return ActiveSoundTarget(
        connectionId = entry.key,
        withPicture = entry.value.viewing?.picture != null,
    )
}

/**
 * Handles OS audio focus and `ACTION_AUDIO_BECOMING_NOISY` (headphone unplug) for PC sound (D-91):
 * - Transient loss (phone call, navigation prompt): silences locally and returns when focus resumes.
 * - Permanent loss or noisy output: stops sound on this device with `audio: "none"` (never
 *   `"picture"`, so no other device ever starts playing by itself). When sound was taken alone,
 *   leaves the media control paused so one tap resumes live.
 */
@Singleton
class ScreenSoundFocus
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val screenController: ScreenController,
        private val soundAlone: SoundAloneCoordinator,
        private val serviceLiveness: StreamingServiceLiveness,
        private val scope: CoroutineScope,
    ) {
        private val audioManager: AudioManager? by lazy {
            context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }
        private val focusListener = FocusChangeListener()
        private val noisyReceiver = BecomingNoisyReceiver()
        private var focusRequest: AudioFocusRequest? = null
        private var hasAudioFocus = false
        private var noisyRegistered = false
        private var activeTarget: ActiveSoundTarget? = null
        private var job: Job? = null

        fun start() {
            if (job != null) return
            job =
                scope.launch {
                    screenController.screens.state
                        .map(::activeSoundTargetOf)
                        .distinctUntilChanged()
                        .collect(::onSoundTargetChanged)
                }
            scope.launch {
                serviceLiveness.state.collect(::onServiceLifeChanged)
            }
        }

        private fun onServiceLifeChanged(life: ServiceLife) {
            val needsRetry = life == ServiceLife.LIVE && activeTarget != null && !hasAudioFocus
            if (needsRetry && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                requestFocusApi26()
            }
        }

        internal fun onSoundTargetChanged(next: ActiveSoundTarget?) {
            val previous = activeTarget
            activeTarget = next
            when {
                previous == null && next != null -> acquireAudioFocusAndNoisy()
                previous != null && next == null -> releaseAudioFocusAndNoisy()
            }
        }

        internal fun handleFocusChange(focusChange: Int) {
            val target = activeTarget ?: return
            when (soundFocusActionFor(focusChange)) {
                SoundFocusAction.MUTE_LOCALLY -> screenController.setLocalSoundMuted(target.connectionId, true)
                SoundFocusAction.UNMUTE_LOCALLY -> screenController.setLocalSoundMuted(target.connectionId, false)
                SoundFocusAction.STOP_SOUND_HERE -> stopSoundFromSystem(target)
                SoundFocusAction.NONE -> Unit
            }
        }

        internal fun handleBecomingNoisy() {
            val target = activeTarget ?: return
            stopSoundFromSystem(target)
        }

        private fun stopSoundFromSystem(target: ActiveSoundTarget) {
            if (target.withPicture) {
                scope.launch { screenController.silenceTheSound(target.connectionId) }
            } else {
                soundAlone.pauseFromSystem(target.connectionId)
            }
        }

        private fun acquireAudioFocusAndNoisy() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                requestFocusApi26()
            }
            if (!noisyRegistered) {
                ContextCompat.registerReceiver(
                    context,
                    noisyReceiver,
                    IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                noisyRegistered = true
            }
        }

        private fun releaseAudioFocusAndNoisy() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                abandonFocusApi26()
            }
            if (noisyRegistered) {
                context.unregisterReceiver(noisyReceiver)
                noisyRegistered = false
            }
        }

        @RequiresApi(Build.VERSION_CODES.O)
        private fun requestFocusApi26() {
            val manager = audioManager ?: return
            val attributes =
                AudioAttributes
                    .Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_UNKNOWN)
                    .build()
            val request =
                AudioFocusRequest
                    .Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attributes)
                    .setOnAudioFocusChangeListener(focusListener)
                    .build()
            focusRequest = request
            hasAudioFocus = manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        @RequiresApi(Build.VERSION_CODES.O)
        private fun abandonFocusApi26() {
            val request = focusRequest ?: return
            focusRequest = null
            hasAudioFocus = false
            audioManager?.abandonAudioFocusRequest(request)
        }

        private inner class FocusChangeListener : AudioManager.OnAudioFocusChangeListener {
            override fun onAudioFocusChange(focusChange: Int) = handleFocusChange(focusChange)
        }

        private inner class BecomingNoisyReceiver : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                    handleBecomingNoisy()
                }
            }
        }
    }
