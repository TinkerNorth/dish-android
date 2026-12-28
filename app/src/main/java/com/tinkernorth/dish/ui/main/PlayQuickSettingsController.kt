// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.view.View
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.isVisible
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.LiveReconfigurePath
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.classifyLiveReconfigurePath
import com.tinkernorth.dish.core.model.sparseOverrideFrom
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.screen.formatPanelAutoSummary
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.PerGameSettingsKey
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.source.store.ThemeMode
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
 * Coordinates the D-103 live mid-stream Quick Settings drawer inside [PlaySurfaceActivity]:
 * owns transient live-session overrides, routes Fast Path 1/2/3 live apply to Satellite or
 * Moonlight without interrupting playback, and handles promotion to Tier 2 (Per-PC) or Tier 3
 * (Per-Game).
 */
@Stable
internal class PlayQuickSettingsController(
    private val activity: PlaySurfaceActivity,
    private val connectionId: String,
    private val isMoonlight: Boolean,
    private val isTelevision: Boolean,
    private val isHandheld: Boolean,
    private val deps: PlayQuickSettingsDeps,
    private val onTransientBanner: (String?) -> Unit,
    private val onLiveFormatReconfigure: (ResolvedStreamSettings) -> Unit = {},
) {
    private val visible = MutableStateFlow(false)
    private val liveOverride = MutableStateFlow(StreamSettingsOverride.EMPTY)
    private val noticeText = MutableStateFlow<String?>(null)
    private var applyJob: Job? = null
    private var installed = false

    val isOpen: Boolean get() = visible.value
    val liveOverrideState: StateFlow<StreamSettingsOverride> get() = liveOverride.asStateFlow()
    val noticeState: StateFlow<String?> get() = noticeText.asStateFlow()

    fun open(container: ComposeView) {
        if (!installed) {
            installed = true
            container.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            val dismiss: () -> Unit = { close(container) }
            container.setContent { QuickSettingsOverlayContent(onDismiss = dismiss) }
        }
        noticeText.value = null
        visible.value = true
        container.isVisible = true
    }

    @Composable
    private fun QuickSettingsOverlayContent(onDismiss: () -> Unit) {
        val isVisible by visible.collectAsStateWithLifecycle()
        val themeMode by deps.themePreferenceStore.state.collectAsStateWithLifecycle()
        val live by liveOverride.collectAsStateWithLifecycle()
        val notice by noticeText.collectAsStateWithLifecycle()
        val panel by deps.streamSettings.panelState.collectAsStateWithLifecycle()
        val global by deps.streamSettings.globalState.collectAsStateWithLifecycle()
        val perPc by deps.streamSettings.perPcOverrides.collectAsStateWithLifecycle()
        val perGame by deps.streamSettings.perGameOverrides.collectAsStateWithLifecycle()
        if (!isVisible) return
        val darkTheme =
            when (themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
        val appId = currentAppId()
        val editorUi = buildOverlayEditorUi(appId, panel, global, perPc, perGame, live, notice)
        DishTheme(darkTheme = darkTheme) {
            PlayQuickSettingsOverlay(
                ui = editorUi,
                isTelevision = isTelevision,
                isHandheld = isHandheld,
                onOverrideChange = ::applyLiveOverride,
                onEffectiveChange = ::applyEffectiveChange,
                onResetAll = ::resetLiveToDefaults,
                onSaveForGame = ::saveForCurrentGame,
                onSaveForPc = ::saveForCurrentPc,
                onDismiss = onDismiss,
            )
        }
    }

    private fun buildOverlayEditorUi(
        appId: String?,
        panel: com.tinkernorth.dish.source.screen.PanelFacts,
        global: StreamQuickSettings,
        perPc: Map<String, StreamSettingsOverride>,
        perGame: Map<PerGameSettingsKey, StreamSettingsOverride>,
        live: StreamSettingsOverride,
        notice: String?,
    ): StreamSettingsEditorUi {
        val resolved = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = live, panel = panel)
        val autoSummary =
            activity.getString(
                R.string.dish_auto_resolved_s,
                formatPanelAutoSummary(
                    panel = panel,
                    hdr10Label = activity.getString(R.string.dish_hdr10),
                    sdrLabel = activity.getString(R.string.dish_sdr),
                ),
            )
        val hasGameOverride = !appId.isNullOrBlank() && perGame.containsKey(PerGameSettingsKey(connectionId, appId))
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
            sparseOverride = live,
            autoDisplaySummary = autoSummary,
            capabilities = capabilities,
            showResetAll = !live.isEmpty || !global.isAllAuto || perPc[connectionId] != null || hasGameOverride,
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

    internal fun clearNotice() {
        noticeText.value = null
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

    internal fun applyEffectiveChange(desired: StreamQuickSettings) {
        val parent = deps.streamSettings.resolve(hostId = connectionId, appId = currentAppId()).effective
        applyLiveOverride(sparseOverrideFrom(desired = desired, parent = parent))
    }

    internal fun applyLiveOverride(nextOverride: StreamSettingsOverride) {
        val appId = currentAppId()
        val before = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = liveOverride.value)
        liveOverride.value = nextOverride.normalized()
        val after = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = liveOverride.value)
        val path = classifyLiveReconfigurePath(before.effective, after.effective, isMoonlight)
        if (path == LiveReconfigurePath.NONE) return

        // Update frame pacing immediately on the local lock-free PictureConfigMailbox.
        if (isMoonlight) {
            deps.moonlight.setLocalPicturePacing(connectionId, after.effective.pacing)
        } else {
            deps.screenController.setLocalPicturePacing(connectionId, after.effective.pacing)
        }
        // Moonlight has no wire RPC for frame pacing; Satellite Fast Path 1 always sends pacingMode.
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
                        deps.screenController.applyLiveQuickSettings(connectionId, after, liveOverride.value)
                    }
                } finally {
                    if (bannerText != null) onTransientBanner(null)
                }
            }
    }

    internal fun resetLiveToDefaults() {
        applyLiveOverride(StreamSettingsOverride.EMPTY)
    }

    internal fun saveForCurrentGame() {
        val appId = currentAppId() ?: return
        deps.streamSettings.saveLiveForGame(connectionId, appId, liveOverride.value)
        liveOverride.value = StreamSettingsOverride.EMPTY
        noticeText.value = activity.getString(R.string.dish_saved_for_this_game)
    }

    internal fun saveForCurrentPc() {
        deps.streamSettings.saveLiveForPc(connectionId, liveOverride.value)
        liveOverride.value = StreamSettingsOverride.EMPTY
        noticeText.value = activity.getString(R.string.dish_saved_for_this_pc)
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
