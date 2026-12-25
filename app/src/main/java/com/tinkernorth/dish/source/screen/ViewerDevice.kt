// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.SOUND_CHANNELS
import com.tinkernorth.dish.core.model.SOUND_CODEC
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerAudioDto
import com.tinkernorth.dish.core.model.ViewerDisplayDto
import com.tinkernorth.dish.core.model.ViewerDto
import com.tinkernorth.dish.core.model.ViewerSalt
import com.tinkernorth.dish.core.model.ViewerVideoDto

// This device as a viewer, from facts a test can write down: its panel, its decoders, its link.

data class PanelFacts(
    val width: Int,
    val height: Int,
    val refreshHz: Int,
)

data class DecoderFacts(
    val name: String,
    val codec: VideoCodec,
    val hardware: Boolean,
    val maxWidth: Int,
    val maxHeight: Int,
    // At the largest picture the panel can use.
    val maxFps: Int,
)

enum class ViewerLink(
    val wire: String,
) {
    WIFI("wifi"),
    ETHERNET("ethernet"),
    USB("usb"),
}

// The PC scales its picture to the panel as it is held for a picture: wide.
internal fun widePanel(facts: PanelFacts): PanelFacts =
    PanelFacts(
        width = maxOf(facts.width, facts.height),
        height = minOf(facts.width, facts.height),
        refreshHz = facts.refreshHz.coerceAtLeast(1),
    )

// The largest picture both a decoder and a panel can take, which is the size its rate is asked for at.
internal fun largestUsefulPicture(
    maxWidth: Int,
    maxHeight: Int,
    panel: PanelFacts,
): Pair<Int, Int> = minOf(maxWidth, panel.width) to minOf(maxHeight, panel.height)

// One decoder for each codec, the PC's better codec first: the hardware one that takes the largest
// picture. A codec only software decodes is not offered.
internal fun decodersToOffer(found: List<DecoderFacts>): List<DecoderFacts> =
    VideoCodec.entries.mapNotNull { codec ->
        found
            .filter { it.codec == codec && it.hardware && it.maxFps > 0 }
            .maxByOrNull { it.maxWidth.toLong() * it.maxHeight }
    }

internal fun viewerLinkOf(
    ethernet: Boolean,
    usb: Boolean,
): ViewerLink =
    when {
        usb -> ViewerLink.USB
        ethernet -> ViewerLink.ETHERNET
        else -> ViewerLink.WIFI
    }

// AES first only where the CPU runs it: elsewhere it would cost the frames their time.
internal fun ciphersToOffer(hasHardwareAes: Boolean): List<MediaCipher> =
    if (hasHardwareAes) MediaCipher.entries else listOf(MediaCipher.CHACHA20_POLY1305)

internal fun viewerDescriptor(
    port: Int,
    salt: ViewerSalt,
    panel: PanelFacts,
    decoders: List<DecoderFacts>,
    link: ViewerLink,
    hasHardwareAes: Boolean,
): ViewerDto =
    ViewerDto(
        port = port,
        salt = salt,
        video = decoders.map { ViewerVideoDto(it.codec.wire, it.maxWidth, it.maxHeight, it.maxFps) },
        display = widePanel(panel).let { ViewerDisplayDto(it.width, it.height, it.refreshHz) },
        audio = ViewerAudioDto(codecs = listOf(SOUND_CODEC), maxChannels = SOUND_CHANNELS),
        aead = ciphersToOffer(hasHardwareAes).map(MediaCipher::wire),
        link = link.wire,
    )
