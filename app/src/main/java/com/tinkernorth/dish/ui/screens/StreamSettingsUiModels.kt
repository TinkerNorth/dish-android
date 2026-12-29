// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.core.model.STREAM_BITRATE_AUTO_MBPS
import com.tinkernorth.dish.core.model.STREAM_REFRESH_AUTO_HZ
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingKnob
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.dishListOf

/** Capability gates for one target PC + local device so unsupported options show clear disabled hints. */
@Immutable
data class StreamCapabilitiesUi(
    val hdrSupported: Boolean = true,
    val chroma444Supported: Boolean = false,
    val virtualDisplaySupported: Boolean = true,
    val pyrowaveSupported: Boolean = false,
    val sessionModeSupported: Boolean = true,
    val av1Supported: Boolean = true,
    val hevcSupported: Boolean = true,
    val liveReconfigureSupported: Boolean = true,
    val isMoonlight: Boolean = false,
    val supportedPacingModes: DishList<StreamFramePacing> = DEFAULT_PACING_MODES,
    val supportedRefreshPresetsHz: DishList<Int> = DEFAULT_REFRESH_PRESETS,
) {
    companion object {
        val DEFAULT_REFRESH_PRESETS: DishList<Int> = dishListOf(STREAM_REFRESH_AUTO_HZ, 30, 60, 90, 120, 144, 165, 240)
        val DEFAULT_PACING_MODES: DishList<StreamFramePacing> =
            dishListOf(StreamFramePacing.LOWEST_LATENCY, StreamFramePacing.BALANCED, StreamFramePacing.SMOOTH)
        val ALL_ENABLED = StreamCapabilitiesUi()
    }
}

/**
 * Immutable UI model driving [StreamSettingsEditorPanel] across all four D-103 entry points:
 * Tier 1 Global defaults, Tier 2 Per-PC overrides, Tier 3 Per-Game overrides, and Tier 4 Live
 * Session Quick Settings.
 */
@Immutable
data class StreamSettingsEditorUi(
    val effective: StreamQuickSettings,
    val sparseOverride: StreamSettingsOverride? = null,
    val autoDisplaySummary: String = "",
    val capabilities: StreamCapabilitiesUi = StreamCapabilitiesUi.ALL_ENABLED,
    val showResetAll: Boolean = false,
    val isLiveSession: Boolean = false,
    val canSaveForGame: Boolean = false,
    val canSaveForPc: Boolean = false,
    val statusNotice: String? = null,
    val resolvedWidth: Int = 1920,
    val resolvedHeight: Int = 1080,
    val resolvedRefreshHz: Int = 60,
) {
    fun isCustom(knob: StreamSettingKnob): Boolean = sparseOverride?.hasOverride(knob) == true
}

/** Refresh-rate preset options combining the panel's probed maximum with standard presets up to 240 Hz+. */
fun refreshPresetsForPanel(
    maxRefreshHz: Int,
    supportedRatesHz: Collection<Int> = emptyList(),
): DishList<Int> {
    val maxCap = maxOf(maxRefreshHz, 60)
    val candidates = linkedSetOf(STREAM_REFRESH_AUTO_HZ, 30, 60)
    val standard = listOf(90, 120, 144, 165, 240)
    for (hz in standard) {
        if (hz <= maxCap || hz in supportedRatesHz) candidates.add(hz)
    }
    for (hz in supportedRatesHz) {
        if (hz >= 30 && hz <= 480) candidates.add(hz)
    }
    if (maxRefreshHz > 60) candidates.add(maxRefreshHz)
    val sorted = listOf(STREAM_REFRESH_AUTO_HZ) + candidates.filter { it > 0 }.sorted()
    return DishList(sorted)
}

internal val STREAM_BITRATE_PRESETS_MBPS: List<Int> =
    listOf(STREAM_BITRATE_AUTO_MBPS, 5, 10, 20, 35, 50, 80, 100, 150, 200, 250)

internal const val SATELLITE_AUTO_BITRATE_FLOOR_MBPS = 2
internal const val SATELLITE_AUTO_BITRATE_CEILING_MBPS = 150

/**
 * Mirrors Satellite's `pickRates()` adaptive rate-control bounds for the current target video mode
 * so the UI can explain concretely what `Auto` means instead of looking uncapped or arbitrary.
 */
@Immutable
internal data class SatelliteAutoBitrateEstimate(
    val floorMbps: Int,
    val startMbps: Int,
    val ceilingMbps: Int,
    val width: Int,
    val height: Int,
    val fps: Int,
)

internal fun estimateSatelliteAutoBitrateRange(
    width: Int,
    height: Int,
    fps: Int,
    codec: com.tinkernorth.dish.core.model.StreamCodecPreference,
    av1Supported: Boolean,
    hevcSupported: Boolean,
): SatelliteAutoBitrateEstimate {
    val safeW = width.coerceAtLeast(320)
    val safeH = height.coerceAtLeast(240)
    val safeFps = fps.coerceIn(24, 480)
    val bpp =
        when (codec) {
            com.tinkernorth.dish.core.model.StreamCodecPreference.AV1 -> 0.09
            com.tinkernorth.dish.core.model.StreamCodecPreference.HEVC -> 0.11
            com.tinkernorth.dish.core.model.StreamCodecPreference.H264 -> 0.16
            com.tinkernorth.dish.core.model.StreamCodecPreference.PYROWAVE -> 0.24
            com.tinkernorth.dish.core.model.StreamCodecPreference.AUTO ->
                when {
                    av1Supported -> 0.09
                    hevcSupported -> 0.11
                    else -> 0.16
                }
        }
    val rawStartMbps = (safeW.toDouble() * safeH.toDouble() * safeFps.toDouble() * bpp) / 1_000_000.0
    val startMbps =
        kotlin.math
            .round(rawStartMbps)
            .toInt()
            .coerceIn(SATELLITE_AUTO_BITRATE_FLOOR_MBPS, SATELLITE_AUTO_BITRATE_CEILING_MBPS)
    val ceilingMbps = (startMbps * 3).coerceIn(startMbps, SATELLITE_AUTO_BITRATE_CEILING_MBPS)
    return SatelliteAutoBitrateEstimate(
        floorMbps = SATELLITE_AUTO_BITRATE_FLOOR_MBPS,
        startMbps = startMbps,
        ceilingMbps = ceilingMbps,
        width = safeW,
        height = safeH,
        fps = safeFps,
    )
}

internal fun nearestStreamBitratePreset(mbps: Int): Int {
    if (mbps <= 0) return STREAM_BITRATE_AUTO_MBPS
    var best = STREAM_BITRATE_PRESETS_MBPS[1]
    var bestDiff = kotlin.math.abs(mbps - best)
    for (i in 2 until STREAM_BITRATE_PRESETS_MBPS.size) {
        val candidate = STREAM_BITRATE_PRESETS_MBPS[i]
        val diff = kotlin.math.abs(mbps - candidate)
        if (diff < bestDiff) {
            best = candidate
            bestDiff = diff
        }
    }
    return best
}

internal inline fun applyStreamKnobEdit(
    ui: StreamSettingsEditorUi,
    onEffective: (StreamQuickSettings) -> Unit,
    noinline onOverride: ((StreamSettingsOverride) -> Unit)?,
    updateOverride: StreamSettingsOverride.() -> StreamSettingsOverride,
    updateEffective: StreamQuickSettings.() -> StreamQuickSettings,
) {
    val sparse = ui.sparseOverride
    if (sparse != null && onOverride != null) {
        onOverride(sparse.updateOverride())
    } else {
        onEffective(ui.effective.updateEffective())
    }
}

internal fun formatAutoDisplaySummary(
    context: android.content.Context,
    panel: com.tinkernorth.dish.source.screen.PanelFacts,
): String =
    context.getString(
        com.tinkernorth.dish.R.string.dish_auto_resolved_s,
        com.tinkernorth.dish.source.screen.formatPanelAutoSummary(
            panel = panel,
            hdr10Label = context.getString(com.tinkernorth.dish.R.string.dish_hdr10),
            sdrLabel = context.getString(com.tinkernorth.dish.R.string.dish_sdr),
        ),
    )

internal fun formatPcStreamQualitySummary(
    context: android.content.Context,
    override: StreamSettingsOverride?,
    autoSummary: String,
): String {
    val count = override?.overrideCount ?: 0
    return if (count > 0) {
        "${context.getString(com.tinkernorth.dish.R.string.dish_custom)} ($count)"
    } else if (autoSummary.isNotBlank()) {
        context.getString(com.tinkernorth.dish.R.string.dish_default_inherited_s, autoSummary)
    } else {
        context.getString(com.tinkernorth.dish.R.string.dish_default)
    }
}
