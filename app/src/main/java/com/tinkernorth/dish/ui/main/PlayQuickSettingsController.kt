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
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.classifyLiveReconfigurePath
import com.tinkernorth.dish.core.model.sparseOverrideFrom
import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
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
import com.tinkernorth.dish.ui.screens.refreshPresetsForPanel
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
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
) {
    private val visible = MutableStateFlow(false)
    private val liveOverride = MutableStateFlow(StreamSettingsOverride.EMPTY)
    private val noticeText = MutableStateFlow<String?>(null)
    private var applyJob: Job? = null
    private var installed = false

    val isOpen: Boolean get() = visible.value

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
        val editorUi =
            StreamSettingsEditorUi(
                effective = resolved.effective,
                sparseOverride = live,
                autoDisplaySummary = autoSummary,
                capabilities = currentCapabilities(panel.refreshHz, panel.supportedRefreshRatesHz),
                showResetAll = !live.isEmpty || !global.isAllAuto || perPc[connectionId] != null || hasGameOverride,
                isLiveSession = true,
                canSaveForGame = !appId.isNullOrBlank(),
                canSaveForPc = connectionId.isNotBlank(),
                statusNotice = notice,
            )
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

    fun close(container: ComposeView) {
        visible.value = false
        container.visibility = View.GONE
    }

    fun dispose() {
        applyJob?.cancel()
        applyJob = null
        visible.value = false
    }

    private fun currentAppId(): String? =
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

    private fun currentCapabilities(
        maxRefreshHz: Int,
        supportedRatesHz: Collection<Int>,
    ): StreamCapabilitiesUi {
        val presets = refreshPresetsForPanel(maxRefreshHz, supportedRatesHz)
        val panel = deps.deviceSource.panel()
        val decoders = deps.deviceSource.decoders(panel)
        val hasAv1 = decoders.any { it.codec == VideoCodec.AV1 }
        val hasHevc = decoders.any { it.codec == VideoCodec.HEVC }
        val localHdr = panel.hdr10 && decoders.any { it.hdr10 }
        val localChroma444 = decoders.any { it.chroma444 }
        return if (isMoonlight) {
            val info = deps.moonlightHostFacts.state.value[connectionId]
            val vendor =
                deps.moonlight
                    .get(connectionId)
                    ?.host
                    ?.value
                    ?.vendor
            val virtualOk =
                info?.supportsVirtualDisplay == true ||
                    vendor == MoonlightVendor.APOLLO ||
                    vendor == MoonlightVendor.VIBEPOLLO
            StreamCapabilitiesUi(
                hdrSupported = localHdr && (info == null || info.supportsHevcHdr10 || info.supportsAv1Hdr10),
                chroma444Supported = localChroma444 && info?.supportsYuv444 == true,
                virtualDisplaySupported = virtualOk,
                pyrowaveSupported = false,
                sessionModeSupported = false,
                av1Supported = hasAv1 && (info == null || info.supportsAv1),
                hevcSupported = hasHevc && (info == null || info.supportsHevc),
                supportedRefreshPresetsHz = presets,
            )
        } else {
            val features = deps.hostFeaturesStore.featuresFor(connectionId)
            StreamCapabilitiesUi(
                hdrSupported = localHdr,
                chroma444Supported = localChroma444,
                virtualDisplaySupported = features?.screen != false,
                pyrowaveSupported = false,
                sessionModeSupported = true,
                av1Supported = hasAv1,
                hevcSupported = hasHevc,
                supportedRefreshPresetsHz = presets,
            )
        }
    }

    private fun applyEffectiveChange(desired: StreamQuickSettings) {
        val parent = deps.streamSettings.resolve(hostId = connectionId, appId = currentAppId()).effective
        applyLiveOverride(sparseOverrideFrom(desired = desired, parent = parent))
    }

    private fun applyLiveOverride(nextOverride: StreamSettingsOverride) {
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
        val pacingOnly = before.effective.copy(pacing = after.effective.pacing) == after.effective
        if (pacingOnly) return

        val bannerText =
            activity.getString(
                if (path == LiveReconfigurePath.FAST_PATH_3_RECONNECT) {
                    R.string.dish_switching
                } else {
                    R.string.dish_applying
                },
            )
        applyJob?.cancel()
        applyJob =
            activity.lifecycleScope.launch {
                onTransientBanner(bannerText)
                try {
                    if (isMoonlight) {
                        deps.moonlight.reconfigureLiveStream(connectionId, after, deps.deviceSource)
                    } else {
                        deps.screenController.applyLiveQuickSettings(connectionId, after, liveOverride.value)
                    }
                } finally {
                    onTransientBanner(null)
                }
            }
    }

    private fun resetLiveToDefaults() {
        applyLiveOverride(StreamSettingsOverride.EMPTY)
    }

    private fun saveForCurrentGame() {
        val appId = currentAppId() ?: return
        val resolved = deps.streamSettings.resolve(hostId = connectionId, appId = appId, liveSession = liveOverride.value)
        deps.streamSettings.saveLiveForGame(connectionId, appId, resolved.effective)
        liveOverride.value = StreamSettingsOverride.EMPTY
        noticeText.value = activity.getString(R.string.dish_saved_for_this_game)
    }

    private fun saveForCurrentPc() {
        val resolved = deps.streamSettings.resolve(hostId = connectionId, appId = currentAppId(), liveSession = liveOverride.value)
        deps.streamSettings.saveLiveForPc(connectionId, resolved.effective)
        liveOverride.value = StreamSettingsOverride.EMPTY
        noticeText.value = activity.getString(R.string.dish_saved_for_this_pc)
    }
}
