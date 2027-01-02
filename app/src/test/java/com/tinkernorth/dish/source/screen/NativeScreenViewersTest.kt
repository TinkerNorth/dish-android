// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.StreamHdrProfile
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerNumbers
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerStatus
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class NativeScreenViewersTest {
    private val reading =
        longArrayOf(
            1,
            0,
            0,
            1,
            500,
            7,
            40,
            2_100,
            23_000,
            18_000_000,
            0,
            0,
            59,
            620,
            1_150,
            180,
            1_820,
            140,
            2_400,
            310,
            0,
            1,
            3840,
            2160,
        )

    @Test
    fun `every number lands where the interface reads it`() {
        assertEquals(
            ViewerStatus(
                phase = ViewerPhase.STREAMING,
                decoderName = "c2.maker.avc",
                hdr10Active = true,
                outputWidth = 3840,
                outputHeight = 2160,
                numbers =
                    ViewerNumbers(
                        framesShown = 500,
                        framesLost = 7,
                        framesRepaired = 40,
                        roundTripUs = 2_100,
                        latencyUs = 23_000,
                        bitsPerSecond = 18_000_000,
                        shownPerSecond = 59,
                        captureUs = 620,
                        encodeUs = 1_150,
                        hostQueueUs = 180,
                        decodeUs = 1_820,
                        renderUs = 140,
                        clientPipelineUs = 2_400,
                        jitterUs = 310,
                        lossPerMillion = 0,
                    ),
            ),
            viewerStatusOf(reading, "c2.maker.avc"),
        )
    }

    @Test
    fun `a decoder that is behind or spent says so`() {
        reading[11] = 1
        assertEquals(true, viewerStatusOf(reading, "").isBehind)
        assertEquals(false, viewerStatusOf(reading, "").decoderSpent)
        reading[10] = 1
        assertEquals(true, viewerStatusOf(reading, "").decoderSpent)
    }

    @Test
    fun `a time or loss not measured yet is null`() {
        reading[7] = -1
        reading[8] = -1
        reading[16] = 0
        reading[20] = -1
        val numbers = viewerStatusOf(reading, "").numbers
        assertNull(numbers.roundTripUs)
        assertNull(numbers.latencyUs)
        assertEquals(0L, numbers.decodeUs)
        assertNull(numbers.lossPerMillion)
    }

    @Test
    fun `the reason is read only once the stream has ended`() {
        reading[1] = 5
        assertNull(viewerStatusOf(reading, "").endReason)
        reading[0] = 4
        assertEquals(EndReason.TAKEN_OVER, viewerStatusOf(reading, "").endReason)
        reading[1] = 99
        assertEquals(EndReason.STOPPED, viewerStatusOf(reading, "").endReason)
    }

    @Test
    fun `a decoder that is not running has no name`() {
        reading[3] = 0
        assertNull(viewerStatusOf(reading, "c2.maker.avc").decoderName)
    }

    @Test
    fun `the phases and the slots are in the native side's order`() {
        val cpp = File("src/main/cpp")
        val phases = names(File(cpp, "screen_viewer.h").readText(), "enum class ViewerPhase : uint8_t {")
        assertEquals(ViewerPhase.entries.map { it.name }, phases.map(String::uppercase))
        val slots = names(File(cpp, "screen_jni.cpp").readText(), "enum ReadingSlot : uint8_t {")
        assertEquals(slots, constants("SLOT_"))
        val numbers = names(File(cpp, "screen_jni.cpp").readText(), "enum OpenSlot : uint8_t {")
        assertEquals(numbers, constants("OPEN_"))
    }

    @Test
    fun `a stream opens with its numbers including HDR10 flags and adaptive ceilings, and one of sound alone has no picture`() {
        val video = StreamVideo(VideoCodec.HEVC, 1920, 1080, 120, hdr = StreamHdrProfile.HDR10)
        val stream = ScreenStream(1, 9880, "", "", MediaCipher.AES_256_GCM, video, true, reportEveryFrames = 4, maxFrameBytes = 900)
        assertArrayEquals(
            intArrayOf(4, 900, 1, 1920, 1080, 120, 1, 192, 1, 1, 2, 3840, 2160),
            openingNumbersOf(stream, 192, allowHdr10 = true, maxDecoderWidth = 3840, maxDecoderHeight = 2160),
        )
        val sdrVideo = video.copy(hdr = StreamHdrProfile.SDR)
        assertArrayEquals(
            intArrayOf(4, 900, 1, 1920, 1080, 120, 1, 192, 0, 0, 2, 0, 0),
            openingNumbersOf(stream.copy(video = sdrVideo), 192, allowHdr10 = false),
        )
        val soundAlone = stream.copy(video = null, cipher = MediaCipher.CHACHA20_POLY1305)
        assertArrayEquals(intArrayOf(4, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 0), openingNumbersOf(soundAlone, 0, allowHdr10 = true))
    }

    private fun constants(prefix: String): List<String> =
        Class
            .forName("com.tinkernorth.dish.core.jni.ScreenNative", false, javaClass.classLoader)
            .declaredFields
            .map(java.lang.reflect.Field::getName)
            .filter { it.startsWith(prefix) }

    private fun names(
        source: String,
        opening: String,
    ): List<String> =
        source
            .substringAfter(opening)
            .substringBefore("}")
            .split(",")
            .map(String::trim)
            .filter(String::isNotEmpty)
}
