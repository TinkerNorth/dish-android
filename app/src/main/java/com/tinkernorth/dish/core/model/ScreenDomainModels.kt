// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

enum class PanelHdrFormat {
    HDR10,
    HLG,
    DOLBY_VISION,
    HDR10_PLUS,
}

data class ProbedDisplayMode(
    val modeId: Int,
    val width: Int,
    val height: Int,
    val refreshHz: Float,
    val hdrFormats: Set<PanelHdrFormat> = emptySet(),
) {
    val pixelArea: Long get() = width.toLong() * height.toLong()
    val wideWidth: Int get() = maxOf(width, height)
    val wideHeight: Int get() = minOf(width, height)
    val supportsHdr10: Boolean get() = PanelHdrFormat.HDR10 in hdrFormats || PanelHdrFormat.HDR10_PLUS in hdrFormats
}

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

enum class ViewerPhase {
    // Open, and nothing has arrived yet.
    OPENING,
    STREAMING,

    // Nothing arrived for a second.
    STALLED,

    // Nothing arrived for five: only the PC's own state can say more.
    SILENT,

    // The PC ended the stream.
    ENDED,
}

/** The viewer's own counters, each read on its own: an instant's numbers, not a snapshot. */
data class ViewerNumbers(
    val framesShown: Long = 0,
    val framesLost: Long = 0,
    // Frames that parity or a repair made whole.
    val framesRepaired: Long = 0,
    // The latest round trip, and from the PC capturing a picture to it being shown; null until measured.
    val roundTripUs: Long? = null,
    val latencyUs: Long? = null,
    val bitsPerSecond: Long = 0,
    // Pictures shown in the last second.
    val shownPerSecond: Long = 0,
    // Additive Protocol 6 per-stage timings in microseconds (0 = unmeasured/legacy).
    val captureUs: Long = 0,
    val encodeUs: Long = 0,
    val hostQueueUs: Long = 0,
    val decodeUs: Long = 0,
    val renderUs: Long = 0,
    val clientPipelineUs: Long = 0,
    val jitterUs: Long = 0,
    // Packet loss in parts per million over the last second; null until measured.
    val lossPerMillion: Long? = null,
    // Lock-free local audio output health counters (48 kHz frames).
    val soundPlaying: Boolean = false,
    val soundChannels: Int = 0,
    val soundWaitingFrames: Int = 0,
    val soundWantedFrames: Int = 0,
    val soundBurstFrames: Int = 0,
    val soundTimesDry: Int = 0,
)

data class ViewerStatus(
    val phase: ViewerPhase,
    // Set once the PC ended the stream.
    val endReason: EndReason? = null,
    // The PC is showing a screen that cannot be captured: a lock screen or a secure desktop.
    val hostHidesItsScreen: Boolean = false,
    val decoderName: String? = null,
    // No way of starting the decoder showed a picture: this stream will show none.
    val decoderSpent: Boolean = false,
    // The decoder is slower than the stream, and the PC sends fewer pictures for it.
    val isBehind: Boolean = false,
    val numbers: ViewerNumbers = ViewerNumbers(),
    // True when the most recent completed video frame carried VIDEO_FLAG_HDR10.
    val hdr10Active: Boolean = false,
    // Live decoded output dimensions reported by MediaCodec onFormat (0 until reported).
    val outputWidth: Int = 0,
    val outputHeight: Int = 0,
)

/** What this device is viewing of a PC. */
data class Viewing(
    val streamId: Long,
    // Null for a stream that carries only sound.
    val picture: StreamVideo?,
    val sound: Boolean,
    val phase: ViewerPhase = ViewerPhase.OPENING,
    val hostHidesItsScreen: Boolean = false,
)

/** One PC's screen as the interface sees it. */
data class PcScreen(
    val grant: ScreenGrant,
    // As last read; null before the first read and without the grant.
    val state: ScreenState? = null,
    val viewing: Viewing? = null,
    // How the last viewing ended when this device did not end it itself, for as long as the PC says so
    // and the person has not read it.
    val ended: EndedViewing? = null,
)

/** What became of one thing a person asked of a PC's screen. */
enum class ScreenResult {
    DONE,
    NOT_GRANTED,
    UNKNOWN_APP,
    UNKNOWN_TARGET,
    UNREACHABLE,
    REFUSED,

    // This device has no hardware decoder for either codec, so no picture can land here.
    NO_DECODER,

    // The PC can make no picture or sound that this device can play.
    NOTHING_PLAYABLE,

    // The viewer's socket could not be bound, or its stream could not be opened.
    NO_VIEWER,

    // Protocol v8: host virtual display cap reached (409 VIRTUAL_DISPLAY_LIMIT_REACHED).
    VIRTUAL_DISPLAY_LIMIT_REACHED,

    // Protocol v8: another viewer raced to start a stream (409 SESSION_STARTED_BY_OTHER).
    SESSION_STARTED_BY_OTHER,

    // Protocol v8: virtual display driver is outdated (503 VIRTUAL_DISPLAY_DRIVER_OUTDATED).
    VIRTUAL_DISPLAY_DRIVER_OUTDATED,

    // Protocol v8: non-admin requested takeover (403 TAKEOVER_REQUIRES_ADMIN).
    TAKEOVER_REQUIRES_ADMIN,

    // Protocol v8: admin-only action rejected (403 FORBIDDEN).
    FORBIDDEN,

    // Protocol v8: host encoder / virtual display driver capacity exhausted (503).
    ENCODER_CAPACITY_EXHAUSTED,
}
