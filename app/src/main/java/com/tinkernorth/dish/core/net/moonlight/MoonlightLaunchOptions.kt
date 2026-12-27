// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

/**
 * Optional stream parameters carried on `/launch` and `/resume` for audio layout, HDR,
 * refresh rate, and Apollo/Vibepollo virtual displays.
 */
data class MoonlightLaunchOptions(
    val audioChannels: Int = 2,
    val localAudioPlayMode: Int = 0,
    val hdr: Boolean = false,
    val virtualDisplay: Boolean = false,
    val scaleFactor: Int? = null,
    val refreshRateX100: Int? = null,
)

fun appAsset(
    address: String,
    httpsPort: Int,
    uniqueId: String,
    appId: String,
): String =
    "https://$address:$httpsPort/appasset?" +
        encodeMoonlightQuery(
            mapOf(
                "uniqueid" to uniqueId,
                "appid" to appId,
                "AssetType" to "2",
                "AssetIdx" to "0",
            ),
        )

/** Apollo / Vibepollo one-time-passphrase pairing endpoint. */
fun otpPairHttps(
    address: String,
    httpsPort: Int,
    uniqueId: String,
    otpPassphrase: String,
    deviceName: String,
): String =
    "https://$address:$httpsPort/pair?" +
        encodeMoonlightQuery(
            mapOf(
                "uniqueid" to uniqueId,
                "phrase" to "otppair",
                "otp" to otpPassphrase,
                "devicename" to deviceName,
            ),
        )

/** Computes the GameStream `surroundAudioInfo` bitfield (`(channelMask shl 16) or channelCount`). */
fun surroundAudioInfoFor(channels: Int): Int =
    when (channels) {
        6 -> (0x3F shl 16) or 6 // 5.1 (FL, FR, FC, LFE, RL, RR)
        8 -> (0x63F shl 16) or 8 // 7.1 (FL, FR, FC, LFE, RL, RR, SL, SR)
        else -> (0x03 shl 16) or 2 // Stereo (FL, FR)
    }
