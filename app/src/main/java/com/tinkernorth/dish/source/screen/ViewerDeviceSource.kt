// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import com.tinkernorth.dish.core.model.DecoderFacts
import com.tinkernorth.dish.core.model.PanelFacts
import com.tinkernorth.dish.core.model.ProbedDisplayMode
import com.tinkernorth.dish.core.model.SOUND_CHANNELS
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_51
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_71
import com.tinkernorth.dish.core.model.VideoBounds
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerLink
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** Reads the viewer facts off this device: its panel, its video decoders and its active link. */
@Singleton
class ViewerDeviceSource
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        // The decoders do not change while a process lives; the panel's own numbers do, on a foldable,
        // external HDMI/USB-C display, DeX session, or TV whose output mode moved.
        private val videoDecoders: List<Pair<MediaCodecInfo, VideoCodec>> by lazy(::findVideoDecoders)
        private val displayManager: DisplayManager? by lazy {
            context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        }
        private val audioManager: AudioManager? by lazy {
            context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }
        private val _panelState = MutableStateFlow(probePanel(display = null))
        val panelState: StateFlow<PanelFacts> = _panelState.asStateFlow()

        private val _audioOutputState = MutableStateFlow(probeAudioOutput())
        val audioOutputState: StateFlow<AudioOutputDeviceFacts> = _audioOutputState.asStateFlow()

        @Volatile private var preferredDisplayId: Int = Display.DEFAULT_DISPLAY
        private val displayListener = PanelDisplayListener(::onDisplayTopologyChanged)
        private val audioDeviceCallback = AudioOutputDeviceCallback(::onAudioTopologyChanged)

        init {
            registerDisplayListener()
            registerAudioDeviceCallback()
        }

        private fun registerDisplayListener() {
            val dm = displayManager ?: return
            try {
                val looper = Looper.getMainLooper()
                dm.registerDisplayListener(displayListener, looper?.let(::Handler))
            } catch (_: RuntimeException) {
                // Unit-test contexts without an Android Looper skip listener registration.
            }
        }

        private fun registerAudioDeviceCallback() {
            val am = audioManager ?: return
            try {
                val looper = Looper.getMainLooper()
                am.registerAudioDeviceCallback(audioDeviceCallback, looper?.let(::Handler))
            } catch (_: RuntimeException) {
                // Unit-test contexts without an Android Looper skip listener registration.
            }
        }

        private fun onAudioTopologyChanged() {
            _audioOutputState.value = probeAudioOutput()
        }

        private fun onDisplayTopologyChanged() {
            val dm = displayManager
            val target = dm?.getDisplay(preferredDisplayId) ?: dm?.getDisplay(Display.DEFAULT_DISPLAY)
            _panelState.value = probePanel(target)
        }

        /** Updates the active Activity display (e.g. external HDMI, DeX, or unfolded screen) and re-probes. */
        fun observeDisplay(display: Display?) {
            if (display != null) {
                preferredDisplayId = display.displayId
            }
            _panelState.value = probePanel(display)
        }

        fun panel(display: Display? = null): PanelFacts {
            val probed = probePanel(display)
            if (display == null || display.displayId == preferredDisplayId) {
                _panelState.value = probed
            }
            return probed
        }

        private fun probePanel(display: Display?): PanelFacts {
            val dm = displayManager
            val resolved =
                display
                    ?: dm?.getDisplay(preferredDisplayId)
                    ?: dm?.getDisplay(Display.DEFAULT_DISPLAY)
                    ?: dm?.displays?.firstOrNull()
            if (resolved == null) {
                val metrics = context.resources.displayMetrics
                return fallbackPanel(metrics.widthPixels, metrics.heightPixels)
            }
            val hdrCaps = runCatching { resolved.hdrCapabilities }.getOrNull()
            val displayHdrFormats = panelHdrFormatsOf(Build.VERSION.SDK_INT, legacySupportedHdrTypes(hdrCaps))
            val isHdrDisplay = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && runCatching { resolved.isHdr }.getOrDefault(false)
            val allModes =
                runCatching { resolved.supportedModes }
                    .getOrNull()
                    .orEmpty()
                    .map { toProbedMode(it, hdrCaps) }
            val fallback = runCatching { resolved.mode }.getOrNull()?.let { toProbedMode(it, hdrCaps) }
            return bestDisplayPanelOf(
                modes = allModes,
                fallbackMode = fallback,
                displayHdrFormats = displayHdrFormats,
                isHdrDisplay = isHdrDisplay,
                desiredMaxLuminance = hdrCaps?.desiredMaxLuminance ?: 0f,
                sdkInt = Build.VERSION.SDK_INT,
            )
        }

        private fun toProbedMode(
            mode: Display.Mode,
            hdrCaps: Display.HdrCapabilities?,
        ): ProbedDisplayMode {
            val modeTypes = supportedHdrTypesOf(mode, hdrCaps)
            return ProbedDisplayMode(
                modeId = mode.modeId,
                width = mode.physicalWidth,
                height = mode.physicalHeight,
                refreshHz = mode.refreshRate,
                hdrFormats = panelHdrFormatsOf(Build.VERSION.SDK_INT, modeTypes),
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
            val facts = probeAudioOutput()
            _audioOutputState.value = facts
            return facts.maxChannels
        }

        fun audioOutputFacts(): AudioOutputDeviceFacts {
            val facts = probeAudioOutput()
            _audioOutputState.value = facts
            return facts
        }

        private fun probeAudioOutput(): AudioOutputDeviceFacts {
            val audio = audioManager ?: return AudioOutputDeviceFacts(SOUND_CHANNELS, "Speakers", AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
            val activeOutputs =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val attrs =
                        AudioAttributes
                            .Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    runCatching { audio.getAudioDevicesForAttributes(attrs) }.getOrNull().orEmpty()
                } else {
                    emptyList()
                }
            val allOutputs = runCatching { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }.getOrNull().orEmpty()
            return probeAudioOutputFacts(
                activeDevices = activeOutputs.map(::toProbedAudioOutput),
                allOutputDevices = allOutputs.map(::toProbedAudioOutput),
                sdkInt = Build.VERSION.SDK_INT,
            )
        }

        private fun toProbedAudioOutput(info: AudioDeviceInfo): ProbedAudioOutput =
            ProbedAudioOutput(
                type = info.type,
                channelCounts = info.channelCounts,
                productName = info.productName?.toString().orEmpty(),
            )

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
                // Android MediaCodec Surface/GL output renders 4:2:0 (NV12/P010), never 4:4:4.
                chroma444 = false,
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

        private fun legacySupportedHdrTypes(hdrCaps: Display.HdrCapabilities?): IntArray {
            if (hdrCaps == null) return IntArray(0)
            return runCatching {
                Display.HdrCapabilities::class.java
                    .getMethod("getSupportedHdrTypes")
                    .invoke(hdrCaps) as? IntArray
            }.getOrNull() ?: IntArray(0)
        }
    }

private class PanelDisplayListener(
    private val onChanged: () -> Unit,
) : DisplayManager.DisplayListener {
    override fun onDisplayAdded(displayId: Int) = onChanged()

    override fun onDisplayRemoved(displayId: Int) = onChanged()

    override fun onDisplayChanged(displayId: Int) = onChanged()
}

private class AudioOutputDeviceCallback(
    private val onChanged: () -> Unit,
) : AudioDeviceCallback() {
    override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = onChanged()

    override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = onChanged()
}

/** Pure audio output device descriptor used for reactive `Auto · 7.1 on HDMI eARC` probing (AUD-6). */
data class ProbedAudioOutput(
    val type: Int,
    val channelCounts: IntArray,
    val productName: String = "",
)

/** Current active audio output route facts exposed by [ViewerDeviceSource.audioOutputState]. */
data class AudioOutputDeviceFacts(
    val maxChannels: Int,
    val outputLabel: String,
    val deviceType: Int,
)

internal fun probeAudioOutputFacts(
    activeDevices: List<ProbedAudioOutput>,
    allOutputDevices: List<ProbedAudioOutput>,
    sdkInt: Int,
): AudioOutputDeviceFacts {
    val candidates = if (activeDevices.isNotEmpty()) activeDevices else allOutputDevices
    var bestCh = SOUND_CHANNELS
    var primary = candidates.firstOrNull()
    for (device in candidates) {
        if (!isSurroundCapableOutput(device.type, sdkInt)) continue
        val deviceMax = maxChannelCountInCounts(device.channelCounts)
        if (deviceMax >= bestCh) {
            bestCh = deviceMax
            primary = device
        }
    }
    val clamped = clampAudioChannelsForApi(sdkInt, bestCh)
    val chosenType = primary?.type ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    return AudioOutputDeviceFacts(
        maxChannels = clamped,
        outputLabel = audioOutputLabelFor(chosenType, sdkInt),
        deviceType = chosenType,
    )
}

private fun maxChannelCountInCounts(counts: IntArray): Int {
    var best = SOUND_CHANNELS
    for (count in counts) {
        if (count >= SOUND_CHANNELS_71) best = SOUND_CHANNELS_71
        if (count >= SOUND_CHANNELS_51 && best < SOUND_CHANNELS_51) best = SOUND_CHANNELS_51
    }
    return best
}

// The system promises neither the property nor that it holds a number.
internal fun burstFramesOf(property: String?): Int = property?.toIntOrNull()?.coerceAtLeast(0) ?: 0

// API 24-27 uses OpenSL ES stereo-only playout; surround requires AAudio (API 28+).
internal fun clampAudioChannelsForApi(
    sdkInt: Int,
    channels: Int,
): Int = if (sdkInt < Build.VERSION_CODES.P) SOUND_CHANNELS else channels

// AOSP AudioDeviceInfo constants introduced after minSdk 24, kept numeric so pure JVM
// tests can pass arbitrary sdkInt values without triggering Lint InlinedApi errors.
private const val AUDIO_DEVICE_TYPE_USB_HEADSET = 22 // AudioDeviceInfo.TYPE_USB_HEADSET (API 26)
private const val AUDIO_DEVICE_TYPE_BLE_HEADSET = 26 // AudioDeviceInfo.TYPE_BLE_HEADSET (API 31)
private const val AUDIO_DEVICE_TYPE_HDMI_EARC = 29 // AudioDeviceInfo.TYPE_HDMI_EARC (API 31)

internal fun isSurroundCapableOutput(
    deviceType: Int,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean =
    deviceType == AudioDeviceInfo.TYPE_HDMI ||
        deviceType == AudioDeviceInfo.TYPE_HDMI_ARC ||
        deviceType == AudioDeviceInfo.TYPE_LINE_DIGITAL ||
        (sdkInt >= Build.VERSION_CODES.S && deviceType == AUDIO_DEVICE_TYPE_HDMI_EARC) ||
        deviceType == AudioDeviceInfo.TYPE_USB_DEVICE ||
        (sdkInt >= Build.VERSION_CODES.O && deviceType == AUDIO_DEVICE_TYPE_USB_HEADSET)

internal fun audioOutputLabelFor(
    deviceType: Int,
    sdkInt: Int = Build.VERSION.SDK_INT,
): String =
    when {
        sdkInt >= Build.VERSION_CODES.S && deviceType == AUDIO_DEVICE_TYPE_HDMI_EARC -> "HDMI eARC"
        deviceType == AudioDeviceInfo.TYPE_HDMI_ARC -> "HDMI ARC"
        deviceType == AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        deviceType == AudioDeviceInfo.TYPE_LINE_DIGITAL -> "Optical"
        deviceType == AudioDeviceInfo.TYPE_USB_DEVICE ||
            (sdkInt >= Build.VERSION_CODES.O && deviceType == AUDIO_DEVICE_TYPE_USB_HEADSET) -> "USB audio"
        deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            (sdkInt >= Build.VERSION_CODES.S && deviceType == AUDIO_DEVICE_TYPE_BLE_HEADSET) -> "Bluetooth"
        deviceType == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || deviceType == AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Headphones"
        else -> "Speakers"
    }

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
