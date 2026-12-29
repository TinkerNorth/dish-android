// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.AudioStreamOverride
import com.tinkernorth.dish.core.model.LiveReconfigurePath
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.StreamAudioChannelsPreference
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.StreamSoundStrategyPreference
import com.tinkernorth.dish.core.model.VideoStreamOverride
import com.tinkernorth.dish.core.model.classifyAudioReconfigurePath
import com.tinkernorth.dish.core.model.classifyVideoReconfigurePath
import com.tinkernorth.dish.core.model.mergeStreamDomainOverrides
import com.tinkernorth.dish.core.model.sparseOverrideFrom
import com.tinkernorth.dish.core.model.toAudioConfig
import com.tinkernorth.dish.core.model.toVideoConfig
import com.tinkernorth.dish.core.model.toVideoOverride
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.screen.applyLiveQuickSettings
import com.tinkernorth.dish.source.screen.isUserLocalSoundMuted
import com.tinkernorth.dish.source.screen.setLocalPicturePacing
import com.tinkernorth.dish.source.screen.setStreamAudioRoute
import com.tinkernorth.dish.source.screen.setUserLocalSoundMuted
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.ui.screens.StreamCapabilitiesUi
import com.tinkernorth.dish.ui.screens.moonlightStreamCapabilities
import com.tinkernorth.dish.ui.screens.satelliteStreamCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class PlayLiveSettingsState(
    val liveVideo: VideoStreamOverride = VideoStreamOverride.EMPTY,
    val liveAudio: AudioStreamOverride = AudioStreamOverride.EMPTY,
    val stagedAudio: AudioStreamOverride? = null,
    val pendingRouteConfirm: AudioStreamRouteChoice? = null,
    val selectedRouteOverride: AudioStreamRouteChoice? = null,
    val localMuted: Boolean = false,
    @param:StringRes val videoNoticeRes: Int? = null,
    @param:StringRes val audioNoticeRes: Int? = null,
    val liveQualityBanner: LiveReconfigureBanner = LiveReconfigureBanner.NONE,
)

internal class PlayLiveSettingsDeps(
    val screenController: ScreenController,
    val moonlight: MoonlightConnectionManager,
    val streamSettings: StreamSettingsRepository,
    val deviceSource: ViewerDeviceSource,
    val hostFeaturesStore: SatelliteHostFeaturesStore,
    val moonlightHostFacts: MoonlightHostFactsStore,
)

/**
 * ViewModel-owned live Video vs Audio stream settings session (D-110, DRIFT-006).
 * Strictly decouples `VideoStreamOverride` (9 knobs) from `AudioStreamOverride` (2 knobs)
 * with zero `Activity` or `Context` coupling.
 */
internal class PlayLiveSettingsSession(
    private val deps: PlayLiveSettingsDeps,
    private val scope: CoroutineScope,
    private val isTelevision: Boolean,
    private val onLiveFormatReconfigure: (ResolvedStreamSettings) -> Unit,
    private val onSoundFailed: () -> Unit,
) {
    private val _state = MutableStateFlow(PlayLiveSettingsState())
    val state: StateFlow<PlayLiveSettingsState> = _state.asStateFlow()

    private var connectionId: String = ""
    private var isMoonlight: Boolean = false
    private var applyJob: Job? = null

    fun attach(
        connectionId: String,
        isMoonlight: Boolean,
    ) {
        this.connectionId = connectionId
        this.isMoonlight = isMoonlight
        _state.update { it.copy(localMuted = currentLocalMuted()) }
    }

    fun onVideoPanelOpened() {
        _state.update { it.copy(videoNoticeRes = null) }
    }

    fun onAudioPanelOpened() {
        _state.update {
            it.copy(
                audioNoticeRes = null,
                stagedAudio = null,
                pendingRouteConfirm = null,
                localMuted = currentLocalMuted(),
            )
        }
    }

    fun clearTransientAudioDialogs() {
        _state.update { it.copy(stagedAudio = null, pendingRouteConfirm = null) }
    }

    fun currentAppId(): String? =
        if (isMoonlight) {
            deps.moonlight.get(connectionId)?.sessionAppId
                ?: deps.moonlight.rememberedAppId(connectionId).takeIf(String::isNotBlank)
        } else {
            deps.screenController.screens
                .screenOf(connectionId)
                ?.state
                ?.app
                ?.id
        }

    fun currentCapabilities(): StreamCapabilitiesUi {
        val panel = deps.deviceSource.panel()
        val decoders = deps.deviceSource.decoders(panel)
        return if (isMoonlight) {
            val info = deps.moonlightHostFacts.state.value[connectionId]
            val vendor =
                deps.moonlight
                    .get(connectionId)
                    ?.host
                    ?.value
                    ?.vendor
            moonlightStreamCapabilities(panel, decoders, info, vendor)
        } else {
            val features = deps.hostFeaturesStore.featuresFor(connectionId)
            satelliteStreamCapabilities(panel, decoders, features, hasConnection = connectionId.isNotBlank())
        }
    }

    fun currentLocalMuted(): Boolean =
        if (isMoonlight) {
            deps.moonlight.get(connectionId)?.isSoundEnabled == false
        } else {
            deps.screenController.isUserLocalSoundMuted(connectionId)
        }

    fun applyEffectiveVideoChange(desired: StreamQuickSettings) {
        val parent = deps.streamSettings.resolve(hostId = connectionId, appId = currentAppId()).effective
        applyLiveVideoOverride(sparseOverrideFrom(desired = desired, parent = parent).toVideoOverride())
    }

    fun applyLiveVideoOverrideFromStream(nextOverride: StreamSettingsOverride) {
        applyLiveVideoOverride(nextOverride.toVideoOverride())
    }

    fun applyLiveVideoOverride(nextVideo: VideoStreamOverride) {
        val appId = currentAppId()
        val cur = _state.value
        val beforeCombined = mergeStreamDomainOverrides(cur.liveVideo, cur.liveAudio)
        val before = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = beforeCombined)
        val normalized = nextVideo.normalized()
        _state.update { it.copy(liveVideo = normalized) }
        val afterCombined = mergeStreamDomainOverrides(normalized, cur.liveAudio)
        val after = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = afterCombined)
        val path = classifyVideoReconfigurePath(before.effective.toVideoConfig(), after.effective.toVideoConfig(), isMoonlight)
        dispatchReconfigure(path, after, afterCombined)
    }

    fun resetVideoLiveToDefaults() {
        val appId = currentAppId()
        val panel = deps.deviceSource.panelState.value
        val cur = _state.value
        val combined = mergeStreamDomainOverrides(cur.liveVideo, cur.liveAudio)
        val currentEffective = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = combined, panel = panel)
        val nextOverride =
            when {
                !cur.liveVideo.isEmpty -> VideoStreamOverride.EMPTY
                !currentEffective.effective.toVideoConfig().isAllAuto -> VideoStreamOverride.ALL_AUTO
                else -> VideoStreamOverride.EMPTY
            }
        applyLiveVideoOverride(nextOverride)
    }

    fun saveVideoForCurrentGame() {
        val appId = currentAppId() ?: return
        deps.streamSettings.saveLiveVideoForGame(connectionId, appId, _state.value.liveVideo)
        _state.update { it.copy(liveVideo = VideoStreamOverride.EMPTY, videoNoticeRes = R.string.dish_saved_for_this_game) }
    }

    fun saveVideoForCurrentPc() {
        deps.streamSettings.saveLiveVideoForPc(connectionId, _state.value.liveVideo)
        _state.update { it.copy(liveVideo = VideoStreamOverride.EMPTY, videoNoticeRes = R.string.dish_saved_for_this_pc) }
    }

    fun selectChannels(channels: StreamAudioChannelsPreference?) {
        val cur = _state.value
        val base = cur.stagedAudio ?: cur.liveAudio
        val next = base.copy(channels = channels)
        if (isTelevision && previewAudioReconfigurePath(next) == LiveReconfigurePath.FAST_PATH_3_RECONNECT) {
            _state.update { it.copy(stagedAudio = next) }
            return
        }
        _state.update { it.copy(stagedAudio = null) }
        applyLiveAudioOverride(next)
    }

    fun selectSoundStrategy(strategy: StreamSoundStrategyPreference?) {
        val cur = _state.value
        val base = cur.stagedAudio ?: cur.liveAudio
        val next = base.copy(soundStrategy = strategy)
        if (cur.stagedAudio != null) {
            _state.update { it.copy(stagedAudio = next) }
            return
        }
        applyLiveAudioOverride(next)
    }

    fun applyStagedAudioChanges() {
        val pending = _state.value.stagedAudio ?: return
        _state.update { it.copy(stagedAudio = null) }
        applyLiveAudioOverride(pending)
    }

    fun discardStagedAudioChanges() {
        _state.update { it.copy(stagedAudio = null) }
    }

    fun resetAudioLiveToDefaults() {
        _state.update { it.copy(stagedAudio = null) }
        applyLiveAudioOverride(AudioStreamOverride.EMPTY)
    }

    fun saveAudioForCurrentGame() {
        val appId = currentAppId() ?: return
        deps.streamSettings.saveLiveAudioForGame(connectionId, appId, _state.value.liveAudio)
        _state.update { it.copy(liveAudio = AudioStreamOverride.EMPTY, audioNoticeRes = R.string.dish_saved_for_this_game) }
    }

    fun saveAudioForCurrentPc() {
        deps.streamSettings.saveLiveAudioForPc(connectionId, _state.value.liveAudio)
        _state.update { it.copy(liveAudio = AudioStreamOverride.EMPTY, audioNoticeRes = R.string.dish_saved_for_this_pc) }
    }

    fun selectRoute(choice: AudioStreamRouteChoice) {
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
            _state.update { it.copy(pendingRouteConfirm = choice) }
            return
        }
        applyRouteChoice(choice)
    }

    fun confirmMoveSoundHere() {
        val choice = _state.value.pendingRouteConfirm ?: return
        _state.update { it.copy(pendingRouteConfirm = null) }
        applyRouteChoice(choice)
    }

    fun cancelMoveSoundHere() {
        _state.update { it.copy(pendingRouteConfirm = null) }
    }

    fun selectLocalMute(choice: AudioLocalMuteChoice) {
        val muted = choice == AudioLocalMuteChoice.MUTED_LOCALLY
        _state.update { it.copy(localMuted = muted) }
        if (isMoonlight) {
            deps.moonlight.get(connectionId)?.setSound(!muted)
            return
        }
        deps.screenController.setUserLocalSoundMuted(connectionId, muted)
    }

    private fun applyRouteChoice(choice: AudioStreamRouteChoice) {
        _state.update { it.copy(selectedRouteOverride = choice) }
        val v8Route =
            when (choice) {
                AudioStreamRouteChoice.THIS_DEVICE_ONLY -> StreamAudioRouteV8.WITH_STREAM
                AudioStreamRouteChoice.PC_SPEAKERS_ONLY -> StreamAudioRouteV8.PC_ONLY
                AudioStreamRouteChoice.HERE_AND_PC -> StreamAudioRouteV8.BOTH
                AudioStreamRouteChoice.OFF -> StreamAudioRouteV8.OFF
            }
        scope.launch {
            val result = deps.screenController.setStreamAudioRoute(connectionId, v8Route)
            if (result == ScreenResult.NOTHING_PLAYABLE) onSoundFailed()
        }
    }

    private fun previewAudioReconfigurePath(nextAudio: AudioStreamOverride): LiveReconfigurePath {
        val appId = currentAppId()
        val cur = _state.value
        val before =
            deps.streamSettings.resolve(
                hostId = connectionId,
                appId = appId,
                liveSession = mergeStreamDomainOverrides(cur.liveVideo, cur.liveAudio),
            )
        val after =
            deps.streamSettings.resolve(
                hostId = connectionId,
                appId = appId,
                liveSession = mergeStreamDomainOverrides(cur.liveVideo, nextAudio),
            )
        return classifyAudioReconfigurePath(
            before = before.effective.toAudioConfig(),
            after = after.effective.toAudioConfig(),
            isMoonlight = isMoonlight,
            liveAudioSwitchSupported = !isMoonlight,
        )
    }

    private fun applyLiveAudioOverride(nextAudio: AudioStreamOverride) {
        val appId = currentAppId()
        val cur = _state.value
        val before =
            deps.streamSettings.resolve(
                hostId = connectionId,
                appId = appId,
                liveSession = mergeStreamDomainOverrides(cur.liveVideo, cur.liveAudio),
            )
        _state.update { it.copy(liveAudio = nextAudio) }
        val afterCombined = mergeStreamDomainOverrides(cur.liveVideo, nextAudio)
        val after = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = afterCombined)
        val path =
            classifyAudioReconfigurePath(
                before = before.effective.toAudioConfig(),
                after = after.effective.toAudioConfig(),
                isMoonlight = isMoonlight,
                liveAudioSwitchSupported = !isMoonlight,
            )
        dispatchReconfigure(path, after, afterCombined)
    }

    private fun dispatchReconfigure(
        path: LiveReconfigurePath,
        after: ResolvedStreamSettings,
        combinedOverride: StreamSettingsOverride,
    ) {
        if (path == LiveReconfigurePath.NONE) return
        if (isMoonlight) {
            deps.moonlight.setLocalPicturePacing(connectionId, after.effective.pacing)
        } else {
            deps.screenController.setLocalPicturePacing(connectionId, after.effective.pacing)
        }
        val dispatchAction =
            liveReconfigureDispatchAction(
                path = path,
                isMoonlight = isMoonlight,
                hostSupportsLiveReconfigure = currentCapabilities().liveReconfigureSupported,
            )
        if (!dispatchAction.sendToHost) return
        if (path == LiveReconfigurePath.FAST_PATH_2_IN_PLACE || path == LiveReconfigurePath.FAST_PATH_3_RECONNECT) {
            onLiveFormatReconfigure(after)
        }
        applyJob?.cancel()
        applyJob =
            scope.launch {
                if (dispatchAction.bannerKind != LiveReconfigureBanner.NONE) {
                    _state.update { it.copy(liveQualityBanner = dispatchAction.bannerKind) }
                }
                try {
                    if (isMoonlight) {
                        deps.moonlight.reconfigureLiveStream(connectionId, after, deps.deviceSource)
                    } else {
                        deps.screenController.applyLiveQuickSettings(connectionId, after, combinedOverride)
                    }
                } finally {
                    if (dispatchAction.bannerKind != LiveReconfigureBanner.NONE) {
                        _state.update { it.copy(liveQualityBanner = LiveReconfigureBanner.NONE) }
                    }
                }
            }
    }
}
