// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.SOUND_CHANNELS
import com.tinkernorth.dish.core.model.SOUND_CODEC
import com.tinkernorth.dish.core.model.StreamChromaPreference
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerAudioDto
import com.tinkernorth.dish.core.model.ViewerDisplayDto
import com.tinkernorth.dish.core.model.ViewerDto
import com.tinkernorth.dish.core.model.ViewerSalt
import com.tinkernorth.dish.core.model.ViewerVideoDto
import java.util.Locale

// This device as a viewer, from facts a test can write down: its panel, its decoders, its link.

internal const val FALLBACK_PANEL_WIDTH = 1920
internal const val FALLBACK_PANEL_HEIGHT = 1080
internal const val FALLBACK_PANEL_HZ = 60

data class PanelFacts(
    val width: Int,
    val height: Int,
    val refreshHz: Int,
    val hdr10: Boolean = false,
    val maxLuminanceNits: Int = 0,
    val hdrFormats: Set<PanelHdrFormat> = if (hdr10) setOf(PanelHdrFormat.HDR10) else emptySet(),
    val supportedRefreshRatesHz: Set<Int> = setOf(refreshHz.coerceAtLeast(1)),
    val supportedModes: List<ProbedDisplayMode> = emptyList(),
)

data class VideoBounds(
    val maxWidth: Int,
    val maxHeight: Int,
    val widthAlignment: Int = 1,
    val heightAlignment: Int = 1,
)

data class DecoderFacts(
    val name: String,
    val codec: VideoCodec,
    val hardware: Boolean,
    val maxWidth: Int,
    val maxHeight: Int,
    // At the largest picture the panel can use.
    val maxFps: Int,
    val lowLatency: Boolean = false,
    val alias: Boolean = false,
    val excluded: Boolean = false,
    val hdr10: Boolean = false,
    val chroma444: Boolean = false,
)

enum class ViewerLink(
    val wire: String,
) {
    WIFI("wifi"),
    ETHERNET("ethernet"),
    USB("usb"),
}

private val STANDARD_REFERENCE_SIZES: List<Pair<Int, Int>> =
    listOf(
        3840 to 2160,
        2560 to 1440,
        1920 to 1080,
        1280 to 720,
    )

// The PC scales its picture to the panel as it is held for a picture: wide.
internal fun widePanel(facts: PanelFacts): PanelFacts =
    PanelFacts(
        width = maxOf(facts.width, facts.height),
        height = minOf(facts.width, facts.height),
        refreshHz = facts.refreshHz.coerceAtLeast(1),
        hdr10 = facts.hdr10,
        maxLuminanceNits = if (facts.hdr10) facts.maxLuminanceNits.coerceAtLeast(0) else 0,
        hdrFormats = facts.hdrFormats,
        supportedRefreshRatesHz = facts.supportedRefreshRatesHz,
        supportedModes = facts.supportedModes,
    )

// The largest picture both a decoder and a panel can take, which is the size its rate is asked for at.
internal fun largestUsefulPicture(
    maxWidth: Int,
    maxHeight: Int,
    panel: PanelFacts,
): Pair<Int, Int> = minOf(maxWidth, panel.width) to minOf(maxHeight, panel.height)

// Sizes to probe a decoder's supported frame rate at, aligned to its own granularity first and then
// falling back to standard aspect-safe reference sizes so non-16-aligned panels never lose a decoder.
internal fun probeSizesFor(
    bounds: VideoBounds,
    panel: PanelFacts,
): List<Pair<Int, Int>> {
    val (rawWidth, rawHeight) = largestUsefulPicture(bounds.maxWidth, bounds.maxHeight, panel)
    val stepW = bounds.widthAlignment.coerceAtLeast(1)
    val stepH = bounds.heightAlignment.coerceAtLeast(1)
    val candidates = LinkedHashSet<Pair<Int, Int>>()
    val initialW = if (rawWidth <= 0) 0 else rawWidth - (rawWidth % stepW)
    val initialH = if (rawHeight <= 0) 0 else rawHeight - (rawHeight % stepH)
    if (initialW > 0 && initialH > 0) candidates.add(initialW to initialH)

    val fittingPanel = STANDARD_REFERENCE_SIZES.filter { (w, h) -> w <= rawWidth && h <= rawHeight }
    val largerThanPanel =
        STANDARD_REFERENCE_SIZES
            .filter { (w, h) -> (w > rawWidth || h > rawHeight) && w <= bounds.maxWidth && h <= bounds.maxHeight }
            .asReversed()
    for ((w, h) in fittingPanel + largerThanPanel) {
        if (w > 0 && h > 0) candidates.add(w to h)
        val alignedW = w - (w % stepW)
        val alignedH = h - (h % stepH)
        if (alignedW > 0 && alignedH > 0) candidates.add(alignedW to alignedH)
    }
    return candidates.toList()
}

internal inline fun supportedFrameRateFor(
    bounds: VideoBounds,
    panel: PanelFacts,
    isSizeSupported: (Int, Int) -> Boolean,
    maxRateFor: (Int, Int) -> Int,
): Int {
    for ((width, height) in probeSizesFor(bounds, panel)) {
        if (!isSizeSupported(width, height)) continue
        val rate = maxRateFor(width, height)
        if (rate > 0) return rate
    }
    return 0
}

internal fun isExcludedDecoder(
    name: String,
    securePlayback: Boolean,
    tunneledRequired: Boolean,
): Boolean {
    val lower = name.lowercase(Locale.ROOT)
    val isSecureName = lower.endsWith(".secure") || lower.contains(".secure.")
    return securePlayback || isSecureName || tunneledRequired
}

private fun compareDecoders(
    a: DecoderFacts,
    b: DecoderFacts,
): Int {
    val area = (a.maxWidth.toLong() * a.maxHeight).compareTo(b.maxWidth.toLong() * b.maxHeight)
    val latency = a.lowLatency.compareTo(b.lowLatency)
    val hdr10 = a.hdr10.compareTo(b.hdr10)
    val canonical = (!a.alias).compareTo(!b.alias)
    val aCodec2 = a.name.lowercase(Locale.ROOT).startsWith("c2.")
    val bCodec2 = b.name.lowercase(Locale.ROOT).startsWith("c2.")
    val codec2 = aCodec2.compareTo(bCodec2)
    return when {
        area != 0 -> area
        latency != 0 -> latency
        hdr10 != 0 -> hdr10
        canonical != 0 -> canonical
        codec2 != 0 -> codec2
        else -> a.maxFps.compareTo(b.maxFps)
    }
}

// One decoder for each codec, the PC's better codec first: the hardware one that takes the largest
// picture, preferring low-latency, canonical and Codec2 decoders at equal resolution. A codec only
// software decodes is not offered.
internal fun decodersToOffer(found: List<DecoderFacts>): List<DecoderFacts> =
    VideoCodec.entries.mapNotNull { codec ->
        found
            .filter {
                val isEligible = it.codec == codec && it.hardware && it.maxFps > 0 && !it.excluded
                isEligible && !isExcludedDecoder(it.name, securePlayback = false, tunneledRequired = false)
            }.maxWithOrNull(::compareDecoders)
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
    audioMaxChannels: Int = SOUND_CHANNELS,
    audioPreferredChannels: Int = audioMaxChannels,
): ViewerDto {
    val wide = widePanel(panel)
    val panelHdr10 = wide.hdr10
    val maxNits = wide.maxLuminanceNits.takeIf { panelHdr10 && it > 0 }
    return ViewerDto(
        port = port,
        salt = salt,
        video =
            decoders.map {
                ViewerVideoDto(
                    codec = it.codec.wire,
                    maxWidth = it.maxWidth,
                    maxHeight = it.maxHeight,
                    maxFps = it.maxFps,
                    hdr10 = panelHdr10 && it.hdr10,
                    chroma =
                        if (it.chroma444) {
                            listOf(StreamChromaPreference.YUV_420.wire, StreamChromaPreference.YUV_444.wire)
                        } else {
                            listOf(StreamChromaPreference.YUV_420.wire)
                        },
                )
            },
        display = ViewerDisplayDto(wide.width, wide.height, wide.refreshHz, hdr10 = panelHdr10, maxLuminanceNits = maxNits),
        audio =
            ViewerAudioDto(
                codecs = listOf(SOUND_CODEC),
                maxChannels = audioMaxChannels,
                preferredChannels = audioPreferredChannels,
            ),
        aead = ciphersToOffer(hasHardwareAes).map(MediaCipher::wire),
        link = link.wire,
        cursor = true,
        liveCodecSwitch = false,
        liveAudioSwitch = true,
    )
}
