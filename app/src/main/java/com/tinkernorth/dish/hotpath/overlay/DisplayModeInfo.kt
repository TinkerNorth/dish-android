// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.hotpath.overlay

import kotlin.math.abs

// One entry of Display.supportedModes, reduced to what display mode selection compares.
internal data class DisplayModeInfo(
    val modeId: Int,
    val width: Int,
    val height: Int,
    val refreshRate: Float,
    val hdr10: Boolean = false,
) {
    val wideWidth: Int get() = maxOf(width, height)
    val wideHeight: Int get() = minOf(width, height)
    val pixelArea: Long get() = width.toLong() * height.toLong()
}

// Highest-refresh mode at the CURRENT physical resolution; switching resolution would force a reconfigure
// and is not worth it. Returns 0 (no preference) when the current mode already has the best available rate.
internal fun highestRefreshRateModeId(
    modes: List<DisplayModeInfo>,
    current: DisplayModeInfo,
): Int {
    val best =
        modes
            .filter { it.width == current.width && it.height == current.height }
            .maxByOrNull { it.refreshRate }
            ?: return 0
    return if (best.refreshRate > current.refreshRate + REFRESH_RATE_EPSILON_HZ) best.modeId else 0
}

// While showing a PC's picture, ask the display for the picture's resolution, rate and HDR capability
// where a supported mode matches it (e.g. switching a 1080p Android TV UI into a 4K60/120 HDR10
// mode, and switching cleanly back on SDR); otherwise fall back to the highest rate (D-91, D-103).
// Returns 0 when the current mode already matches the chosen mode.
internal fun preferredDisplayModeIdForFps(
    modes: List<DisplayModeInfo>,
    current: DisplayModeInfo,
    targetFps: Int?,
    targetWidth: Int? = null,
    targetHeight: Int? = null,
    preferHdr10: Boolean = false,
): Int {
    val requestedWidth = targetWidth ?: 0
    val requestedHeight = targetHeight ?: 0
    if (requestedWidth <= 0 || requestedHeight <= 0) {
        return preferredSameResolutionModeId(modes, current, targetFps)
    }
    if (modes.isEmpty()) return 0
    val pool = resolutionPoolFor(modes, current, maxOf(requestedWidth, requestedHeight), minOf(requestedWidth, requestedHeight))
    val hdrPool = filterByHdrPreference(pool, preferHdr10)
    val chosen = chooseModeForFps(hdrPool, targetFps) ?: return 0
    return if (chosen.modeId == current.modeId) 0 else chosen.modeId
}

private fun preferredSameResolutionModeId(
    modes: List<DisplayModeInfo>,
    current: DisplayModeInfo,
    targetFps: Int?,
): Int {
    if (targetFps == null || targetFps <= 0) return highestRefreshRateModeId(modes, current)
    val sameRes = modes.filter { it.width == current.width && it.height == current.height }
    val matched =
        sameRes
            .minByOrNull { abs(it.refreshRate - targetFps.toFloat()) }
            ?.takeIf { abs(it.refreshRate - targetFps.toFloat()) <= REFRESH_RATE_EPSILON_HZ }
    if (matched != null) {
        return if (abs(current.refreshRate - matched.refreshRate) <= REFRESH_RATE_EPSILON_HZ) 0 else matched.modeId
    }
    return highestRefreshRateModeId(modes, current)
}

private fun resolutionPoolFor(
    modes: List<DisplayModeInfo>,
    current: DisplayModeInfo,
    wideTargetW: Int,
    wideTargetH: Int,
): List<DisplayModeInfo> {
    val exact = modes.filter { it.wideWidth == wideTargetW && it.wideHeight == wideTargetH }
    if (exact.isNotEmpty()) return exact
    val targetArea = wideTargetW.toLong() * wideTargetH.toLong()
    val canUpscale = targetArea > current.pixelArea
    if (canUpscale) {
        val larger = modes.filter { it.wideWidth >= wideTargetW && it.wideHeight >= wideTargetH }
        val targetPool = larger.ifEmpty { modes }
        val bestArea = targetPool.maxOf(DisplayModeInfo::pixelArea)
        return targetPool.filter { it.pixelArea == bestArea }
    }
    val sameRes = modes.filter { it.width == current.width && it.height == current.height }
    return sameRes.ifEmpty { modes }
}

private fun filterByHdrPreference(
    pool: List<DisplayModeInfo>,
    preferHdr10: Boolean,
): List<DisplayModeInfo> {
    val preferred = if (preferHdr10) pool.filter(DisplayModeInfo::hdr10) else pool.filterNot(DisplayModeInfo::hdr10)
    return preferred.ifEmpty { pool }
}

private fun chooseModeForFps(
    pool: List<DisplayModeInfo>,
    targetFps: Int?,
): DisplayModeInfo? {
    if (pool.isEmpty()) return null
    if (targetFps != null && targetFps > 0) {
        val exact =
            pool
                .minByOrNull { abs(it.refreshRate - targetFps.toFloat()) }
                ?.takeIf { abs(it.refreshRate - targetFps.toFloat()) <= REFRESH_RATE_EPSILON_HZ }
        if (exact != null) return exact
    }
    return pool.maxByOrNull(DisplayModeInfo::refreshRate)
}

// Panels report rates as floats (59.96, 60.0); require a clear gap so float noise can't trigger a switch.
private const val REFRESH_RATE_EPSILON_HZ = 1f
