// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Parses the host -> client events carried in the DECRYPTED control-stream
 * plaintext (Wolf control-specs.adoc). The plaintext begins with the control
 * header `[ptype u16 LE][plen u16 LE]` followed by the event body. Every field
 * is little-endian.
 *
 * Unknown types decode to [MoonlightEvent.Unknown] and short/malformed buffers
 * to null, so a forged or truncated packet degrades gracefully instead of
 * throwing on the receive thread (contract §control stream: ignore unknown
 * types).
 */
sealed interface MoonlightEvent {
    /** RUMBLE_DATA 0x010b {unused u32, ctrl u16, low u16, high u16}. */
    data class Rumble(
        val controllerNumber: Int,
        val lowFrequency: Int,
        val highFrequency: Int,
    ) : MoonlightEvent

    /** RUMBLE_TRIGGERS 0x5500 {ctrl u16, left u16, right u16}. */
    data class RumbleTriggers(
        val controllerNumber: Int,
        val left: Int,
        val right: Int,
    ) : MoonlightEvent

    /** MOTION_EVENT 0x5501 {ctrl u16, rate u16, type u8}: start sending motion. */
    data class MotionRequest(
        val controllerNumber: Int,
        val reportRateHz: Int,
        val motionType: Int,
    ) : MoonlightEvent

    /** RGB_LED 0x5502 {ctrl u16, r u8, g u8, b u8}. */
    data class RgbLed(
        val controllerNumber: Int,
        val red: Int,
        val green: Int,
        val blue: Int,
    ) : MoonlightEvent

    /** DualSense Adaptive Triggers 0x5503 {ctrl u16, flags u8, left[11], right[11]}. */
    data class AdaptiveTriggers(
        val controllerNumber: Int,
        val eventFlags: Int,
        val leftEffect: ByteArray,
        val rightEffect: ByteArray,
    ) : MoonlightEvent {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AdaptiveTriggers) return false
            return controllerNumber == other.controllerNumber &&
                eventFlags == other.eventFlags &&
                leftEffect.contentEquals(other.leftEffect) &&
                rightEffect.contentEquals(other.rightEffect)
        }

        override fun hashCode(): Int {
            var h = controllerNumber * 31 + eventFlags
            h = 31 * h + leftEffect.contentHashCode()
            return 31 * h + rightEffect.contentHashCode()
        }
    }

    /** Player LEDs 0x5504 {ctrl u16, ledMask u8}. */
    data class PlayerLeds(
        val controllerNumber: Int,
        val ledMask: Int,
    ) : MoonlightEvent

    /** HDR Mode 0x010E {enabled u8, optional SS_HDR_METADATA (24B)}. */
    data class HdrMode(
        val enabled: Boolean,
        val maxDisplayLuminance: Int = 0,
        val minDisplayLuminance: Int = 0,
        val maxContentLightLevel: Int = 0,
        val maxFrameAverageLightLevel: Int = 0,
        // 25-byte CTA-861.3 Type 1 static metadata descriptor ([0x00, 24B SMPTE ST 2086 + MaxCLL/MaxFALL]).
        val hdrStaticInfo25: ByteArray? = null,
    ) : MoonlightEvent {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is HdrMode) return false
            return enabled == other.enabled &&
                maxDisplayLuminance == other.maxDisplayLuminance &&
                minDisplayLuminance == other.minDisplayLuminance &&
                maxContentLightLevel == other.maxContentLightLevel &&
                maxFrameAverageLightLevel == other.maxFrameAverageLightLevel &&
                hdrStaticInfo25.contentEquals(other.hdrStaticInfo25)
        }

        override fun hashCode(): Int {
            var h = enabled.hashCode()
            h = 31 * h + maxDisplayLuminance
            h = 31 * h + minDisplayLuminance
            h = 31 * h + maxContentLightLevel
            h = 31 * h + maxFrameAverageLightLevel
            return 31 * h + (hdrStaticInfo25?.contentHashCode() ?: 0)
        }
    }

    /**
     * TERMINATION 0x0100 {reason u32 BE}: the host is ending the session. Nothing
     * is recoverable after it; a new session has to be launched.
     */
    data class Termination(
        val reason: Int,
    ) : MoonlightEvent

    /** A recognized control type this path does not act on (e.g. PERIODIC_PING echo). */
    data class Unknown(
        val type: Int,
    ) : MoonlightEvent
}

private const val HEADER_LEN = 4

/**
 * Decode one control plaintext. Returns null when the buffer is too short to
 * even hold the header, or when a recognized type is present but its body is
 * truncated (a tampered length must not be trusted to index past the end).
 */
fun decodeMoonlightEvent(plaintext: ByteArray): MoonlightEvent? {
    if (plaintext.size < HEADER_LEN) return null
    val buf = ByteBuffer.wrap(plaintext).order(ByteOrder.LITTLE_ENDIAN)
    val type = buf.short.toInt() and 0xFFFF
    // plen is advisory; we validate against the real remaining bytes so a
    // lying length can never drive an over-read.
    buf.short
    return when (type) {
        EVENT_RUMBLE_DATA -> decodeRumble(buf)
        EVENT_RUMBLE_TRIGGERS -> decodeTriggers(buf)
        EVENT_MOTION -> decodeMotion(buf)
        EVENT_RGB_LED -> decodeLed(buf)
        EVENT_ADAPTIVE_TRIGGERS -> decodeAdaptiveTriggers(buf)
        EVENT_PLAYER_LEDS -> decodePlayerLeds(buf)
        EVENT_HDR_MODE -> decodeHdrMode(buf)
        CTRL_TERMINATION, CTRL_TERMINATION_LEGACY -> decodeTermination(buf)
        else -> MoonlightEvent.Unknown(type)
    }
}

private fun decodeRumble(buf: ByteBuffer): MoonlightEvent? {
    if (buf.remaining() < RUMBLE_BODY) return null
    buf.int // unused
    val ctrl = u16(buf)
    val low = u16(buf)
    val high = u16(buf)
    return MoonlightEvent.Rumble(ctrl, low, high)
}

private fun decodeTriggers(buf: ByteBuffer): MoonlightEvent? {
    if (buf.remaining() < TRIGGERS_BODY) return null
    val ctrl = u16(buf)
    val left = u16(buf)
    val right = u16(buf)
    return MoonlightEvent.RumbleTriggers(ctrl, left, right)
}

private fun decodeMotion(buf: ByteBuffer): MoonlightEvent? {
    if (buf.remaining() < MOTION_BODY) return null
    val ctrl = u16(buf)
    val rate = u16(buf)
    val motionType = buf.get().toInt() and 0xFF
    return MoonlightEvent.MotionRequest(ctrl, rate, motionType)
}

private fun decodeLed(buf: ByteBuffer): MoonlightEvent? {
    if (buf.remaining() < LED_BODY) return null
    val ctrl = u16(buf)
    val r = buf.get().toInt() and 0xFF
    val g = buf.get().toInt() and 0xFF
    val b = buf.get().toInt() and 0xFF
    return MoonlightEvent.RgbLed(ctrl, r, g, b)
}

private fun decodeAdaptiveTriggers(buf: ByteBuffer): MoonlightEvent? {
    if (buf.remaining() < ADAPTIVE_TRIGGERS_BODY) return null
    val ctrl = u16(buf)
    val flags = buf.get().toInt() and 0xFF
    val left = ByteArray(TRIGGER_EFFECT_BLOCK_BYTES)
    val right = ByteArray(TRIGGER_EFFECT_BLOCK_BYTES)
    buf.get(left)
    buf.get(right)
    return MoonlightEvent.AdaptiveTriggers(ctrl, flags, left, right)
}

private fun decodePlayerLeds(buf: ByteBuffer): MoonlightEvent? {
    if (buf.remaining() < PLAYER_LEDS_BODY) return null
    val ctrl = u16(buf)
    val mask = buf.get().toInt() and 0xFF
    return MoonlightEvent.PlayerLeds(ctrl, mask)
}

private fun decodeHdrMode(buf: ByteBuffer): MoonlightEvent? {
    if (buf.remaining() < HDR_MODE_MIN_BODY) return null
    val enabled = (buf.get().toInt() and 0xFF) != 0
    if (buf.remaining() < HDR_METADATA_BYTES) return MoonlightEvent.HdrMode(enabled = enabled)
    val startPos = buf.position()
    val staticInfo = ByteArray(HDR_STATIC_INFO_BYTES)
    staticInfo[0] = 0 // CTA-861.3 Type 1 static metadata descriptor ID
    buf.get(staticInfo, 1, HDR_METADATA_BYTES)
    buf.position(startPos + HDR_PRIMARIES_BYTES)
    val maxLum = u16(buf)
    val minLum = u16(buf)
    val maxCll = u16(buf)
    val maxFall = u16(buf)
    return MoonlightEvent.HdrMode(
        enabled = enabled,
        maxDisplayLuminance = maxLum,
        minDisplayLuminance = minLum,
        maxContentLightLevel = maxCll,
        maxFrameAverageLightLevel = maxFall,
        hdrStaticInfo25 = staticInfo,
    )
}

// The reason is the one big-endian field in this family (Wolf control.hpp).
private fun decodeTermination(buf: ByteBuffer): MoonlightEvent? {
    if (buf.remaining() < TERMINATION_BODY) return null
    return MoonlightEvent.Termination(buf.order(ByteOrder.BIG_ENDIAN).int)
}

private fun u16(buf: ByteBuffer): Int = buf.short.toInt() and 0xFFFF

private const val RUMBLE_BODY = 10
private const val TRIGGERS_BODY = 6
private const val MOTION_BODY = 5
private const val LED_BODY = 5
private const val TRIGGER_EFFECT_BLOCK_BYTES = 11
private const val ADAPTIVE_TRIGGERS_BODY = 2 + 1 + TRIGGER_EFFECT_BLOCK_BYTES * 2
private const val PLAYER_LEDS_BODY = 3
private const val HDR_MODE_MIN_BODY = 1
private const val HDR_PRIMARIES_BYTES = 16
private const val HDR_METADATA_BYTES = 24
private const val HDR_STATIC_INFO_BYTES = 25
private const val TERMINATION_BODY = 4
