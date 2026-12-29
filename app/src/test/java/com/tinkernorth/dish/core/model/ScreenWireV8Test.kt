// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.core.net.castOverlayBody
import com.tinkernorth.dish.core.net.castTargetsAnswer
import com.tinkernorth.dish.core.net.displaysCatalogAnswer
import com.tinkernorth.dish.core.net.mutationOkAnswer
import com.tinkernorth.dish.core.net.rosterPanicMuteBody
import com.tinkernorth.dish.core.net.screenStateAnswer
import com.tinkernorth.dish.core.net.sessionPutBody
import com.tinkernorth.dish.core.net.streamCreateAnswer
import com.tinkernorth.dish.core.net.streamCreateBody
import com.tinkernorth.dish.core.net.streamInputPolicyBody
import com.tinkernorth.dish.core.net.streamPatchBody
import com.tinkernorth.dish.source.screen.buildStreamPatchRequest
import com.tinkernorth.dish.source.screen.reconcileV8ScreenState
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenWireV8Test {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `parses live Satellite GET api-screen nested multiStream object`() {
        val answer = screenStateAnswer(json, HttpReply(200, LIVE_SATELLITE_V8_STATE_JSON, null), selfDeviceId = "dev-a")
        assertTrue(answer is ScreenAnswer.Ok)
        val state = (answer as ScreenAnswer.Ok).value
        assertTrue(state.multiStream?.supported == true)
        assertTrue(state.multiStream?.isAdmin == true)
        assertFalse(state.multiStream?.panicMuted == true)
        assertEquals(2, state.capacity?.activeStreams)
        assertEquals(4, state.capacity?.maxStreams)
        assertEquals(1, state.capacity?.activeVirtualDisplays)
        assertEquals(3, state.capacity?.maxVirtualDisplays)

        assertEquals(2, state.displays.size)
        assertEquals("LG OLED", state.displays[0].name)
        assertFalse(state.displays[0].virtual)
        assertTrue(state.displays[0].active)
        assertEquals("Virtual Display 1", state.displays[1].name)
        assertTrue(state.displays[1].virtual)
        assertFalse(state.displays[1].active)

        assertEquals(2, state.streams.size)
        assertEquals(101L, state.streams[0].id)
        assertEquals("primary", state.streams[0].displayId)
        assertEquals("LG OLED", state.streams[0].displayName)
        assertEquals("1440p 120fps", state.streams[0].videoSummary)
        assertTrue(state.streams[0].isSelf)
        assertFalse(state.streams[1].isSelf)

        assertEquals(2, state.roster.size)
        assertEquals(InputControlMode.INTERACTIVE, state.roster[0].inputMode)
        assertEquals(InputControlMode.GAMEPAD_ONLY, state.roster[1].inputMode)
        assertEquals("admin", state.roster[0].role)
        assertEquals("guest", state.roster[1].role)

        // RC-1: cover.available=false must not fabricate cover while hero.available=true is preserved.
        val game = state.apps.first { it.id == "game-1" }
        assertNull(game.art?.cover)
        assertTrue(game.hasHeroArt)
        assertEquals("h1", game.art?.hero?.etag)
    }

    @Test
    fun `parses live Satellite guest view without admin-only fields`() {
        val guestJson =
            """
            {
              "epoch": 7,
              "protocolVersion": 8,
              "multiStream": {
                "maxStreams": 16,
                "maxCastLanes": 4,
                "maxVirtualDisplays": 4,
                "activeVirtualDisplays": 0,
                "panicMutedGuests": true,
                "streams": [
                  {
                    "streamId": 5,
                    "transport": "native",
                    "state": "live",
                    "ownerRole": "guest",
                    "displaySourceId": "primary",
                    "displayKind": "physical",
                    "hasVideo": true,
                    "hasAudio": true,
                    "inputPolicy": "view_only"
                  }
                ],
                "displays": [
                  {"id": "primary", "kind": "physical", "label": "Display 1", "width": 1920, "height": 1080, "refreshHz": 60, "hdr10": false, "primary": true, "attachCount": 1}
                ]
              }
            }
            """.trimIndent()
        val state = (screenStateAnswer(json, HttpReply(200, guestJson, null)) as ScreenAnswer.Ok).value
        assertTrue(state.multiStream?.supported == true)
        assertFalse(state.multiStream?.isAdmin == true)
        assertTrue(state.multiStream?.panicMuted == true)
        assertEquals("Display 1", state.displays.single().name)
        assertEquals(InputControlMode.VIEW_ONLY, state.roster.single().inputMode)
    }

    @Test
    fun `parses live Satellite GET api-screen-displays response accurately`() {
        val raw =
            """
            {
              "epoch": 7,
              "maxVirtualDisplays": 3,
              "activeVirtualDisplays": 1,
              "virtualDisplayDriver": {
                "id": "vdd",
                "installed": true,
                "version": "1.2.0",
                "bundledVersion": "1.2.0",
                "versionState": "current",
                "inDriverEncode": false,
                "maxRefreshHz": 120
              },
              "displays": [
                {"id": "primary", "kind": "physical", "label": "Display 1", "width": 2560, "height": 1440, "refreshHz": 120, "hdr10": true, "primary": true, "attachCount": 1}
              ]
            }
            """.trimIndent()
        val answer = displaysCatalogAnswer(json, HttpReply(200, raw, null))
        assertTrue(answer is ScreenAnswer.Ok)
        val catalog = (answer as ScreenAnswer.Ok).value
        assertEquals(1, catalog.displays.size)
        assertEquals("Display 1", catalog.displays[0].name)
        assertTrue(catalog.displays[0].active)
        assertTrue(catalog.virtualDisplayDriver.available)
        assertEquals("vdd", catalog.virtualDisplayDriver.driverName)
        assertEquals(3, catalog.virtualDisplayDriver.maxVirtualDisplays)
        assertEquals(1, catalog.virtualDisplayDriver.activeVirtualDisplays)
        assertTrue(catalog.virtualDisplayDriver.canCreateVirtual)
    }

    @Test
    fun `parses live Satellite HTTP 201 POST api-screen-streams offer and reconciles with GET api-screen`() {
        val replyJson =
            """
            {
              "ok": true,
              "stream": {
                "streamId": 101,
                "transport": "native",
                "state": "live",
                "ownerRole": "admin",
                "deviceId": "dev-a",
                "deviceName": "Pixel 9",
                "displaySourceId": "primary",
                "displayKind": "physical",
                "hasVideo": true,
                "hasAudio": true,
                "inputPolicy": "interactive",
                "audioRoute": "with_stream",
                "soundStrategy": "virtual_sink",
                "audioChannels": 2,
                "video": {"codec": "hevc", "width": 2560, "height": 1440, "fps": 120, "hdr": "hdr10", "bitDepth": 10}
              },
              "port": 49152,
              "salt": "0123456789abcdef0123456789abcdef",
              "viewerTag": "0123456789abcdef"
            }
            """.trimIndent()
        val answer = streamCreateAnswer(json, HttpReply(201, replyJson, null))
        assertTrue(answer is ScreenAnswer.Ok)
        val offer = (answer as ScreenAnswer.Ok).value
        val viewer =
            ViewerDto(
                port = 50_000,
                salt = ViewerSalt("aa".repeat(16)),
                video = listOf(ViewerVideoDto("hevc", 2560, 1440, 120)),
                display = ViewerDisplayDto(2560, 1440, 120),
                audio = ViewerAudioDto(listOf("opus"), 2),
                aead = listOf("aes256gcm", "chacha20poly1305"),
                link = "ethernet",
            )
        val stream = offer.toScreenStream(viewer)
        assertNotNull(stream)
        assertEquals(101L, stream?.id)
        assertEquals(49152, stream?.port)
        assertEquals(MediaCipher.AES_256_GCM, stream?.cipher)
        assertEquals(1, stream?.reportEveryFrames)
        assertEquals(VideoCodec.HEVC, stream?.video?.codec)
        assertTrue(stream?.hasSound == true)

        // GET /api/screen has top-level stream=null for v8 streams; reconcile keeps the active offer & apps intact!
        val fetched = (screenStateAnswer(json, HttpReply(200, LIVE_SATELLITE_V8_STATE_JSON, null)) as ScreenAnswer.Ok).value
        assertNull(fetched.stream)
        val (merged, kept) = reconcileV8ScreenState(fetched, stream)
        assertEquals(stream, kept)
        assertEquals(stream, merged.stream)
        assertEquals(ScreenPlace.Here, merged.video)
        assertEquals(2, merged.apps.size)
        assertTrue(merged.roster.first { it.streamId == 101L }.isSelf)
    }

    @Test
    fun `parses compact ok true mutation replies cleanly`() {
        assertEquals(ScreenAnswer.Ok(Unit), mutationOkAnswer(json, HttpReply(200, """{"ok":true,"fastPath":1}""", null)))
        assertEquals(ScreenAnswer.Ok(Unit), mutationOkAnswer(json, HttpReply(200, """{"ok":true,"streamId":101}""", null)))
        assertEquals(ScreenAnswer.Ok(Unit), mutationOkAnswer(json, HttpReply(200, """{"ok":true,"panicMutedGuests":true}""", null)))
        assertEquals(ScreenAnswer.Refused(200), mutationOkAnswer(json, HttpReply(200, """{"ok":false}""", null)))
    }

    @Test
    fun `parses CastTarget hyphenated capabilityTier, nativeDish match, and castBlocked`() {
        val raw =
            """
            {
              "searching": false,
              "castBlocked": false,
              "targets": [
                {
                  "id": "cast:1",
                  "name": "Living Room TV",
                  "model": "Chromecast with Google TV",
                  "capabilityTier": "android-tv",
                  "nativeDish": {"deviceId": "tv-1", "name": "Living Room Dish TV", "online": true, "platform": "androidtv"}
                },
                {
                  "id": "cast:2",
                  "name": "Bedroom Ultra",
                  "model": "Chromecast Ultra",
                  "capabilityTier": "cast-os"
                },
                {
                  "id": "cast:3",
                  "name": "Kitchen Speaker",
                  "model": "Nest Audio",
                  "capabilityTier": "audio-only"
                }
              ]
            }
            """.trimIndent()
        val answer = castTargetsAnswer(json, HttpReply(200, raw, null))
        assertTrue(answer is ScreenAnswer.Ok)
        val targets = (answer as ScreenAnswer.Ok).value
        assertFalse(targets.castBlocked)
        assertEquals(3, targets.targets.size)
        assertEquals(CastCapabilityTier.ANDROID_TV, targets.targets[0].capabilityTier)
        assertNotNull(targets.targets[0].nativeDish)
        assertEquals("Living Room Dish TV", targets.targets[0].nativeDish?.name)
        assertEquals(CastCapabilityTier.CAST_OS, targets.targets[1].capabilityTier)
        assertEquals(CastCapabilityTier.AUDIO_ONLY, targets.targets[2].capabilityTier)
        assertNull(targets.targets[2].nativeDish)
    }

    @Test
    fun `parses live Satellite v8 error codes and fallbackAttachDisplayId`() {
        assertEquals(
            ScreenAnswer.VirtualDisplayLimitReached(2, "primary"),
            streamCreateAnswer(
                json,
                HttpReply(
                    409,
                    """{"ok":false,"error":"virtual display limit reached","code":"VIRTUAL_DISPLAY_LIMIT_REACHED",""" +
                        """"maxVirtualDisplays":2,"fallbackAttachDisplayId":"primary"}""",
                    null,
                ),
            ),
        )
        assertEquals(
            ScreenAnswer.EncoderCapacityExhausted,
            streamCreateAnswer(json, HttpReply(503, """{"ok":false,"code":"STREAM_LIMIT_REACHED"}""", null)),
        )
        assertEquals(
            ScreenAnswer.EncoderCapacityExhausted,
            streamCreateAnswer(json, HttpReply(503, """{"ok":false,"code":"CAST_LIMIT_REACHED"}""", null)),
        )
        assertEquals(
            ScreenAnswer.EncoderCapacityExhausted,
            streamCreateAnswer(json, HttpReply(503, """{"ok":false,"code":"VIRTUAL_DISPLAY_DRIVER_UNAVAILABLE"}""", null)),
        )
        assertEquals(
            ScreenAnswer.UnknownApp,
            streamCreateAnswer(json, HttpReply(404, """{"ok":false,"error":"not found","code":"UNKNOWN_APP"}""", null)),
        )
        assertEquals(
            ScreenAnswer.UnknownTarget,
            streamCreateAnswer(json, HttpReply(404, """{"ok":false,"error":"not found","code":"UNKNOWN_TARGET"}""", null)),
        )
        assertEquals(
            ScreenAnswer.NothingPlayable,
            streamCreateAnswer(json, HttpReply(422, """{"ok":false,"error":"nothing playable","code":"NOTHING_PLAYABLE"}""", null)),
        )
    }

    @Test
    fun `serializes live Satellite v8 request bodies with exact field names`() {
        assertEquals(StreamAudioRouteV8.WITH_STREAM, soundRouteToV8AudioRoute(SoundRoute.WITH_THE_PICTURE))
        assertEquals(StreamAudioRouteV8.DEVICE_ONLY, soundRouteToV8AudioRoute(SoundRoute.ONE_DEVICE))
        assertEquals(StreamAudioRouteV8.OFF, soundRouteToV8AudioRoute(SoundRoute.OFF))

        val createJson =
            streamCreateBody(
                StreamCreateRequestDto(
                    app = "game-1",
                    displaySource = DisplayTargetRequestDto(mode = "attach", displayId = "primary"),
                    inputPolicy = InputControlMode.GAMEPAD_ONLY.wire,
                    audio = StreamAudioRequestDto(StreamAudioRouteV8.WITH_STREAM.wire),
                ),
            )
        assertTrue(createJson.contains(""""displaySource":{"mode":"attach","displayId":"primary"}"""))
        assertTrue(createJson.contains(""""inputPolicy":"gamepad_only""""))
        assertTrue(createJson.contains(""""route":"with_stream""""))

        val patchJson = streamPatchBody(buildStreamPatchRequest(displayId = "vdisp-1"))
        assertTrue(patchJson.contains(""""displaySource":{"mode":"attach","displayId":"vdisp-1"}"""))

        assertEquals("""{"inputPolicy":"view_only"}""", streamInputPolicyBody(StreamInputPolicyRequestDto(InputControlMode.VIEW_ONLY.wire)))
        assertEquals("""{"muted":true}""", rosterPanicMuteBody(RosterPanicMuteRequestDto(true)))
        assertEquals("""{"overlay":"pinned"}""", castOverlayBody(CastOverlayRequestDto(CastOverlayMode.PINNED.wire)))

        val putBody =
            sessionPutBody(
                deviceId = "d1",
                deviceName = "Shield",
                protocolVersion = 8,
                descriptorsJson = "[]",
                requestMouseControl = true,
                requestScreen = true,
                clientFormFactor = "tv",
                clientPlatform = "androidtv",
            )
        assertTrue(putBody.contains(""""clientFormFactor":"tv""""))
        assertTrue(putBody.contains(""""clientPlatform":"androidtv""""))
    }

    @Test
    fun `input policy cycles cleanly through all 3 canonical modes`() {
        assertEquals(InputControlMode.GAMEPAD_ONLY, InputControlMode.INTERACTIVE.nextCycle())
        assertEquals(InputControlMode.VIEW_ONLY, InputControlMode.GAMEPAD_ONLY.nextCycle())
        assertEquals(InputControlMode.INTERACTIVE, InputControlMode.VIEW_ONLY.nextCycle())
    }

    private companion object {
        val LIVE_SATELLITE_V8_STATE_JSON =
            """
            {
              "epoch": 42,
              "protocolVersion": 8,
              "apps": [
                {"id": "desktop", "kind": "desktop", "name": "Desktop", "running": false},
                {"id": "game-1", "kind": "other", "name": "Hades II", "running": true,
                 "art": {"cover": {"available": false}, "hero": {"available": true, "etag": "h1"}}}
              ],
              "app": {"id": "game-1", "state": "running"},
              "video": {"on": "none"},
              "audio": {"on": "none", "route": "picture"},
              "multiStream": {
                "maxStreams": 4,
                "maxCastLanes": 2,
                "maxVirtualDisplays": 3,
                "activeVirtualDisplays": 1,
                "panicMutedGuests": false,
                "streams": [
                  {
                    "streamId": 101,
                    "transport": "native",
                    "state": "live",
                    "ownerRole": "admin",
                    "deviceId": "dev-a",
                    "deviceName": "Pixel 9",
                    "displaySourceId": "primary",
                    "displayKind": "physical",
                    "hasVideo": true,
                    "hasAudio": true,
                    "inputPolicy": "interactive",
                    "audioRoute": "with_stream",
                    "video": {"codec": "hevc", "width": 2560, "height": 1440, "fps": 120}
                  },
                  {
                    "streamId": 102,
                    "transport": "native",
                    "state": "live",
                    "ownerRole": "guest",
                    "deviceId": "dev-b",
                    "deviceName": "Shield TV",
                    "displaySourceId": "primary",
                    "displayKind": "physical",
                    "hasVideo": true,
                    "hasAudio": true,
                    "inputPolicy": "gamepad_only",
                    "audioRoute": "with_stream",
                    "video": {"codec": "h264", "width": 1920, "height": 1080, "fps": 60}
                  }
                ],
                "displays": [
                  {"id": "primary", "kind": "physical", "label": "Display 1", "friendlyName": "LG OLED", "width": 2560, "height": 1440, "refreshHz": 120, "hdr10": true, "primary": true, "attachCount": 2},
                  {"id": "virtual:dev-a", "kind": "virtual", "label": "Virtual Display 1", "width": 1920, "height": 1080, "refreshHz": 60, "hdr10": false, "primary": false, "attachCount": 0}
                ]
              }
            }
            """.trimIndent()
    }
}
