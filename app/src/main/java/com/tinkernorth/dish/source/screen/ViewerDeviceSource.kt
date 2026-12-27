// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.view.Display
import com.tinkernorth.dish.core.model.SOUND_CHANNELS
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_51
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_71
import com.tinkernorth.dish.core.model.VideoCodec
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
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
            val display = displays.getDisplay(Display.DEFAULT_DISPLAY) ?: displays.displays.firstOrNull()
            if (display == null) {
                val metrics = context.resources.displayMetrics
                return fallbackPanel(metrics.widthPixels, metrics.heightPixels)
            }
            val mode = display.mode
            // A panel that idles at a lower rate still shows a picture at its best one.
            val rate =
                display.supportedModes
                    .filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }
                    .maxOfOrNull { it.refreshRate } ?: mode.refreshRate
            val hdrCaps = runCatching { display.hdrCapabilities }.getOrNull()
            val hdrTypes = supportedHdrTypesOf(mode, hdrCaps)
            val hdr10 = panelSupportsHdr10(Build.VERSION.SDK_INT, hdrTypes)
            val maxLuminanceNits = maxLuminanceNitsOf(hdr10, hdrCaps?.desiredMaxLuminance ?: 0f)
            return PanelFacts(
                width = mode.physicalWidth,
                height = mode.physicalHeight,
                refreshHz = rate.roundToInt(),
                hdr10 = hdr10,
                maxLuminanceNits = maxLuminanceNits,
            )
        }

        fun decoders(panel: PanelFacts): List<DecoderFacts> {
            val wide = widePanel(panel)
            return decodersToOffer(videoDecoders.mapNotNull { (info, codec) -> factsOf(info, codec, wide) })
        }

        fun link(): ViewerLink {
            val network = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return ViewerLink.WIFI
            val active = runCatching { network.activeNetwork?.let(network::getNetworkCapabilities) }.getOrNull() ?: return ViewerLink.WIFI
            return viewerLinkOf(
                ethernet = active.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                usb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && active.hasTransport(NetworkCapabilities.TRANSPORT_USB),
            )
        }

        fun soundBurstFrames(): Int {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            return burstFramesOf(audio.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER))
        }

        fun audioMaxChannels(): Int {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return SOUND_CHANNELS
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return SOUND_CHANNELS
            val outputs = runCatching { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
            var best = SOUND_CHANNELS
            for (device in outputs) {
                if (!isSurroundCapableOutput(device.type)) continue
                best = maxOf(best, maxChannelCountIn(device.channelCounts))
            }
            return clampAudioChannelsForApi(Build.VERSION.SDK_INT, best)
        }

        private fun maxChannelCountIn(counts: IntArray): Int {
            var best = SOUND_CHANNELS
            for (count in counts) {
                if (count >= SOUND_CHANNELS_71) best = SOUND_CHANNELS_71
                if (count >= SOUND_CHANNELS_51 && best < SOUND_CHANNELS_51) best = SOUND_CHANNELS_51
            }
            return best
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
            val capabilities = runCatching { info.getCapabilitiesForType(codec.mime) }.getOrNull() ?: return null
            val video = capabilities.videoCapabilities ?: return null
            val securePlayback =
                capabilities.isFeatureRequired(MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback)
            val tunneledRequired =
                capabilities.isFeatureRequired(MediaCodecInfo.CodecCapabilities.FEATURE_TunneledPlayback)
            val excluded = isExcludedDecoder(info.name, securePlayback, tunneledRequired)
            val lowLatency =
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    capabilities.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
            val alias = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isAlias
            val bounds =
                VideoBounds(
                    maxWidth = video.supportedWidths.upper,
                    maxHeight = video.supportedHeights.upper,
                    widthAlignment = video.widthAlignment,
                    heightAlignment = video.heightAlignment,
                )
            val rate =
                supportedFrameRateFor(
                    bounds = bounds,
                    panel = panel,
                    isSizeSupported = video::isSizeSupported,
                    maxRateFor = { width, height ->
                        runCatching { video.getSupportedFrameRatesFor(width, height).upper.toInt() }.getOrDefault(0)
                    },
                )
            val profileLevels = capabilities.profileLevels.orEmpty()
            val profiles = IntArray(profileLevels.size) { index -> profileLevels[index].profile }
            val hdr10 = supportsHdr10Profile(codec.mime, profiles, Build.VERSION.SDK_INT)
            val chroma444 = supportsYuv444Profile(codec.mime, profiles, Build.VERSION.SDK_INT)
            return DecoderFacts(
                name = info.name,
                codec = codec,
                hardware = isHardware(info),
                maxWidth = bounds.maxWidth,
                maxHeight = bounds.maxHeight,
                maxFps = rate,
                lowLatency = lowLatency,
                alias = alias,
                excluded = excluded,
                hdr10 = hdr10,
                chroma444 = chroma444,
            )
        }

        private fun isHardware(info: MediaCodecInfo): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.isHardwareAccelerated else !namesASoftwareCodec(info.name)

        private fun supportedHdrTypesOf(
            mode: Display.Mode,
            hdrCaps: Display.HdrCapabilities?,
        ): IntArray =
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> mode.supportedHdrTypes
                hdrCaps != null -> legacySupportedHdrTypes(hdrCaps)
                else -> IntArray(0)
            }

        private fun legacySupportedHdrTypes(hdrCaps: Display.HdrCapabilities): IntArray =
            runCatching {
                Display.HdrCapabilities::class.java
                    .getMethod("getSupportedHdrTypes")
                    .invoke(hdrCaps) as? IntArray
            }.getOrNull() ?: IntArray(0)
    }

// The system promises neither the property nor that it holds a number.
internal fun burstFramesOf(property: String?): Int = property?.toIntOrNull()?.coerceAtLeast(0) ?: 0

// API 24-27 uses OpenSL ES stereo-only playout; surround requires AAudio (API 28+).
internal fun clampAudioChannelsForApi(
    sdkInt: Int,
    channels: Int,
): Int = if (sdkInt < Build.VERSION_CODES.P) SOUND_CHANNELS else channels

private fun isSurroundCapableOutput(deviceType: Int): Boolean =
    deviceType == AudioDeviceInfo.TYPE_HDMI ||
        deviceType == AudioDeviceInfo.TYPE_HDMI_ARC ||
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && deviceType == AudioDeviceInfo.TYPE_HDMI_EARC) ||
        deviceType == AudioDeviceInfo.TYPE_USB_DEVICE ||
        deviceType == AudioDeviceInfo.TYPE_USB_HEADSET

internal fun fallbackPanel(
    width: Int,
    height: Int,
): PanelFacts =
    if (width > 0 && height > 0) {
        PanelFacts(width, height, FALLBACK_PANEL_HZ)
    } else {
        PanelFacts(FALLBACK_PANEL_WIDTH, FALLBACK_PANEL_HEIGHT, FALLBACK_PANEL_HZ)
    }

// Android 9 and earlier have no flag for it: software decoders live under AOSP and vendor prefixes.
internal fun namesASoftwareCodec(name: String): Boolean {
    val lower = name.lowercase(Locale.ROOT)
    val isKnownPrefix =
        lower.startsWith("omx.google.") ||
            lower.startsWith("c2.android.") ||
            lower.startsWith("omx.ffmpeg.") ||
            lower.startsWith("omx.ittiam.") ||
            lower.startsWith("omx.sprd.soft.") ||
            lower.startsWith("omx.rk.soft.")
    val isQcomSw =
        lower.startsWith("omx.qcom.video.decoder.") &&
            lower.removePrefix("omx.qcom.video.decoder.").contains("sw")
    val isSamsungSw = lower.startsWith("omx.sec.") && lower.endsWith(".sw.dec")
    return isKnownPrefix || isQcomSw || isSamsungSw
}
