// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import java.util.Locale
import kotlin.math.roundToInt

internal const val HDR_TYPE_DOLBY_VISION = 1
internal const val HDR_TYPE_HDR10 = 2
internal const val HDR_TYPE_HLG = 3
internal const val HDR_TYPE_HDR10_PLUS = 4
internal const val FIRST_API_WITH_HDR10 = 24
internal const val FIRST_API_WITH_HDR10_PLUS_AND_AV1 = 29
internal const val PROFILE_HEVC_MAIN10 = 2
internal const val PROFILE_HEVC_MAIN10_HDR10 = 4096
internal const val PROFILE_HEVC_MAIN10_HDR10_PLUS = 8192
internal const val PROFILE_AV1_MAIN10 = 2
internal const val PROFILE_AV1_MAIN10_HDR10 = 4096
internal const val PROFILE_AV1_MAIN10_HDR10_PLUS = 8192
internal const val PROFILE_HEVC_REXT_444 = 4
internal const val PROFILE_AV1_HIGH = 1
internal const val PROFILE_AV1_PROFESSIONAL = 2
internal const val MIME_VIDEO_HEVC = "video/hevc"
internal const val MIME_VIDEO_AV1 = "video/av01"

enum class PanelHdrFormat {
    HDR10,
    HLG,
    DOLBY_VISION,
    HDR10_PLUS,
}

data class ProbedDisplayMode(
    val modeId: Int,
    val width: Int,
    val height: Int,
    val refreshHz: Float,
    val hdrFormats: Set<PanelHdrFormat> = emptySet(),
) {
    val pixelArea: Long get() = width.toLong() * height.toLong()
    val wideWidth: Int get() = maxOf(width, height)
    val wideHeight: Int get() = minOf(width, height)
    val supportsHdr10: Boolean get() = PanelHdrFormat.HDR10 in hdrFormats || PanelHdrFormat.HDR10_PLUS in hdrFormats
}

/** Formats a live Auto display probe readout (D-103), e.g. `3840×2160 · 120 Hz · HDR10`. */
fun formatPanelAutoSummary(
    panel: PanelFacts,
    hdr10Label: String,
    sdrLabel: String,
): String {
    val wide = widePanel(panel)
    val range = if (wide.hdr10) hdr10Label else sdrLabel
    return "${wide.width}\u00D7${wide.height} \u00B7 ${wide.refreshHz} Hz \u00B7 $range"
}

internal fun supportsYuv444Profile(
    mime: String,
    profiles: IntArray,
    sdkInt: Int,
): Boolean =
    when (mime.lowercase(Locale.ROOT)) {
        MIME_VIDEO_AV1 ->
            sdkInt >= FIRST_API_WITH_HDR10_PLUS_AND_AV1 &&
                profiles.any { it == PROFILE_AV1_HIGH || it == PROFILE_AV1_PROFESSIONAL }
        MIME_VIDEO_HEVC -> profiles.any { it == PROFILE_HEVC_REXT_444 }
        else -> false
    }

internal fun panelHdrFormatsOf(
    sdkInt: Int,
    supportedHdrTypes: IntArray,
): Set<PanelHdrFormat> {
    if (sdkInt < FIRST_API_WITH_HDR10 || supportedHdrTypes.isEmpty()) return emptySet()
    val out = LinkedHashSet<PanelHdrFormat>(supportedHdrTypes.size)
    for (type in supportedHdrTypes) {
        when (type) {
            HDR_TYPE_HDR10 -> out.add(PanelHdrFormat.HDR10)
            HDR_TYPE_HLG -> out.add(PanelHdrFormat.HLG)
            HDR_TYPE_DOLBY_VISION -> out.add(PanelHdrFormat.DOLBY_VISION)
            HDR_TYPE_HDR10_PLUS -> out.add(PanelHdrFormat.HDR10_PLUS)
        }
    }
    return out
}

internal fun panelSupportsHdr10(
    sdkInt: Int,
    supportedHdrTypes: IntArray,
): Boolean =
    sdkInt >= FIRST_API_WITH_HDR10 &&
        (HDR_TYPE_HDR10 in supportedHdrTypes || HDR_TYPE_HDR10_PLUS in supportedHdrTypes)

internal fun bestDisplayPanelOf(
    modes: List<ProbedDisplayMode>,
    fallbackMode: ProbedDisplayMode?,
    displayHdrFormats: Set<PanelHdrFormat>,
    isHdrDisplay: Boolean,
    desiredMaxLuminance: Float,
    sdkInt: Int,
): PanelFacts {
    val validModes = modes.filter { it.width > 0 && it.height > 0 && it.refreshHz > 0f }
    val candidates = if (validModes.isNotEmpty()) validModes else listOfNotNull(fallbackMode)
    if (candidates.isEmpty()) {
        return PanelFacts(FALLBACK_PANEL_WIDTH, FALLBACK_PANEL_HEIGHT, FALLBACK_PANEL_HZ)
    }
    val maxArea = candidates.maxOf(ProbedDisplayMode::pixelArea)
    val maxResModes = candidates.filter { it.pixelArea == maxArea }
    val bestMode =
        maxResModes.maxWithOrNull(compareBy<ProbedDisplayMode>({ it.refreshHz }, { it.supportsHdr10 }))
            ?: candidates.first()
    val allRates =
        candidates
            .map { it.refreshHz.roundToInt().coerceAtLeast(1) }
            .toSortedSet()
    val modeHdrFormats = maxResModes.flatMapTo(LinkedHashSet()) { it.hdrFormats }
    val combinedHdrFormats =
        buildSet {
            addAll(modeHdrFormats)
            addAll(displayHdrFormats)
            if (isHdrDisplay && isEmpty() && sdkInt >= FIRST_API_WITH_HDR10) {
                add(PanelHdrFormat.HDR10)
            }
        }
    val hdr10 =
        sdkInt >= FIRST_API_WITH_HDR10 &&
            (PanelHdrFormat.HDR10 in combinedHdrFormats || PanelHdrFormat.HDR10_PLUS in combinedHdrFormats)
    val maxNits = maxLuminanceNitsOf(hdr10, desiredMaxLuminance)
    return PanelFacts(
        width = bestMode.width,
        height = bestMode.height,
        refreshHz = bestMode.refreshHz.roundToInt().coerceAtLeast(1),
        hdr10 = hdr10,
        maxLuminanceNits = maxNits,
        hdrFormats = combinedHdrFormats,
        supportedRefreshRatesHz = allRates,
        supportedModes = candidates,
    )
}

internal fun maxLuminanceNitsOf(
    hdr10Supported: Boolean,
    desiredMaxLuminance: Float,
): Int {
    if (!hdr10Supported || !desiredMaxLuminance.isFinite() || desiredMaxLuminance <= 0f) return 0
    return desiredMaxLuminance.roundToInt()
}

internal fun supportsHdr10Profile(
    mime: String,
    profiles: IntArray,
    sdkInt: Int,
): Boolean {
    if (sdkInt < FIRST_API_WITH_HDR10) return false
    return when (mime.lowercase(Locale.ROOT)) {
        MIME_VIDEO_HEVC -> supportsHevcMain10(profiles, sdkInt)
        MIME_VIDEO_AV1 -> supportsAv1Main10(profiles, sdkInt)
        else -> false
    }
}

private fun supportsHevcMain10(
    profiles: IntArray,
    sdkInt: Int,
): Boolean =
    profiles.any { profile ->
        profile == PROFILE_HEVC_MAIN10 ||
            profile == PROFILE_HEVC_MAIN10_HDR10 ||
            (sdkInt >= FIRST_API_WITH_HDR10_PLUS_AND_AV1 && profile == PROFILE_HEVC_MAIN10_HDR10_PLUS)
    }

private fun supportsAv1Main10(
    profiles: IntArray,
    sdkInt: Int,
): Boolean =
    sdkInt >= FIRST_API_WITH_HDR10_PLUS_AND_AV1 &&
        profiles.any { profile ->
            profile == PROFILE_AV1_MAIN10 ||
                profile == PROFILE_AV1_MAIN10_HDR10 ||
                profile == PROFILE_AV1_MAIN10_HDR10_PLUS
        }
