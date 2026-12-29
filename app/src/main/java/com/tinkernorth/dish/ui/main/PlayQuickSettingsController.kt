// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.isVisible
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.AudioStreamOverride
import com.tinkernorth.dish.core.model.LiveReconfigurePath
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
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
import com.tinkernorth.dish.source.screen.formatPanelAutoSummary
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.ui.screens.StreamCapabilitiesUi
import com.tinkernorth.dish.ui.screens.StreamSettingsEditorUi
import com.tinkernorth.dish.ui.screens.moonlightStreamCapabilities
import com.tinkernorth.dish.ui.screens.satelliteStreamCapabilities
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class PlayQuickSettingsDeps(
    val screenController: ScreenController,
    val moonlight: MoonlightConnectionManager,
    val streamSettings: StreamSettingsRepository,
    val deviceSource: ViewerDeviceSource,
    val hostFeaturesStore: SatelliteHostFeaturesStore,
    val moonlightHostFacts: MoonlightHostFactsStore,
    val themePreferenceStore: ThemePreferenceStore,
)

/**
 * Coordinates the D-110 live mid-stream Video stream drawer inside [PlaySurfaceActivity] and owns
 * strictly decoupled live Video (`VideoStreamOverride`, 9 knobs) vs live Audio (`AudioStreamOverride`,
 * 2 knobs) session states so Save/Reset in Video NEVER mutates Audio and vice versa (DRIFT-006).
 */
@Stable
internal class PlayQuickSettingsController(
    private val activity: PlaySurfaceActivity,
    private val connectionId: String,
    private val isMoonlight: Boolean,
    private val isTelevision: Boolean,
    private val deps: PlayQuickSettingsDeps,
    private val onTransientBanner: (String?) -> Unit,
    private val onLiveFormatReconfigure: (ResolvedStreamSettings) -> Unit = {},
    private val onDismissOverlay: () -> Unit = {},
) {
    private val visible = MutableStateFlow(false)
    private val hasParentState = MutableStateFlow(false)
    private val liveVideoOverride = MutableStateFlow(VideoStreamOverride.EMPTY)
    private val liveAudioOverride = MutableStateFlow(AudioStreamOverride.EMPTY)
    private val videoNoticeText = MutableStateFlow<String?>(null)
    private val audioNoticeText = MutableStateFlow<String?>(null)
    private var containerView: ComposeView? = null
    private var applyJob: Job? = null
    private var installed = false

    val isOpen: Boolean get() = visible.value
    val liveVideoOverrideState: StateFlow<VideoStreamOverride> get() = liveVideoOverride.asStateFlow()
    val liveAudioOverrideState: StateFlow<AudioStreamOverride> get() = liveAudioOverride.asStateFlow()
    val audioNoticeState: StateFlow<String?> get() = audioNoticeText.asStateFlow()

    fun open(
        container: ComposeView,
        hasParent: Boolean = false,
    ) {
        containerView = container
        hasParentState.value = hasParent
        if (!installed) {
            installed = true
            container.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            container.setContent { QuickSettingsOverlayContent(onDismiss = ::handleDismissFromOverlay) }
        }
        videoNoticeText.value = null
        visible.value = true
        container.isVisible = true
    }

    private fun handleDismissFromOverlay() {
        containerView?.let(::close)
        onDismissOverlay()
    }

    @Composable
    private fun QuickSettingsOverlayContent(onDismiss: () -> Unit) {
        val isVisible by visible.collectAsStateWithLifecycle()
        if (!isVisible) return
        QuickSettingsOverlayBody(onDismiss = onDismiss)
    }

    @Composable
    private fun QuickSettingsOverlayBody(onDismiss: () -> Unit) {
        val hasParent by hasParentState.collectAsStateWithLifecycle()
        val liveVideo by liveVideoOverride.collectAsStateWithLifecycle()
        val liveAudio by liveAudioOverride.collectAsStateWithLifecycle()
        val notice by videoNoticeText.collectAsStateWithLifecycle()
        val panel by deps.streamSettings.panelState.collectAsStateWithLifecycle()
        val global by deps.streamSettings.globalState.collectAsStateWithLifecycle()
        val perPc by deps.streamSettings.perPcOverrides.collectAsStateWithLifecycle()
        val perGame by deps.streamSettings.perGameOverrides.collectAsStateWithLifecycle()
        val appId = currentAppId()
        val editorUi =
            remember(appId, panel, global, perPc, perGame, liveVideo, liveAudio, notice) {
                buildOverlayEditorUi(appId, panel, liveVideo, liveAudio, notice)
            }
        DishTheme(darkTheme = true) {
            PlayQuickSettingsOverlay(
                ui = editorUi,
                isTelevision = isTelevision,
                hasParent = hasParent,
                onOverrideChange = ::applyLiveVideoOverrideFromStream,
                onEffectiveChange = ::applyEffectiveVideoChange,
                onResetAll = ::resetVideoLiveToDefaults,
                onSaveForGame = ::saveVideoForCurrentGame,
                onSaveForPc = ::saveVideoForCurrentPc,
                onDismiss = onDismiss,
            )
        }
    }

    private fun buildOverlayEditorUi(
        appId: String?,
        panel: com.tinkernorth.dish.source.screen.PanelFacts,
        liveVideo: VideoStreamOverride,
        liveAudio: AudioStreamOverride,
        notice: String?,
    ): StreamSettingsEditorUi {
        val combined = mergeStreamDomainOverrides(liveVideo, liveAudio)
        val resolved = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = combined, panel = panel)
        val autoSummary =
            activity.getString(
                R.string.dish_auto_resolved_s,
                formatPanelAutoSummary(
                    panel = panel,
                    hdr10Label = activity.getString(R.string.dish_hdr10),
                    sdrLabel = activity.getString(R.string.dish_sdr),
                ),
            )
        val capabilities = currentCapabilities()
        val liveNotice =
            notice
                ?: if (!capabilities.liveReconfigureSupported) {
                    activity.getString(R.string.dish_restart_stream_to_apply)
                } else {
                    null
                }
        return StreamSettingsEditorUi(
            effective = resolved.effective,
            sparseOverride = mergeStreamDomainOverrides(liveVideo, AudioStreamOverride.EMPTY),
            autoDisplaySummary = autoSummary,
            capabilities = capabilities,
            showResetAll = !liveVideo.isEmpty || !resolved.effective.toVideoConfig().isAllAuto,
            isLiveSession = true,
            canSaveForGame = !appId.isNullOrBlank(),
            canSaveForPc = connectionId.isNotBlank(),
            statusNotice = liveNotice,
            resolvedWidth = resolved.targetWidth,
            resolvedHeight = resolved.targetHeight,
            resolvedRefreshHz = resolved.targetRefreshHz,
        )
    }

    fun close(container: ComposeView) {
        visible.value = false
        container.visibility = View.GONE
    }

    fun dispose() {
        applyJob?.cancel()
        applyJob = null
        visible.value = false
    }

    internal fun clearAudioNotice() {
        audioNoticeText.value = null
    }

    internal fun currentAppId(): String? =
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

    private fun currentCapabilities(): StreamCapabilitiesUi {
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

    internal fun applyEffectiveVideoChange(desired: StreamQuickSettings) {
        val parent = deps.streamSettings.resolve(hostId = connectionId, appId = currentAppId()).effective
        applyLiveVideoOverride(sparseOverrideFrom(desired = desired, parent = parent).toVideoOverride())
    }

    internal fun applyLiveVideoOverrideFromStream(nextOverride: StreamSettingsOverride) {
        applyLiveVideoOverride(nextOverride.toVideoOverride())
    }

    internal fun applyLiveVideoOverride(nextVideo: VideoStreamOverride) {
        val appId = currentAppId()
        val beforeCombined = mergeStreamDomainOverrides(liveVideoOverride.value, liveAudioOverride.value)
        val before = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = beforeCombined)
        liveVideoOverride.value = nextVideo.normalized()
        val afterCombined = mergeStreamDomainOverrides(liveVideoOverride.value, liveAudioOverride.value)
        val after = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = afterCombined)
        val path = classifyVideoReconfigurePath(before.effective.toVideoConfig(), after.effective.toVideoConfig(), isMoonlight)
        dispatchReconfigure(path = path, after = after, combinedOverride = afterCombined)
    }

    internal fun previewAudioReconfigurePath(nextAudio: AudioStreamOverride): LiveReconfigurePath {
        val appId = currentAppId()
        val beforeCombined = mergeStreamDomainOverrides(liveVideoOverride.value, liveAudioOverride.value)
        val before = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = beforeCombined)
        val afterCombined = mergeStreamDomainOverrides(liveVideoOverride.value, nextAudio)
        val after = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = afterCombined)
        return classifyAudioReconfigurePath(
            before = before.effective.toAudioConfig(),
            after = after.effective.toAudioConfig(),
            isMoonlight = isMoonlight,
            liveAudioSwitchSupported = !isMoonlight,
        )
    }

    internal fun applyLiveAudioOverride(nextAudio: AudioStreamOverride) {
        val appId = currentAppId()
        val beforeCombined = mergeStreamDomainOverrides(liveVideoOverride.value, liveAudioOverride.value)
        val before = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = beforeCombined)
        liveAudioOverride.value = nextAudio
        val afterCombined = mergeStreamDomainOverrides(liveVideoOverride.value, liveAudioOverride.value)
        val after = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = afterCombined)
        val path =
            classifyAudioReconfigurePath(
                before = before.effective.toAudioConfig(),
                after = after.effective.toAudioConfig(),
                isMoonlight = isMoonlight,
                liveAudioSwitchSupported = !isMoonlight,
            )
        dispatchReconfigure(path = path, after = after, combinedOverride = afterCombined)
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
        val bannerText =
            when (dispatchAction.bannerKind) {
                LiveReconfigureBanner.NONE -> null
                LiveReconfigureBanner.APPLYING -> activity.getString(R.string.dish_applying)
                LiveReconfigureBanner.SWITCHING -> activity.getString(R.string.dish_switching)
            }
        applyJob?.cancel()
        applyJob =
            activity.lifecycleScope.launch {
                if (bannerText != null) onTransientBanner(bannerText)
                try {
                    if (isMoonlight) {
                        deps.moonlight.reconfigureLiveStream(connectionId, after, deps.deviceSource)
                    } else {
                        deps.screenController.applyLiveQuickSettings(connectionId, after, combinedOverride)
                    }
                } finally {
                    if (bannerText != null) onTransientBanner(null)
                }
            }
    }

    internal fun resetVideoLiveToDefaults() {
        val appId = currentAppId()
        val panel = deps.deviceSource.panelState.value
        val combined = mergeStreamDomainOverrides(liveVideoOverride.value, liveAudioOverride.value)
        val currentEffective = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = combined, panel = panel)
        val nextOverride =
            when {
                !liveVideoOverride.value.isEmpty -> VideoStreamOverride.EMPTY
                !currentEffective.effective.toVideoConfig().isAllAuto -> VideoStreamOverride.ALL_AUTO
                else -> VideoStreamOverride.EMPTY
            }
        applyLiveVideoOverride(nextOverride)
    }

    internal fun saveVideoForCurrentGame() {
        val appId = currentAppId() ?: return
        deps.streamSettings.saveLiveVideoForGame(connectionId, appId, liveVideoOverride.value)
        liveVideoOverride.value = VideoStreamOverride.EMPTY
        videoNoticeText.value = activity.getString(R.string.dish_saved_for_this_game)
    }

    internal fun saveVideoForCurrentPc() {
        deps.streamSettings.saveLiveVideoForPc(connectionId, liveVideoOverride.value)
        liveVideoOverride.value = VideoStreamOverride.EMPTY
        videoNoticeText.value = activity.getString(R.string.dish_saved_for_this_pc)
    }

    internal fun resetAudioLiveToDefaults() {
        applyLiveAudioOverride(AudioStreamOverride.EMPTY)
    }

    internal fun saveAudioForCurrentGame() {
        val appId = currentAppId() ?: return
        deps.streamSettings.saveLiveAudioForGame(connectionId, appId, liveAudioOverride.value)
        liveAudioOverride.value = AudioStreamOverride.EMPTY
        audioNoticeText.value = activity.getString(R.string.dish_saved_for_this_game)
    }

    internal fun saveAudioForCurrentPc() {
        deps.streamSettings.saveLiveAudioForPc(connectionId, liveAudioOverride.value)
        liveAudioOverride.value = AudioStreamOverride.EMPTY
        audioNoticeText.value = activity.getString(R.string.dish_saved_for_this_pc)
    }
}

internal enum class LiveReconfigureBanner {
    NONE,
    APPLYING,
    SWITCHING,
}

internal data class LiveReconfigureDispatch(
    val sendToHost: Boolean,
    val bannerKind: LiveReconfigureBanner,
)

internal fun liveReconfigureDispatchAction(
    path: LiveReconfigurePath,
    isMoonlight: Boolean,
    hostSupportsLiveReconfigure: Boolean = true,
): LiveReconfigureDispatch =
    when {
        path == LiveReconfigurePath.NONE -> LiveReconfigureDispatch(sendToHost = false, bannerKind = LiveReconfigureBanner.NONE)
        isMoonlight && path == LiveReconfigurePath.FAST_PATH_1_ATOMIC ->
            LiveReconfigureDispatch(sendToHost = false, bannerKind = LiveReconfigureBanner.NONE)
        !isMoonlight && !hostSupportsLiveReconfigure ->
            LiveReconfigureDispatch(sendToHost = false, bannerKind = LiveReconfigureBanner.NONE)
        path == LiveReconfigurePath.FAST_PATH_1_ATOMIC ->
            LiveReconfigureDispatch(sendToHost = true, bannerKind = LiveReconfigureBanner.NONE)
        path == LiveReconfigurePath.FAST_PATH_3_RECONNECT ->
            LiveReconfigureDispatch(sendToHost = true, bannerKind = LiveReconfigureBanner.SWITCHING)
        else ->
            LiveReconfigureDispatch(sendToHost = true, bannerKind = LiveReconfigureBanner.APPLYING)
    }
