// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import java.util.Locale
import kotlin.math.roundToInt

internal const val HDR_TYPE_HDR10 = 2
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

internal fun panelSupportsHdr10(
    sdkInt: Int,
    supportedHdrTypes: IntArray,
): Boolean = sdkInt >= FIRST_API_WITH_HDR10 && HDR_TYPE_HDR10 in supportedHdrTypes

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
