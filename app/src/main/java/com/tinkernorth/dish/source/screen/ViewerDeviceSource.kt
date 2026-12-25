// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.view.Display
import com.tinkernorth.dish.core.model.VideoCodec
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/** Reads the viewer facts off this device: its panel, its video decoders and its active link. */
@Singleton
class ViewerDeviceSource
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        // The decoders do not change while a process lives; the panel's own numbers do, on a foldable
        // or a TV whose output mode moved, so only the list is kept.
        private val videoDecoders: List<Pair<MediaCodecInfo, VideoCodec>> by lazy(::findVideoDecoders)

        fun panel(): PanelFacts {
            val displays = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val display = displays.getDisplay(Display.DEFAULT_DISPLAY)
            val mode = display.mode
            // A panel that idles at a lower rate still shows a picture at its best one.
            val rate =
                display.supportedModes
                    .filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }
                    .maxOfOrNull { it.refreshRate } ?: mode.refreshRate
            return PanelFacts(mode.physicalWidth, mode.physicalHeight, rate.roundToInt())
        }

        fun decoders(panel: PanelFacts): List<DecoderFacts> {
            val wide = widePanel(panel)
            return decodersToOffer(videoDecoders.mapNotNull { (info, codec) -> factsOf(info, codec, wide) })
        }

        fun link(): ViewerLink {
            val network = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val active = network.activeNetwork?.let(network::getNetworkCapabilities) ?: return ViewerLink.WIFI
            return viewerLinkOf(
                ethernet = active.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                usb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && active.hasTransport(NetworkCapabilities.TRANSPORT_USB),
            )
        }

        fun soundBurstFrames(): Int {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            return burstFramesOf(audio.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER))
        }

        private fun findVideoDecoders(): List<Pair<MediaCodecInfo, VideoCodec>> =
            MediaCodecList(MediaCodecList.REGULAR_CODECS)
                .codecInfos
                .filterNot(MediaCodecInfo::isEncoder)
                .flatMap { info -> codecsOf(info).map { info to it } }

        private fun codecsOf(info: MediaCodecInfo): List<VideoCodec> =
            VideoCodec.entries.filter { codec -> info.supportedTypes.any { it.equals(codec.mime, ignoreCase = true) } }

        private fun factsOf(
            info: MediaCodecInfo,
            codec: VideoCodec,
            panel: PanelFacts,
        ): DecoderFacts? {
            val video = info.getCapabilitiesForType(codec.mime).videoCapabilities ?: return null
            val maxWidth = video.supportedWidths.upper
            val maxHeight = video.supportedHeights.upper
            val (width, height) = largestUsefulPicture(maxWidth, maxHeight, panel)
            val rate = runCatching { video.getSupportedFrameRatesFor(width, height).upper.toInt() }.getOrDefault(0)
            return DecoderFacts(info.name, codec, isHardware(info), maxWidth, maxHeight, rate)
        }

        private fun isHardware(info: MediaCodecInfo): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.isHardwareAccelerated else !namesASoftwareCodec(info.name)
    }

// The system promises neither the property nor that it holds a number.
internal fun burstFramesOf(property: String?): Int = property?.toIntOrNull()?.coerceAtLeast(0) ?: 0

// Android 9 and earlier have no flag for it: their own software codecs are the ones under these two
// names.
internal fun namesASoftwareCodec(name: String): Boolean {
    val lower = name.lowercase()
    return lower.startsWith("omx.google.") || lower.startsWith("c2.android.")
}
