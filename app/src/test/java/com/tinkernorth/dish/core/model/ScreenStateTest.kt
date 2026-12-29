// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val SALT = "00112233445566778899aabbccddeeff"
private const val TAG = "1e79070dc43a730d"

class ScreenStateTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

    private fun read(body: String): ScreenState = screenStateOf(json.decodeFromString(ScreenStateDto.serializer(), body))

    private val offered =
        ScreenStreamDto(
            id = 2_915_131_307,
            port = 9880,
            salt = SALT,
            viewerTag = TAG,
            aead = "aes256gcm",
            video = StreamVideoDto("hevc", 1920, 1080, 60),
            audio = StreamAudioDto("opus", 2, 48_000, 5_000),
            maxFrameBytes = 4_194_304,
        )

    @Test
    fun `the whole state reads as the contract writes it, extra fields and all`() {
        val state =
            read(
                """
                {"epoch":4294967295,"future":{"x":[1]},
                 "apps":[{"id":"desktop","kind":"desktop","name":"Desktop","running":true},
                         {"id":"steamBigPicture","kind":"steamBigPicture","name":"Steam Big Picture","running":false},
                         {"id":"playnite","kind":"playnite","name":"Playnite","running":false},
                         {"id":"g1","kind":"gog","name":"GOG","running":false,"art":"x"}],
                 "app":{"id":"steamBigPicture","state":"starting"},
                 "video":{"on":"self"},"audio":{"on":"self","route":"picture"},
                 "stream":{"id":2915131307,"port":9880,"salt":"$SALT","viewerTag":"$TAG","aead":"aes256gcm",
                   "video":{"codec":"hevc","width":1920,"height":1080,"fps":60},
                   "audio":{"codec":"opus","channels":2,"sampleRate":48000,"frameUs":5000},
                   "reportEveryFrames":4,"maxFrameBytes":4194304},
                 "ended":null}
                """,
            )
        assertEquals(0xFFFF_FFFFL, state.epoch)
        assertEquals(
            listOf(ScreenAppKind.DESKTOP, ScreenAppKind.STEAM_BIG_PICTURE, ScreenAppKind.PLAYNITE, ScreenAppKind.OTHER),
            state.apps.map { it.kind },
        )
        assertEquals("GOG", state.apps.last().name)
        assertEquals(CurrentApp("steamBigPicture", starting = true), state.app)
        assertEquals(ScreenPlace.Here, state.video)
        assertEquals(ScreenSound(ScreenPlace.Here, SoundRoute.WITH_THE_PICTURE), state.audio)
        assertEquals(
            ScreenStream(
                id = 2_915_131_307,
                port = 9880,
                saltHex = SALT,
                viewerTag = TAG,
                cipher = MediaCipher.AES_256_GCM,
                video = StreamVideo(VideoCodec.HEVC, 1920, 1080, 60),
                hasSound = true,
                reportEveryFrames = 4,
                maxFrameBytes = 4_194_304,
            ),
            state.stream,
        )
        assertNull(state.ended)
    }

    @Test
    fun `an app says it is closing for as long as the PC waits for it, and nothing otherwise`() {
        val apps =
            read(
                """{"apps":[{"id":"playnite","kind":"playnite","name":"Playnite","running":true,"closing":true},
                            {"id":"desktop","kind":"desktop","name":"Desktop","running":true}]}""",
            ).apps
        assertEquals(listOf(true, false), apps.map { it.closing })
        assertEquals(listOf(true, true), apps.map { it.running })
    }

    @Test
    fun `every place reads, and one this version does not know is nowhere`() {
        val state = read("""{"video":{"on":"cast","target":"cast:8f3a","name":"Living room TV"},"audio":{"on":"other"}}""")
        assertEquals(ScreenPlace.Cast("cast:8f3a", "Living room TV", sentBySelf = false), state.video)
        assertEquals(ScreenPlace.AnotherDevice, state.audio.on)
        assertEquals(ScreenPlace.Nowhere, read("""{"video":{"on":"wall"}}""").video)
        assertEquals(ScreenPlace.Nowhere, read("{}").audio.on)
    }

    @Test
    fun `cast video records sentBy self and treats other, absent or unknown as other`() {
        val sentBySelf = read("""{"video":{"on":"cast","target":"cast:8f3a","name":"TV","sentBy":"self"}}""")
        assertEquals(ScreenPlace.Cast("cast:8f3a", "TV", sentBySelf = true), sentBySelf.video)
        val sentByOther = read("""{"video":{"on":"cast","target":"cast:8f3a","name":"TV","sentBy":"other"}}""")
        assertEquals(ScreenPlace.Cast("cast:8f3a", "TV", sentBySelf = false), sentByOther.video)
        val sentByUnknown = read("""{"video":{"on":"cast","target":"cast:8f3a","name":"TV","sentBy":"someone"}}""")
        assertEquals(ScreenPlace.Cast("cast:8f3a", "TV", sentBySelf = false), sentByUnknown.video)
    }

    @Test
    fun `every route of the sound reads, and one this version does not know is not guessed`() {
        fun routeOf(audio: String) = read("""{"audio":$audio}""").audio.route
        assertEquals(SoundRoute.WITH_THE_PICTURE, routeOf("""{"on":"cast","target":"cast:1","name":"TV","route":"picture"}"""))
        assertEquals(SoundRoute.ONE_DEVICE, routeOf("""{"on":"other","route":"device"}"""))
        assertEquals(SoundRoute.OFF, routeOf("""{"on":"none","route":"none"}"""))
        assertNull(routeOf("""{"on":"self","route":"room"}"""))
        assertNull(routeOf("""{"on":"self"}"""))
    }

    @Test
    fun `an ending says what ended, and one this version does not know is not guessed`() {
        fun whatOf(ended: String) = read("""{"ended":$ended}""").ended?.what
        assertEquals(EndedPart.PICTURE, whatOf("""{"reason":"takenOver","what":"picture","epoch":40}"""))
        assertEquals(EndedPart.SOUND, whatOf("""{"reason":"takenOver","what":"sound","epoch":40}"""))
        assertNull(whatOf("""{"reason":"takenOver","what":"smell","epoch":40}"""))
        assertNull(whatOf("""{"reason":"takenOver","epoch":40}"""))
    }

    @Test
    fun `every end reason reads in both forms, and an unknown one is a stop`() {
        for (reason in EndReason.entries) {
            assertEquals(reason, endReasonOf(reason.word))
            assertEquals(reason, endReasonOf(reason.wire))
        }
        assertEquals((1..14).toList(), EndReason.entries.map { it.wire })
        assertEquals(EndReason.STOPPED, endReasonOf("abducted"))
        assertEquals(EndReason.STOPPED, endReasonOf(99))
        assertEquals(13, endReasonOf("viewerFailed").wire)
        assertEquals(14, endReasonOf("adminStopped").wire)
        val ended = read("""{"ended":{"reason":"appExited","what":"picture","app":"playnite","epoch":40}}""").ended
        assertEquals(EndedViewing(EndReason.APP_EXITED, EndedPart.PICTURE, "playnite", 40), ended)
    }

    @Test
    fun `an offer the viewer could not open whole is no offer`() {
        assertNull(screenStreamOf(offered.copy(aead = "rot13")))
        assertNull(screenStreamOf(offered.copy(salt = SALT.dropLast(1))))
        assertNull(screenStreamOf(offered.copy(salt = SALT.dropLast(1) + "g")))
        assertNull(screenStreamOf(offered.copy(viewerTag = "")))
        assertNull(screenStreamOf(offered.copy(viewerTag = TAG + "0")))
        assertNull(screenStreamOf(offered.copy(viewerTag = TAG.dropLast(1) + "x")))
        assertEquals(TAG, screenStreamOf(offered.copy(viewerTag = TAG.uppercase()))?.viewerTag)
        assertNull(screenStreamOf(offered.copy(id = 0)))
        assertNull(screenStreamOf(offered.copy(id = 1L shl 32)))
        assertNull(screenStreamOf(offered.copy(port = 65_536)))
        assertNull(screenStreamOf(offered.copy(maxFrameBytes = 0)))
        assertNull(screenStreamOf(offered.copy(maxFrameBytes = MAX_FRAME_BYTES + 1)))
        assertNull(screenStreamOf(offered.copy(video = StreamVideoDto("vp9", 1920, 1080, 60))))
        assertEquals(VideoCodec.AV1, screenStreamOf(offered.copy(video = StreamVideoDto("av1", 1920, 1080, 60)))?.video?.codec)
        assertNull(screenStreamOf(offered.copy(video = StreamVideoDto("hevc", 0, 1080, 60))))
        assertEquals(MAX_FRAME_BYTES, screenStreamOf(offered.copy(maxFrameBytes = MAX_FRAME_BYTES))?.maxFrameBytes)
    }

    @Test
    fun `a sound this version cannot play leaves the picture`() {
        val stream = screenStreamOf(offered.copy(audio = StreamAudioDto("opus", 12, 48_000, 5_000), reportEveryFrames = 0))
        assertEquals(false, stream?.hasSound)
        assertEquals(1, stream?.reportEveryFrames)
        val surround51 = screenStreamOf(offered.copy(audio = StreamAudioDto("opus", 6, 48_000, 5_000)))
        assertEquals(true, surround51?.hasSound)
        assertEquals(6, surround51?.audioChannels)
        assertEquals(false, screenStreamOf(offered.copy(audio = null))?.hasSound)
        assertNull(screenStreamOf(offered.copy(video = null))?.video)
    }

    @Test
    fun `cast devices read, and one without an id is left out`() {
        val body =
            """{"searching":true,"targets":[{"id":"cast:8f3a","kind":"cast","name":"TV","model":"Chromecast"},{"name":"Ghost"}]}"""
        assertEquals(
            CastTargets(searching = true, targets = listOf(CastTarget("cast:8f3a", "TV", "Chromecast"))),
            castTargetsOf(json.decodeFromString(CastTargetsDto.serializer(), body)),
        )
    }

    @Test
    fun `additive D-95 stream descriptor and telemetry fields parse cleanly`() {
        val state =
            read(
                """
                {"epoch":41,"video":{"on":"self"},"audio":{"on":"self","route":"picture"},
                 "stream":{"id":2915131307,"port":9880,"salt":"$SALT","viewerTag":"$TAG","aead":"aes256gcm",
                   "video":{"codec":"hevc","width":2560,"height":1440,"fps":120,
                     "hdr":"hdr10","bitDepth":10,"colorSpace":"bt2020pq",
                     "displayMode":"virtual_driver_encode","virtualRefreshHz":240,"cursorChannel":true},
                   "audio":{"codec":"opus","channels":2,"sampleRate":48000,"frameUs":5000,
                     "soundStrategy":"virtual_sink"},
                   "reportEveryFrames":1,"maxFrameBytes":4194304,
                   "telemetry":{"captureUs":620,"encodeUs":1150,"hostQueueUs":180,"networkRttUs":480,
                     "clientDecodeUs":1820,"clientPipelineUs":2400,"fps":120,"bitrateBps":42500000,
                     "targetBitrateBps":45000000,"lossPerMillion":0,"codec":"hevc","hdr":"hdr10",
                     "displayMode":"virtual_driver_encode","strategyActive":"virtual_driver_encode",
                     "soundStrategyActive":"virtual_sink","encoderName":"RTX 4090 (NVENC)",
                     "softwareEncoder":false}}}
                """,
            )
        val stream = state.stream!!
        assertEquals(
            StreamVideo(
                codec = VideoCodec.HEVC,
                width = 2560,
                height = 1440,
                fps = 120,
                hdr = StreamHdrProfile.HDR10,
                bitDepth = 10,
                colorSpace = "bt2020pq",
                displayMode = HostDisplayStrategy.VIRTUAL_DRIVER_ENCODE,
                virtualRefreshHz = 240,
                cursorChannel = true,
            ),
            stream.video,
        )
        assertEquals(true, stream.video?.isHdr10)
        assertEquals(HostSoundStrategy.VIRTUAL_SINK, stream.soundStrategy)
        assertEquals(620L, stream.telemetry?.captureUs)
        assertEquals(1150L, stream.telemetry?.encodeUs)
        assertEquals(180L, stream.telemetry?.hostQueueUs)
        assertEquals(42_500_000L, stream.telemetry?.bitrateBps)
        assertEquals("RTX 4090 (NVENC)", stream.telemetry?.encoderName)
        assertEquals(false, stream.telemetry?.softwareEncoder)
    }

    @Test
    fun `unknown future D-95 stream strategy and HDR enums degrade leniently`() {
        val future =
            read(
                """
                {"epoch":42,"stream":{"id":7,"port":9880,"salt":"$SALT","viewerTag":"$TAG","aead":"aes256gcm",
                   "video":{"codec":"hevc","width":1920,"height":1080,"fps":60,
                     "hdr":"dolby_vision","displayMode":"hologram"},
                   "audio":{"codec":"opus","channels":2,"sampleRate":48000,"frameUs":5000,
                     "soundStrategy":"spatial_unknown"},
                   "maxFrameBytes":1000000}}
                """,
            ).stream!!
        assertNull(future.video?.hdr)
        assertEquals(false, future.video?.isHdr10)
        assertNull(future.video?.displayMode)
        assertNull(future.soundStrategy)
        assertNull(future.telemetry)
    }
}
