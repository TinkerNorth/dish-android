// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.os.Build
import com.tinkernorth.dish.core.model.DecoderFacts
import com.tinkernorth.dish.core.model.PanelFacts
import com.tinkernorth.dish.core.model.SOUND_CHANNELS
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_71
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.ViewerDto
import com.tinkernorth.dish.core.model.ViewerLink
import com.tinkernorth.dish.source.connection.SatellitePeer

/** Narrow device-facts port consumed by [ScreenOfferBuilder] for pure JVM unit testing. */
internal interface ViewerDeviceFactsPort {
    fun panel(): PanelFacts

    fun decoders(panel: PanelFacts): List<DecoderFacts>

    fun link(): ViewerLink

    fun soundBurstFrames(): Int

    fun audioMaxChannels(): Int
}

internal class ViewerDeviceSourceFactsAdapter(
    private val source: ViewerDeviceSource,
) : ViewerDeviceFactsPort {
    override fun panel(): PanelFacts = source.panel()

    override fun decoders(panel: PanelFacts): List<DecoderFacts> = source.decoders(panel)

    override fun link(): ViewerLink = source.link()

    override fun soundBurstFrames(): Int = source.soundBurstFrames()

    override fun audioMaxChannels(): Int = source.audioMaxChannels()
}

/**
 * Pure descriptor and viewer-offer builder extracted from [PcScreenLinks] so decoder filtering,
 * adaptive ceilings, HDR10 negotiation, and audio channel caps are unit-tested directly on JVM.
 */
internal class ScreenOfferBuilder(
    private val device: ViewerDeviceFactsPort,
    private val hasHardwareAes: () -> Boolean,
    private val peerFor: (String) -> SatellitePeer?,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) {
    constructor(
        device: ViewerDeviceSource,
        hasHardwareAes: () -> Boolean,
        peerFor: (String) -> SatellitePeer?,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ) : this(ViewerDeviceSourceFactsAdapter(device), hasHardwareAes, peerFor, sdkInt)

    /** Builds the viewer descriptor without codecs whose decoder already failed to show a picture. */
    fun describe(held: HeldViewer): ViewerDto? {
        val salt = held.viewer.saltForThePc() ?: return null
        val panel = device.panel()
        val decoders = device.decoders(panel).filterNot { it.codec in held.spent }
        val maxAudioCaps = if (sdkInt >= Build.VERSION_CODES.P) SOUND_CHANNELS_71 else SOUND_CHANNELS
        return viewerDescriptor(
            port = held.viewer.port,
            salt = salt,
            panel = panel,
            decoders = decoders,
            link = device.link(),
            hasHardwareAes = hasHardwareAes(),
            audioMaxChannels = maxAudioCaps,
            audioPreferredChannels = device.audioMaxChannels(),
        )
    }

    /** Builds the native [ViewerOffer] for [stream], or null if the peer is gone or codec unsupported. */
    fun offerFor(
        id: String,
        stream: ScreenStream,
    ): ViewerOffer? {
        val peer = peerFor(id) ?: return null
        val codec = stream.video?.codec
        val panel = device.panel()
        val decoder = device.decoders(panel).firstOrNull { it.codec == codec }
        if (codec != null && decoder == null) return null
        val allowHdr10 = panel.hdr10 && decoder?.hdr10 == true
        val adaptiveMaxWidth =
            if (decoder != null) minOf(decoder.maxWidth, maxOf(ADAPTIVE_CEILING_WIDTH, panel.width)) else 0
        val adaptiveMaxHeight =
            if (decoder != null) minOf(decoder.maxHeight, maxOf(ADAPTIVE_CEILING_HEIGHT, panel.height)) else 0
        return ViewerOffer(
            hostIp = peer.server.ip,
            pairingKey = peer.pairingKey,
            stream = stream,
            decoderName = decoder?.name.orEmpty(),
            soundBurstFrames = device.soundBurstFrames(),
            allowHdr10 = allowHdr10,
            maxDecoderWidth = adaptiveMaxWidth,
            maxDecoderHeight = adaptiveMaxHeight,
        )
    }

    private companion object {
        const val ADAPTIVE_CEILING_WIDTH = 3840
        const val ADAPTIVE_CEILING_HEIGHT = 2160
    }
}
