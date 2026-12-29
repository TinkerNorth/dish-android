// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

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
import com.tinkernorth.dish.composer.ServiceLife
import com.tinkernorth.dish.composer.StreamingServiceLiveness
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.system.TvFormFactor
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
class ScreenSoundFocus internal constructor(
    private val context: Context,
    private val screenController: ScreenController,
    private val soundAlone: SoundAloneCoordinator,
    private val serviceLiveness: StreamingServiceLiveness,
    private val scope: CoroutineScope,
    private val sdkInt: () -> Int,
    private val isTelevision: () -> Boolean = { false },
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        screenController: ScreenController,
        soundAlone: SoundAloneCoordinator,
        serviceLiveness: StreamingServiceLiveness,
        scope: CoroutineScope,
        tvFormFactor: TvFormFactor,
    ) : this(
        context = context,
        screenController = screenController,
        soundAlone = soundAlone,
        serviceLiveness = serviceLiveness,
        scope = scope,
        sdkInt = { Build.VERSION.SDK_INT },
        isTelevision = { tvFormFactor.isTelevision },
    )

    internal constructor(
        context: Context,
        screenController: ScreenController,
        soundAlone: SoundAloneCoordinator,
        serviceLiveness: StreamingServiceLiveness,
        scope: CoroutineScope,
    ) : this(
        context = context,
        screenController = screenController,
        soundAlone = soundAlone,
        serviceLiveness = serviceLiveness,
        scope = scope,
        sdkInt = { Build.VERSION.SDK_INT },
        isTelevision = { false },
    )

    private val lock = Any()
    private val audioManager: AudioManager? by lazy {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    private val focusListener = FocusChangeListener()
    private val noisyReceiver = BecomingNoisyReceiver()
    private var focusRequest: AudioFocusRequest? = null
    private var legacyFocusRequested = false
    private var hasAudioFocus = false
    private var noisyRegistered = false
    private var activeTarget: ActiveSoundTarget? = null
    private var job: Job? = null

    internal val isNoisyRegistered: Boolean
        get() = synchronized(lock) { noisyRegistered }

    fun start() {
        synchronized(lock) {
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
    }

    internal fun onServiceLifeChanged(life: ServiceLife) {
        synchronized(lock) {
            if (life == ServiceLife.LIVE && activeTarget != null && !hasAudioFocus) {
                requestFocusLocked()
            }
        }
    }

    internal fun onSoundTargetChanged(next: ActiveSoundTarget?) {
        synchronized(lock) {
            val previous = activeTarget
            activeTarget = next
            when {
                previous == null && next != null -> acquireAudioFocusAndNoisyLocked()
                previous != null && next == null -> releaseAudioFocusAndNoisyLocked()
            }
        }
    }

    internal fun handleFocusChange(focusChange: Int) {
        val target = synchronized(lock) { activeTarget } ?: return
        when (soundFocusActionFor(focusChange)) {
            SoundFocusAction.MUTE_LOCALLY -> screenController.setLocalSoundMuted(target.connectionId, true)
            SoundFocusAction.UNMUTE_LOCALLY -> screenController.setLocalSoundMuted(target.connectionId, false)
            SoundFocusAction.STOP_SOUND_HERE -> stopSoundFromSystem(target)
            SoundFocusAction.NONE -> Unit
        }
    }

    internal fun handleBecomingNoisy() {
        // Android TV / HDMI boxes (e.g. NVIDIA Shield + AVR) broadcast ACTION_AUDIO_BECOMING_NOISY
        // during transient HDMI mode/HDCP renegotiations. There is no headphone-to-handset-speaker
        // leak on TV, and native SoundThread already reopens AAudio automatically after disconnect.
        if (isTelevision()) return
        val target = synchronized(lock) { activeTarget } ?: return
        stopSoundFromSystem(target)
    }

    private fun stopSoundFromSystem(target: ActiveSoundTarget) {
        screenController.setLocalSoundMuted(target.connectionId, true)
        if (target.withPicture) {
            scope.launch { screenController.silenceTheSound(target.connectionId) }
        } else {
            soundAlone.pauseFromSystem(target.connectionId)
        }
    }

    private fun acquireAudioFocusAndNoisyLocked() {
        requestFocusLocked()
        if (!isTelevision() && !noisyRegistered) {
            ContextCompat.registerReceiver(
                context,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_EXPORTED,
            )
            noisyRegistered = true
        }
    }

    private fun releaseAudioFocusAndNoisyLocked() {
        abandonFocusLocked()
        if (noisyRegistered) {
            try {
                context.unregisterReceiver(noisyReceiver)
            } catch (_: IllegalArgumentException) {
                // Already unregistered by the platform.
            }
            noisyRegistered = false
        }
    }

    private fun requestFocusLocked() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && sdkInt() >= Build.VERSION_CODES.O) {
            requestFocusApi26Locked()
        } else {
            requestFocusPre26Locked()
        }
    }

    private fun abandonFocusLocked() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && sdkInt() >= Build.VERSION_CODES.O) {
            abandonFocusApi26Locked()
        } else {
            abandonFocusPre26Locked()
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun requestFocusApi26Locked() {
        val manager = audioManager ?: return
        val attributes =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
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
    private fun abandonFocusApi26Locked() {
        val request = focusRequest ?: return
        focusRequest = null
        hasAudioFocus = false
        audioManager?.abandonAudioFocusRequest(request)
    }

    private fun requestFocusPre26Locked() {
        val manager = audioManager ?: return
        val granted =
            runCatching {
                val method =
                    AudioManager::class.java.getMethod(
                        "requestAudioFocus",
                        AudioManager.OnAudioFocusChangeListener::class.java,
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                    )
                method.invoke(manager, focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) ==
                    AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }.getOrDefault(false)
        legacyFocusRequested = true
        hasAudioFocus = granted
    }

    private fun abandonFocusPre26Locked() {
        if (!legacyFocusRequested) return
        legacyFocusRequested = false
        hasAudioFocus = false
        val manager = audioManager ?: return
        try {
            val method =
                AudioManager::class.java.getMethod(
                    "abandonAudioFocus",
                    AudioManager.OnAudioFocusChangeListener::class.java,
                )
            method.invoke(manager, focusListener)
        } catch (_: ReflectiveOperationException) {
            // AudioManager contract unavailable in host unit test stubs.
        }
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
