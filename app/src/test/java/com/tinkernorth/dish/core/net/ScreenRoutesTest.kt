// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenWriteDto
import com.tinkernorth.dish.core.model.ViewerAudioDto
import com.tinkernorth.dish.core.model.ViewerDisplayDto
import com.tinkernorth.dish.core.model.ViewerDto
import com.tinkernorth.dish.core.model.ViewerSalt
import com.tinkernorth.dish.core.model.ViewerVideoDto
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenRoutesTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun answer(
        status: Int,
        body: String,
    ) = screenStateAnswer(json, HttpReply(status, body, null))

    @Test
    fun `a write goes out as POST with only the fields the person changed`() {
        assertEquals("POST", ScreenRoute.Write.method)
        val viewer =
            ViewerDto(
                port = 50_734,
                salt = ViewerSalt("0a".repeat(16)),
                video = listOf(ViewerVideoDto("hevc", 3840, 2160, 120)),
                display = ViewerDisplayDto(2400, 1080, 120),
                audio = ViewerAudioDto(listOf("opus"), 2),
                aead = listOf("aes256gcm", "chacha20poly1305"),
                link = "wifi",
            )
        assertEquals(
            """{"app":"steamBigPicture","video":"self","keep":2915131307,"viewer":{"port":50734,""" +
                """"salt":"0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a",""" +
                """"video":[{"codec":"hevc","maxWidth":3840,"maxHeight":2160,"maxFps":120,"hdr10":false,"chroma":["420"]}],""" +
                """"display":{"width":2400,"height":1080,"refreshHz":120,"hdr10":false},"audio":{"codecs":["opus"],"maxChannels":2},""" +
                """"aead":["aes256gcm","chacha20poly1305"],"link":"wifi","liveCodecSwitch":false,"liveAudioSwitch":true}}""",
            screenWriteBody(ScreenWriteDto(app = "steamBigPicture", video = "self", keep = 2_915_131_307, viewer = viewer)),
        )
    }

    @Test
    fun `a write with HDR10 capabilities and cursor opt-in includes additive viewer fields`() {
        val viewer =
            ViewerDto(
                port = 50_734,
                salt = ViewerSalt("0b".repeat(16)),
                video =
                    listOf(
                        ViewerVideoDto("hevc", 3840, 2160, 120, hdr10 = true),
                        ViewerVideoDto("h264", 1920, 1080, 60, hdr10 = false),
                    ),
                display = ViewerDisplayDto(2560, 1440, 120, hdr10 = true, maxLuminanceNits = 1000),
                audio = ViewerAudioDto(listOf("opus"), 2),
                aead = listOf("aes256gcm", "chacha20poly1305"),
                link = "ethernet",
                cursor = true,
            )
        assertEquals(
            """{"video":"self","viewer":{"port":50734,"salt":"${"0b".repeat(16)}",""" +
                """"video":[{"codec":"hevc","maxWidth":3840,"maxHeight":2160,"maxFps":120,"hdr10":true,"chroma":["420"]},""" +
                """{"codec":"h264","maxWidth":1920,"maxHeight":1080,"maxFps":60,"hdr10":false,"chroma":["420"]}],""" +
                """"display":{"width":2560,"height":1440,"refreshHz":120,"hdr10":true,"maxLuminanceNits":1000},""" +
                """"audio":{"codecs":["opus"],"maxChannels":2},"aead":["aes256gcm","chacha20poly1305"],""" +
                """"link":"ethernet","cursor":true,"liveCodecSwitch":false,"liveAudioSwitch":true}}""",
            screenWriteBody(ScreenWriteDto(video = "self", viewer = viewer)),
        )
    }

    @Test
    fun `sparse writes leave untouched fields, stream and viewer out`() {
        assertEquals("""{"audio":"none"}""", screenWriteBody(ScreenWriteDto(audio = "none")))
        assertEquals("""{"video":"none"}""", screenWriteBody(ScreenWriteDto(video = "none")))
        assertEquals("""{"app":"playnite"}""", screenWriteBody(ScreenWriteDto(app = "playnite")))
        assertEquals("""{"audio":"none","keep":7}""", screenWriteBody(ScreenWriteDto(audio = "none", keep = 7)))
    }

    @Test
    fun `each refusal the contract names has its own answer`() {
        assertEquals(ScreenAnswer.NotGranted, answer(403, """{"error":"forbidden","code":"SCREEN_NOT_GRANTED"}"""))
        assertEquals(ScreenAnswer.UnknownApp, answer(404, """{"error":"unknownApp"}"""))
        assertEquals(ScreenAnswer.UnknownTarget, answer(404, """{"error":"unknownTarget"}"""))
        assertEquals(ScreenAnswer.NothingPlayable, answer(422, """{"error":"nothingPlayable"}"""))
    }

    @Test
    fun `everything else is told apart by its status`() {
        assertEquals(ScreenAnswer.Refused(403), answer(403, """{"error":"forbidden"}"""))
        assertEquals(ScreenAnswer.Refused(404), answer(404, "not found"))
        assertEquals(ScreenAnswer.Refused(422), answer(422, "{}"))
        assertEquals(ScreenAnswer.Refused(401), answer(401, """{"error":"unauthorized","code":"BAD_PROOF"}"""))
        assertEquals(ScreenAnswer.Refused(400), answer(400, """{"error":"unknownApp"}"""))
        assertEquals(ScreenAnswer.Refused(200), answer(200, "<html>"))
        assertEquals(ScreenAnswer.Unreachable, answer(0, """{"error":"request failed"}"""))
    }

    @Test
    fun `an answer that reads is the state`() {
        assertEquals(ScreenAnswer.Ok(ScreenState(epoch = 3)), answer(200, """{"epoch":3,"audio":{"route":"picture"}}"""))
    }
}
