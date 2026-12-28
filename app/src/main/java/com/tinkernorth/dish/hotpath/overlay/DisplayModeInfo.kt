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
    currentPreferredModeId: Int = 0,
): Int {
    val best =
        modes
            .filter { it.width == current.width && it.height == current.height }
            .maxByOrNull { it.refreshRate }
            ?: return 0
    if (best.refreshRate > current.refreshRate + REFRESH_RATE_EPSILON_HZ) return best.modeId
    return if (currentPreferredModeId != 0 && currentPreferredModeId == current.modeId) current.modeId else 0
}

// While showing a PC's picture, ask the display for the picture's resolution, rate and HDR capability
// where a supported mode matches it (e.g. switching a 1080p Android TV UI into a 4K60/120 HDR10
// mode, and switching cleanly back on SDR); otherwise fall back to the highest rate (D-91, D-103).
// Preserves [currentPreferredModeId] when the display is already in that chosen mode so calling this
// repeatedly never clears `preferredDisplayModeId` to 0 and snaps back to the OS default mode.
internal fun preferredDisplayModeIdForFps(
    modes: List<DisplayModeInfo>,
    current: DisplayModeInfo,
    targetFps: Int?,
    targetWidth: Int? = null,
    targetHeight: Int? = null,
    preferHdr10: Boolean = false,
    currentPreferredModeId: Int = 0,
): Int {
    val requestedWidth = targetWidth ?: 0
    val requestedHeight = targetHeight ?: 0
    if (requestedWidth <= 0 || requestedHeight <= 0) {
        return preferredSameResolutionModeId(modes, current, targetFps, currentPreferredModeId)
    }
    if (modes.isEmpty()) return 0
    val pool = resolutionPoolFor(modes, current, maxOf(requestedWidth, requestedHeight), minOf(requestedWidth, requestedHeight))
    val hdrPool = filterByHdrPreference(pool, preferHdr10)
    val chosen = chooseModeForFps(hdrPool, current, targetFps) ?: return 0
    return resolveModeIdKeepingPreference(chosen.modeId, current.modeId, currentPreferredModeId)
}

private fun preferredSameResolutionModeId(
    modes: List<DisplayModeInfo>,
    current: DisplayModeInfo,
    targetFps: Int?,
    currentPreferredModeId: Int = 0,
): Int {
    if (targetFps == null || targetFps <= 0) return highestRefreshRateModeId(modes, current, currentPreferredModeId)
    val sameRes = modes.filter { it.width == current.width && it.height == current.height }
    val matched =
        sameRes
            .minByOrNull { abs(it.refreshRate - targetFps.toFloat()) }
            ?.takeIf { abs(it.refreshRate - targetFps.toFloat()) <= REFRESH_RATE_EPSILON_HZ }
    if (matched != null) {
        if (abs(current.refreshRate - matched.refreshRate) <= REFRESH_RATE_EPSILON_HZ) {
            return resolveModeIdKeepingPreference(current.modeId, current.modeId, currentPreferredModeId)
        }
        return matched.modeId
    }
    return highestRefreshRateModeId(modes, current, currentPreferredModeId)
}

private fun resolveModeIdKeepingPreference(
    chosenModeId: Int,
    currentModeId: Int,
    currentPreferredModeId: Int,
): Int {
    if (chosenModeId != currentModeId) return chosenModeId
    return if (currentPreferredModeId == chosenModeId) chosenModeId else 0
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
    current: DisplayModeInfo,
    targetFps: Int?,
): DisplayModeInfo? {
    if (pool.isEmpty()) return null
    val currentInPool = pool.firstOrNull { it.modeId == current.modeId }
    // Avoid forcing an HDMI display-mode renegotiation between fractional and integer rates
    // (e.g. 59.94 Hz vs 60.00 Hz) when the current mode already matches resolution, HDR, and
    // is within REFRESH_RATE_EPSILON_HZ of the target rate.
    val matchedTarget =
        if (targetFps != null && targetFps > 0) {
            if (currentInPool != null && abs(currentInPool.refreshRate - targetFps.toFloat()) <= REFRESH_RATE_EPSILON_HZ) {
                currentInPool
            } else {
                pool
                    .minByOrNull { abs(it.refreshRate - targetFps.toFloat()) }
                    ?.takeIf { abs(it.refreshRate - targetFps.toFloat()) <= REFRESH_RATE_EPSILON_HZ }
            }
        } else {
            null
        }
    val best = pool.maxByOrNull(DisplayModeInfo::refreshRate)
    return matchedTarget
        ?: when {
            best == null -> null
            currentInPool != null && best.refreshRate <= currentInPool.refreshRate + REFRESH_RATE_EPSILON_HZ -> currentInPool
            else -> best
        }
}

// Panels report rates as floats (59.96, 60.0); require a clear gap so float noise can't trigger a switch.
private const val REFRESH_RATE_EPSILON_HZ = 1f
