// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.isVisible
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.AudioStreamOverride
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.HostSoundStrategy
import com.tinkernorth.dish.core.model.LiveReconfigurePath
import com.tinkernorth.dish.core.model.SOUND_CHANNELS
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_51
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_71
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamAudioChannelsPreference
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.model.StreamSoundStrategyPreference
import com.tinkernorth.dish.core.model.mergeStreamDomainOverrides
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.screen.AudioOutputDeviceFacts
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ScreenResult
import com.tinkernorth.dish.source.screen.ViewerStatus
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

internal class PlayAudioStreamDeps(
    val screenController: ScreenController,
    val moonlight: MoonlightConnectionManager,
    val hostFeaturesStore: SatelliteHostFeaturesStore,
    val streamSettings: StreamSettingsRepository,
    val themePreferenceStore: ThemePreferenceStore,
)

internal fun createPlayAudioStreamController(
    activity: PlaySurfaceActivity,
    connectionId: String,
    isMoonlight: Boolean,
    quickSettings: PlayQuickSettingsController,
    overlay: PlaySurfacePillController,
    onDismissOverlay: () -> Unit = {},
): PlayAudioStreamController =
    PlayAudioStreamController(
        activity = activity,
        connectionId = connectionId,
        isMoonlight = isMoonlight,
        isTelevision = activity.tvFormFactor.isTelevision,
        deps =
            PlayAudioStreamDeps(
                screenController = activity.screenController,
                moonlight = activity.moonlight,
                hostFeaturesStore = activity.hostFeaturesStore,
                streamSettings = activity.streamSettingsRepository,
                themePreferenceStore = activity.themePreferenceStore,
            ),
        quickSettings = quickSettings,
        onSoundFailed = overlay::showSoundFailed,
        onDismissOverlay = onDismissOverlay,
    )

/**
 * Coordinates the live mid-stream Audio stream popup (D-110) for BOTH Satellite and Moonlight
 * inside [PlaySurfaceActivity]. Mutates strictly [AudioStreamOverride] so Video overrides stay isolated.
 */
@Stable
internal class PlayAudioStreamController(
    private val activity: PlaySurfaceActivity,
    private val connectionId: String,
    private val isMoonlight: Boolean,
    private val isTelevision: Boolean,
    private val deps: PlayAudioStreamDeps,
    private val quickSettings: PlayQuickSettingsController,
    private val onSoundFailed: () -> Unit,
    private val onDismissOverlay: () -> Unit = {},
) {
    private val visible = MutableStateFlow(false)
    private val hasParentState = MutableStateFlow(false)
    private val stagedAudioOverride = MutableStateFlow<AudioStreamOverride?>(null)
    private val pendingRouteConfirm = MutableStateFlow<AudioStreamRouteChoice?>(null)
    private val selectedRouteOverride = MutableStateFlow<AudioStreamRouteChoice?>(null)
    private val localMutedState = MutableStateFlow(false)
    private var containerView: ComposeView? = null
    private var installed = false

    val isOpen: Boolean get() = visible.value

    fun open(
        container: ComposeView,
        hasParent: Boolean = false,
    ) {
        containerView = container
        hasParentState.value = hasParent
        if (!installed) {
            installed = true
            container.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            container.setContent { AudioStreamOverlayContent(onDismiss = ::handleDismissFromOverlay) }
        }
        quickSettings.clearAudioNotice()
        stagedAudioOverride.value = null
        pendingRouteConfirm.value = null
        localMutedState.value = currentLocalMuted()
        visible.value = true
        container.isVisible = true
    }

    private fun handleDismissFromOverlay() {
        stagedAudioOverride.value = null
        pendingRouteConfirm.value = null
        containerView?.let(::close)
        onDismissOverlay()
    }

    fun close(container: ComposeView) {
        visible.value = false
        stagedAudioOverride.value = null
        pendingRouteConfirm.value = null
        container.visibility = View.GONE
    }

    fun dispose() {
        visible.value = false
        stagedAudioOverride.value = null
        pendingRouteConfirm.value = null
    }

    @Composable
    private fun AudioStreamOverlayContent(onDismiss: () -> Unit) {
        val isVisible by visible.collectAsStateWithLifecycle()
        if (!isVisible) return
        AudioStreamOverlayBody(onDismiss = onDismiss)
    }

    @Composable
    private fun AudioStreamOverlayBody(onDismiss: () -> Unit) {
        val hasParent by hasParentState.collectAsStateWithLifecycle()
        val ui = rememberAudioStreamUiSnapshot()
        val callbacks = remember(onDismiss) { createCallbacks(onDismiss) }
        DishTheme(darkTheme = true) {
            PlayAudioStreamOverlay(
                ui = ui,
                isTelevision = isTelevision,
                hasParent = hasParent,
                callbacks = callbacks,
                liveStateCard = { PlayAudioHealthLeaf() },
            )
        }
    }

    @Composable
    private fun rememberAudioStreamUiSnapshot(): PlayAudioStreamUi {
        val screens by deps.screenController.screens.state
            .collectAsStateWithLifecycle()
        val liveVideo by quickSettings.liveVideoOverrideState.collectAsStateWithLifecycle()
        val liveAudio by quickSettings.liveAudioOverrideState.collectAsStateWithLifecycle()
        val staged by stagedAudioOverride.collectAsStateWithLifecycle()
        val confirmRoute by pendingRouteConfirm.collectAsStateWithLifecycle()
        val routeOverride by selectedRouteOverride.collectAsStateWithLifecycle()
        val localMuted by localMutedState.collectAsStateWithLifecycle()
        val notice by quickSettings.audioNoticeState.collectAsStateWithLifecycle()
        val global by deps.streamSettings.globalState.collectAsStateWithLifecycle()
        val perPc by deps.streamSettings.perPcOverrides.collectAsStateWithLifecycle()
        val perGame by deps.streamSettings.perGameOverrides.collectAsStateWithLifecycle()
        val panel by deps.streamSettings.panelState.collectAsStateWithLifecycle()
        val audioOutput by deps.streamSettings.audioOutputState.collectAsStateWithLifecycle()
        val activeAudio = staged ?: liveAudio
        val screen = if (isMoonlight) null else screens[connectionId]
        val appId = quickSettings.currentAppId()
        val combined = mergeStreamDomainOverrides(liveVideo, activeAudio)
        val resolved =
            remember(panel, global, perPc, perGame, combined, appId) {
                deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = combined, panel = panel)
            }
        val input =
            AudioStreamBuildInput(
                screen = screen,
                features = if (isMoonlight) null else deps.hostFeaturesStore.featuresFor(connectionId),
                status = null,
                localMuted = localMuted,
                audioOutput = audioOutput,
                prefs =
                    AudioStreamPrefsInput(
                        effectiveChannels = resolved.effective.audioChannels,
                        effectiveSoundStrategy = resolved.effective.soundStrategy,
                        liveAudio = activeAudio,
                    ),
                uiState =
                    AudioStreamTransientUiInput(
                        routeOverride = routeOverride,
                        confirmRoute = confirmRoute,
                        hasStaged = staged != null,
                        appId = appId,
                        notice = notice,
                    ),
            )
        return buildAudioStreamUi(input)
    }

    /**
     * Isolated 2 Hz telemetry leaf for the live Audio state card so route chips, channel selectors,
     * sound-strategy controls, and save/reset buttons remain at 0 Hz recomposition while open.
     */
    @Composable
    private fun PlayAudioHealthLeaf() {
        val screens by deps.screenController.screens.state
            .collectAsStateWithLifecycle()
        val localMuted by localMutedState.collectAsStateWithLifecycle()
        val tick = rememberAudioHealthTick()
        val screen = if (isMoonlight) null else screens[connectionId]
        val features = if (isMoonlight) null else deps.hostFeaturesStore.featuresFor(connectionId)
        val status = remember(tick, screen, isMoonlight) { currentViewerStatus() }
        val health =
            remember(screen, features, status, localMuted, isMoonlight) {
                buildAudioHealthSnapshot(screen, features, status, localMuted)
            }
        AudioLiveStateCard(health = health)
    }

    private fun buildAudioHealthSnapshot(
        screen: PcScreen?,
        features: HostFeatureSet?,
        status: ViewerStatus?,
        localMuted: Boolean,
    ): PlayAudioHealthSnapshot {
        val hostSupportsSound = isMoonlight || features?.sound != false
        val viewingSound = if (isMoonlight) !localMuted else screen?.viewing?.sound == true
        val numbers = status?.numbers
        val (statusText, statusTone) =
            resolveAudioStatusLine(
                hostSupportsSound = hostSupportsSound,
                viewingSound = viewingSound,
                localMuted = localMuted,
                soundPlaying = numbers?.soundPlaying == true,
                audioPlace = screen?.state?.audio?.on,
                audioRoute = screen?.state?.audio?.route,
            )
        val health = buildLocalAudioHealth(viewingSound && !localMuted, numbers)
        val activeChannels = resolveActiveChannels(screen, numbers)
        return PlayAudioHealthSnapshot(
            statusText = statusText,
            statusTone = statusTone,
            formatText = buildFormatLine(viewingSound, screen?.state?.stream, numbers, activeChannels),
            captureText = formatHostCaptureLine(screen, features),
            bufferText = health.bufferText,
            burstText = health.burstText,
            underrunCount = health.underruns,
        )
    }

    @Composable
    private fun rememberAudioHealthTick(): Long {
        var tick by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(AUDIO_POLL_MS)
                tick++
            }
        }
        return tick
    }

    private fun currentViewerStatus(): ViewerStatus? =
        if (isMoonlight) {
            deps.moonlight.get(connectionId)?.viewerStatus()
        } else {
            deps.screenController.viewerStatus(connectionId)
        }

    private fun currentLocalMuted(): Boolean =
        if (isMoonlight) {
            deps.moonlight.get(connectionId)?.isSoundEnabled == false
        } else {
            deps.screenController.isUserLocalSoundMuted(connectionId)
        }

    private fun createCallbacks(onDismiss: () -> Unit): PlayAudioStreamCallbacks =
        PlayAudioStreamCallbacks(
            route =
                PlayAudioRouteCallbacks(
                    onSelectRoute = ::selectRoute,
                    onConfirmMoveSoundHere = ::confirmMoveSoundHere,
                    onCancelMoveSoundHere = ::cancelMoveSoundHere,
                    onSelectLocalMute = ::selectLocalMute,
                ),
            settings =
                PlayAudioSettingCallbacks(
                    onSelectChannels = ::selectChannels,
                    onSelectSoundStrategy = ::selectSoundStrategy,
                    onUseVirtualSound = ::useVirtualSoundOneTap,
                    onApplyStagedChanges = ::applyStagedChanges,
                    onDiscardStagedChanges = ::discardStagedChanges,
                ),
            scope =
                PlayAudioScopeCallbacks(
                    onSaveForGame = quickSettings::saveAudioForCurrentGame,
                    onSaveForPc = quickSettings::saveAudioForCurrentPc,
                    onResetAudioDefaults = ::resetAudioOverrides,
                ),
            onDismiss = onDismiss,
        )

    private fun selectChannels(channels: StreamAudioChannelsPreference?) {
        val current = stagedAudioOverride.value ?: quickSettings.liveAudioOverrideState.value
        val next = current.copy(channels = channels)
        if (isTelevision && quickSettings.previewAudioReconfigurePath(next) == LiveReconfigurePath.FAST_PATH_3_RECONNECT) {
            stagedAudioOverride.value = next
            return
        }
        stagedAudioOverride.value = null
        quickSettings.applyLiveAudioOverride(next)
    }

    private fun selectSoundStrategy(strategy: StreamSoundStrategyPreference?) {
        val current = stagedAudioOverride.value ?: quickSettings.liveAudioOverrideState.value
        val next = current.copy(soundStrategy = strategy)
        if (stagedAudioOverride.value != null) {
            stagedAudioOverride.value = next
            return
        }
        quickSettings.applyLiveAudioOverride(next)
    }

    private fun useVirtualSoundOneTap() {
        selectSoundStrategy(StreamSoundStrategyPreference.VIRTUAL)
    }

    private fun applyStagedChanges() {
        val pending = stagedAudioOverride.value ?: return
        stagedAudioOverride.value = null
        quickSettings.applyLiveAudioOverride(pending)
    }

    private fun discardStagedChanges() {
        stagedAudioOverride.value = null
    }

    private fun selectRoute(choice: AudioStreamRouteChoice) {
        if (isMoonlight) return
        val audioPlace =
            deps.screenController.screens
                .screenOf(connectionId)
                ?.state
                ?.audio
                ?.on
        val pullingHere = choice == AudioStreamRouteChoice.THIS_DEVICE_ONLY || choice == AudioStreamRouteChoice.HERE_AND_PC
        val currentlyElsewhere = audioPlace is ScreenPlace.Cast || audioPlace == ScreenPlace.AnotherDevice
        if (pullingHere && currentlyElsewhere) {
            pendingRouteConfirm.value = choice
            return
        }
        applyRouteChoice(choice)
    }

    private fun confirmMoveSoundHere() {
        val choice = pendingRouteConfirm.value ?: return
        pendingRouteConfirm.value = null
        applyRouteChoice(choice)
    }

    private fun cancelMoveSoundHere() {
        pendingRouteConfirm.value = null
    }

    private fun applyRouteChoice(choice: AudioStreamRouteChoice) {
        selectedRouteOverride.value = choice
        val v8Route =
            when (choice) {
                AudioStreamRouteChoice.THIS_DEVICE_ONLY -> StreamAudioRouteV8.WITH_STREAM
                AudioStreamRouteChoice.PC_SPEAKERS_ONLY -> StreamAudioRouteV8.PC_ONLY
                AudioStreamRouteChoice.HERE_AND_PC -> StreamAudioRouteV8.BOTH
                AudioStreamRouteChoice.OFF -> StreamAudioRouteV8.OFF
            }
        activity.lifecycleScope.launch {
            val result = deps.screenController.setStreamAudioRoute(connectionId, v8Route)
            if (result == ScreenResult.NOTHING_PLAYABLE) onSoundFailed()
        }
    }

    private fun selectLocalMute(choice: AudioLocalMuteChoice) {
        val muted = choice == AudioLocalMuteChoice.MUTED_LOCALLY
        localMutedState.value = muted
        if (isMoonlight) {
            deps.moonlight.get(connectionId)?.setSound(!muted)
            return
        }
        deps.screenController.setUserLocalSoundMuted(connectionId, muted)
    }

    private fun resetAudioOverrides() {
        stagedAudioOverride.value = null
        quickSettings.resetAudioLiveToDefaults()
    }

    private data class AudioStreamPrefsInput(
        val effectiveChannels: StreamAudioChannelsPreference,
        val effectiveSoundStrategy: StreamSoundStrategyPreference,
        val liveAudio: AudioStreamOverride,
    )

    private data class AudioStreamTransientUiInput(
        val routeOverride: AudioStreamRouteChoice?,
        val confirmRoute: AudioStreamRouteChoice?,
        val hasStaged: Boolean,
        val appId: String?,
        val notice: String?,
    )

    private data class AudioStreamBuildInput(
        val screen: PcScreen?,
        val features: HostFeatureSet?,
        val status: ViewerStatus?,
        val localMuted: Boolean,
        val audioOutput: AudioOutputDeviceFacts,
        val prefs: AudioStreamPrefsInput,
        val uiState: AudioStreamTransientUiInput,
    )

    private fun buildAudioStreamUi(input: AudioStreamBuildInput): PlayAudioStreamUi {
        val screen = input.screen
        val features = input.features
        val hostSupportsSound = isMoonlight || features?.sound != false
        val viewingSound = if (isMoonlight) !input.localMuted else screen?.viewing?.sound == true
        val numbers = input.status?.numbers
        val (statusText, statusTone) =
            resolveAudioStatusLine(
                hostSupportsSound = hostSupportsSound,
                viewingSound = viewingSound,
                localMuted = input.localMuted,
                soundPlaying = numbers?.soundPlaying == true,
                audioPlace = screen?.state?.audio?.on,
                audioRoute = screen?.state?.audio?.route,
            )
        val health = buildLocalAudioHealth(viewingSound && !input.localMuted, numbers)
        val activeChannels = resolveActiveChannels(screen, numbers)
        val autoAudioSummary =
            activity.getString(
                R.string.dish_audio_auto_resolved,
                channelLayoutLabel(input.audioOutput.maxChannels),
                input.audioOutput.outputLabel,
            )
        return PlayAudioStreamUi(
            statusText = statusText,
            statusTone = statusTone,
            formatText = buildFormatLine(viewingSound, screen?.state?.stream, numbers, activeChannels),
            captureText = formatHostCaptureLine(screen, features),
            bufferText = health.bufferText,
            burstText = health.burstText,
            underrunCount = health.underruns,
            isMoonlight = isMoonlight,
            hostSupportsSound = hostSupportsSound,
            routeChoice = resolveRouteChoice(screen, input.uiState.routeOverride),
            receivingSoundStream = viewingSound,
            localMuteChoice = if (input.localMuted) AudioLocalMuteChoice.MUTED_LOCALLY else AudioLocalMuteChoice.ACTIVE,
            audioChannels = input.prefs.effectiveChannels,
            audioChannelsCustom = input.prefs.liveAudio.channels != null,
            autoAudioSummary = autoAudioSummary,
            captureMismatchBanner = buildCaptureMismatchBanner(viewingSound, screen?.state?.stream?.capturedChannels, activeChannels),
            soundStrategy = input.prefs.effectiveSoundStrategy,
            soundStrategyCustom = input.prefs.liveAudio.soundStrategy != null,
            soundStrategyLockedByHost = isSoundStrategyLockedOnHost(screen, features),
            moveHereConfirmPrompt = buildMoveHereConfirmPrompt(input.uiState.confirmRoute),
            hasStagedReconnectChanges = input.uiState.hasStaged,
            canSaveForGame = !input.uiState.appId.isNullOrBlank(),
            canSaveForPc = connectionId.isNotBlank(),
            hasCustomAudioOverrides = !input.prefs.liveAudio.isEmpty,
            statusNotice = input.uiState.notice,
        )
    }

    private fun isSoundStrategyLockedOnHost(
        screen: PcScreen?,
        features: HostFeatureSet?,
    ): Boolean {
        val configuredOnHost = features?.screenPipeline?.soundStrategyConfigured
        return screen?.state?.stream?.soundStrategyLocked == true ||
            (!configuredOnHost.isNullOrBlank() && !configuredOnHost.equals("auto", ignoreCase = true))
    }

    private fun formatHostCaptureLine(
        screen: PcScreen?,
        features: HostFeatureSet?,
    ): String? =
        if (isMoonlight) {
            null
        } else {
            formatCaptureStrategyLine(activeCaptureStrategy(screen, features), features?.screenPipeline?.soundPeriodMs)
        }

    private fun buildCaptureMismatchBanner(
        viewingSound: Boolean,
        capturedChannels: Int?,
        activeChannels: Int,
    ): String? {
        val hasMismatch = !isMoonlight && viewingSound && capturedChannels != null
        if (!hasMismatch || capturedChannels !in 1 until activeChannels) return null
        return activity.getString(
            R.string.dish_audio_pc_capture_mismatch,
            channelLayoutLabel(capturedChannels),
            channelLayoutLabel(activeChannels),
        )
    }

    private fun buildMoveHereConfirmPrompt(confirmRoute: AudioStreamRouteChoice?): String? {
        if (confirmRoute == null) return null
        val deviceName =
            if (isTelevision) {
                activity.getString(R.string.dish_this_tv)
            } else {
                activity.getString(R.string.dish_this_phone)
            }
        return activity.getString(R.string.dish_move_sound_to_s, deviceName)
    }

    private fun resolveRouteChoice(
        screen: PcScreen?,
        override: AudioStreamRouteChoice?,
    ): AudioStreamRouteChoice {
        if (override != null) return override
        val audio = screen?.state?.audio
        val streamHasSound = screen?.state?.stream?.hasSound == true || screen?.viewing?.sound == true
        return when {
            audio?.route == SoundRoute.OFF -> AudioStreamRouteChoice.OFF
            audio?.route == SoundRoute.ONE_DEVICE && audio.on != ScreenPlace.Here -> AudioStreamRouteChoice.PC_SPEAKERS_ONLY
            !streamHasSound && audio != null && audio.on != ScreenPlace.Here -> AudioStreamRouteChoice.PC_SPEAKERS_ONLY
            else -> AudioStreamRouteChoice.THIS_DEVICE_ONLY
        }
    }

    private fun resolveActiveChannels(
        screen: PcScreen?,
        numbers: com.tinkernorth.dish.source.screen.ViewerNumbers?,
    ): Int {
        if (isMoonlight) {
            return numbers?.soundChannels?.takeIf { it > 0 }
                ?: deps.moonlight.get(connectionId)?.sessionAudioChannels
                ?: SOUND_CHANNELS
        }
        return numbers?.soundChannels?.takeIf { it > 0 }
            ?: screen?.state?.stream?.audioChannels
            ?: SOUND_CHANNELS
    }

    private fun buildFormatLine(
        viewingSound: Boolean,
        stream: com.tinkernorth.dish.core.model.ScreenStream?,
        numbers: com.tinkernorth.dish.source.screen.ViewerNumbers?,
        activeChannels: Int,
    ): String {
        if (!isMoonlight && !viewingSound && stream?.hasSound != true) {
            return activity.getString(R.string.play_audio_capture_inactive)
        }
        val channels = numbers?.soundChannels?.takeIf { it > 0 } ?: activeChannels
        val bitrateKbps = stream?.audioBitrateKbps?.takeIf { it > 0 } ?: defaultOpusBitrateKbps(channels)
        return formatOpusAudioLine(channels, bitrateKbps)
    }

    private fun activeCaptureStrategy(
        screen: PcScreen?,
        features: HostFeatureSet?,
    ): HostSoundStrategy? {
        val stream = screen?.state?.stream
        return stream?.soundStrategy ?: stream?.telemetry?.soundStrategyActive ?: features?.screenPipeline?.soundStrategyActive
    }

    private data class LocalAudioHealth(
        val bufferText: String?,
        val burstText: String?,
        val underruns: Int?,
    )

    private fun buildLocalAudioHealth(
        showHealth: Boolean,
        numbers: com.tinkernorth.dish.source.screen.ViewerNumbers?,
    ): LocalAudioHealth {
        if (!showHealth || numbers == null) return LocalAudioHealth(null, null, null)
        val bufferText =
            if (numbers.soundWantedFrames > 0) {
                activity.getString(
                    R.string.play_audio_buffer_value_dd,
                    framesToMsRounded(numbers.soundWaitingFrames),
                    framesToMsRounded(numbers.soundWantedFrames),
                )
            } else {
                null
            }
        val burstText =
            if (numbers.soundBurstFrames > 0) {
                val burstMs = String.format(Locale.ROOT, "%.1f", numbers.soundBurstFrames.toDouble() / AUDIO_FRAMES_PER_MS)
                activity.resources.getQuantityString(
                    R.plurals.play_audio_burst_value_sd,
                    numbers.soundBurstFrames,
                    burstMs,
                    numbers.soundBurstFrames,
                )
            } else {
                null
            }
        val underruns = if (numbers.soundPlaying) numbers.soundTimesDry else null
        return LocalAudioHealth(bufferText = bufferText, burstText = burstText, underruns = underruns)
    }

    private fun resolveAudioStatusLine(
        hostSupportsSound: Boolean,
        viewingSound: Boolean,
        localMuted: Boolean,
        soundPlaying: Boolean,
        audioPlace: ScreenPlace?,
        audioRoute: SoundRoute?,
    ): Pair<String, DishTone> =
        when {
            !hostSupportsSound -> activity.getString(R.string.play_audio_status_unsupported) to DishTone.WARNING
            localMuted -> activity.getString(R.string.play_audio_status_local_muted) to DishTone.MUTED
            viewingSound && soundPlaying -> activity.getString(R.string.play_audio_status_playing) to DishTone.SUCCESS
            viewingSound -> activity.getString(R.string.play_audio_status_waiting) to DishTone.PRIMARY
            audioPlace is ScreenPlace.Cast ->
                activity.getString(R.string.play_audio_status_cast_s, audioPlace.name) to DishTone.MUTED
            audioPlace == ScreenPlace.AnotherDevice ->
                activity.getString(R.string.play_audio_status_other_device) to DishTone.MUTED
            audioRoute == SoundRoute.OFF -> activity.getString(R.string.play_audio_status_off) to DishTone.MUTED
            else -> activity.getString(R.string.play_audio_status_off) to DishTone.MUTED
        }

    private fun formatCaptureStrategyLine(
        strategy: HostSoundStrategy?,
        periodMs: Double?,
    ): String {
        val base =
            when (strategy) {
                HostSoundStrategy.VIRTUAL_SINK -> activity.getString(R.string.play_audio_capture_virtual_active)
                HostSoundStrategy.LOOPBACK_SHARED -> activity.getString(R.string.play_audio_capture_shared_active)
                null -> activity.getString(R.string.play_audio_capture_inactive)
            }
        return if (periodMs != null && periodMs > 0.0 && strategy != null) {
            val formattedMs =
                if (periodMs == periodMs.roundToInt().toDouble()) {
                    String.format(Locale.ROOT, "%d ms", periodMs.roundToInt())
                } else {
                    String.format(Locale.ROOT, "%.1f ms", periodMs)
                }
            "$base \u00B7 $formattedMs"
        } else {
            base
        }
    }

    private companion object {
        const val AUDIO_POLL_MS = 500L
        const val AUDIO_FRAMES_PER_MS = 48.0
    }
}

internal fun channelLayoutLabel(channels: Int): String =
    when (channels) {
        SOUND_CHANNELS_71 -> "7.1"
        SOUND_CHANNELS_51 -> "5.1"
        1 -> "1.0"
        else -> "2.0"
    }

internal fun defaultOpusBitrateKbps(channels: Int): Int =
    when {
        channels >= SOUND_CHANNELS_71 -> 320
        channels >= SOUND_CHANNELS_51 -> 256
        channels == 1 -> 80
        else -> 128
    }

/**
 * Formats the live Opus audio description without hardcoding a frame duration (DRIFT-007),
 * since Satellite and Moonlight may negotiate different frame sizes.
 */
internal fun formatOpusAudioLine(
    channels: Int,
    bitrateKbps: Int,
): String = String.format(Locale.ROOT, "Opus \u00B7 48 kHz \u00B7 %s \u00B7 %d kbps", channelLayoutLabel(channels), bitrateKbps)

internal fun framesToMsRounded(frames: Int): Int = (frames.toDouble() / 48.0).roundToInt().coerceAtLeast(0)
