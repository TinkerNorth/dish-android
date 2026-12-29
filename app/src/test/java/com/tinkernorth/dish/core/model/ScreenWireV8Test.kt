// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.core.net.castOverlayBody
import com.tinkernorth.dish.core.net.castTargetsAnswer
import com.tinkernorth.dish.core.net.displaysCatalogAnswer
import com.tinkernorth.dish.core.net.rosterPanicMuteBody
import com.tinkernorth.dish.core.net.screenStateAnswer
import com.tinkernorth.dish.core.net.sessionPutBody
import com.tinkernorth.dish.core.net.streamCreateBody
import com.tinkernorth.dish.core.net.streamInputPolicyBody
import com.tinkernorth.dish.core.net.streamPatchBody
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
    fun `parses Protocol v8 multiStream, capacity, displays, streams, and roster`() {
        val answer = screenStateAnswer(json, HttpReply(200, SAMPLE_V8_STATE_JSON, null))
        assertTrue(answer is ScreenAnswer.Ok)
        val state = (answer as ScreenAnswer.Ok).value
        assertTrue(state.multiStream?.supported == true)
        assertTrue(state.multiStream?.isAdmin == true)
        assertTrue(state.multiStream?.virtualDisplayDriver?.canCreateVirtual == true)
        assertEquals(2, state.capacity?.activeStreams)
        assertEquals(2, state.displays.size)
        assertEquals(2, state.streams.size)
        assertEquals(2, state.roster.size)
        assertEquals(InputControlMode.INTERACTIVE, state.roster[0].inputMode)
        assertEquals(InputControlMode.GAMEPAD_ONLY, state.roster[1].inputMode)
        // RC-1: cover.available=false must not fabricate cover while hero.available=true is preserved.
        val game = state.apps.first { it.id == "game-1" }
        assertNull(game.art?.cover)
        assertTrue(game.hasHeroArt)
        assertEquals("h1", game.art?.hero?.etag)
    }

    private companion object {
        val SAMPLE_V8_STATE_JSON =
            """
            {
              "epoch": 42,
              "apps": [
                {"id": "desktop", "kind": "desktop", "name": "Desktop", "running": false},
                {"id": "game-1", "kind": "other", "name": "Hades II", "running": true,
                 "art": {"cover": {"available": false}, "hero": {"available": true, "etag": "h1"}}}
              ],
              "app": {"id": "game-1", "state": "running"},
              "video": {"on": "self"},
              "audio": {"on": "self", "route": "picture"},
              "multiStream": {
                "supported": true,
                "callerRole": "admin",
                "panicMuted": false,
                "virtualDisplayDriver": {
                  "available": true,
                  "driverName": "VirtualDisplay",
                  "maxVirtualDisplays": 2,
                  "activeVirtualDisplays": 1
                }
              },
              "capacity": {
                "activeStreams": 2,
                "maxStreams": 4,
                "encoderSessionsUsed": 2,
                "encoderSessionsMax": 4,
                "activeVirtualDisplays": 1,
                "maxVirtualDisplays": 2
              },
              "displays": [
                {"id": "disp-1", "name": "Display 1", "virtual": false, "width": 2560, "height": 1440, "refreshHz": 120, "hdr10": true, "active": true},
                {"id": "vdisp-1", "name": "Virtual Display 1", "virtual": true, "width": 1920, "height": 1080, "refreshHz": 60, "hdr10": false, "active": false}
              ],
              "streams": [
                {"id": 101, "deviceId": "dev-a", "deviceName": "Pixel 9", "displayId": "disp-1", "displayName": "Display 1", "inputMode": "interactive", "isSelf": true, "videoSummary": "1440p 120fps"},
                {"id": 102, "deviceId": "dev-b", "deviceName": "Shield TV", "displayId": "disp-1", "displayName": "Display 1", "inputMode": "gamepad_only", "isSelf": false, "videoSummary": "1080p 60fps"}
              ],
              "roster": [
                {"streamId": 101, "deviceId": "dev-a", "deviceName": "Pixel 9", "role": "admin", "displayId": "disp-1", "displayName": "Display 1", "inputMode": "interactive", "isSelf": true, "videoSummary": "1440p 120fps"},
                {"streamId": 102, "deviceId": "dev-b", "deviceName": "Shield TV", "role": "guest", "displayId": "disp-1", "displayName": "Display 1", "inputMode": "gamepad_only", "isSelf": false, "videoSummary": "1080p 60fps"}
              ]
            }
            """.trimIndent()
    }

    @Test
    fun `parses CastTarget capabilityTier, nativeDish match, and castBlocked`() {
        val raw =
            """
            {
              "searching": false,
              "castBlocked": false,
              "targets": [
                {
                  "id": "cast-1",
                  "name": "Living Room TV",
                  "model": "Chromecast with Google TV",
                  "capabilityTier": "android_tv",
                  "nativeDish": {"deviceId": "tv-1", "name": "Living Room Dish TV", "online": true, "platform": "androidtv"}
                },
                {
                  "id": "cast-2",
                  "name": "Kitchen Speaker",
                  "model": "Nest Audio",
                  "capabilityTier": "audio_only"
                }
              ]
            }
            """.trimIndent()
        val answer = castTargetsAnswer(json, HttpReply(200, raw, null))
        assertTrue(answer is ScreenAnswer.Ok)
        val targets = (answer as ScreenAnswer.Ok).value
        assertFalse(targets.castBlocked)
        assertEquals(2, targets.targets.size)
        assertEquals(CastCapabilityTier.ANDROID_TV, targets.targets[0].capabilityTier)
        assertNotNull(targets.targets[0].nativeDish)
        assertEquals("Living Room Dish TV", targets.targets[0].nativeDish?.name)
        assertEquals(CastCapabilityTier.AUDIO_ONLY, targets.targets[1].capabilityTier)
        assertNull(targets.targets[1].nativeDish)
    }

    @Test
    fun `parses 409 VirtualDisplayLimitReached and 503 EncoderCapacityExhausted`() {
        val limit =
            screenStateAnswer(
                json,
                HttpReply(409, """{"code":"VIRTUAL_DISPLAY_LIMIT_REACHED","maxVirtualDisplays":2,"fallbackDisplayId":"disp-1"}""", null),
            )
        assertEquals(ScreenAnswer.VirtualDisplayLimitReached(2, "disp-1"), limit)

        val encoderFull =
            screenStateAnswer(
                json,
                HttpReply(503, """{"code":"ENCODER_CAPACITY_EXHAUSTED"}""", null),
            )
        assertEquals(ScreenAnswer.EncoderCapacityExhausted, encoderFull)
    }

    @Test
    fun `serializes v8 stream, policy, panic mute, overlay, and audio routes cleanly`() {
        assertEquals(StreamAudioRouteV8.WITH_STREAM, soundRouteToV8AudioRoute(SoundRoute.WITH_THE_PICTURE))
        assertEquals(StreamAudioRouteV8.DEVICE_ONLY, soundRouteToV8AudioRoute(SoundRoute.ONE_DEVICE))
        assertEquals(StreamAudioRouteV8.OFF, soundRouteToV8AudioRoute(SoundRoute.OFF))

        val createJson =
            streamCreateBody(
                StreamCreateRequestDto(
                    app = "game-1",
                    displayTarget = DisplayTargetRequestDto(mode = "attach", displayId = "disp-1"),
                    requestedInputMode = InputControlMode.GAMEPAD_ONLY.wire,
                    audio = StreamAudioRequestDto(StreamAudioRouteV8.WITH_STREAM.wire),
                ),
            )
        assertTrue(createJson.contains(""""mode":"attach""""))
        assertTrue(createJson.contains(""""requestedInputMode":"gamepad_only""""))
        assertTrue(createJson.contains(""""route":"with_stream""""))

        val patchJson = streamPatchBody(StreamPatchRequestDto(displayId = "vdisp-1"))
        assertTrue(patchJson.contains(""""displayId":"vdisp-1""""))

        assertEquals("""{"inputMode":"view_only"}""", streamInputPolicyBody(StreamInputPolicyRequestDto(InputControlMode.VIEW_ONLY.wire)))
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
    fun `parses displays catalog response`() {
        val raw =
            """
            {
              "displays": [{"id":"d1","name":"Main Monitor","virtual":false,"width":1920,"height":1080,"refreshHz":60,"hdr10":false,"active":true}],
              "virtualDisplayDriver": {"available":true,"driverName":"IDD","maxVirtualDisplays":2,"activeVirtualDisplays":0}
            }
            """.trimIndent()
        val answer = displaysCatalogAnswer(json, HttpReply(200, raw, null))
        assertTrue(answer is ScreenAnswer.Ok)
        val catalog = (answer as ScreenAnswer.Ok).value
        assertEquals(1, catalog.displays.size)
        assertTrue(catalog.virtualDisplayDriver.canCreateVirtual)
    }

    @Test
    fun `input policy cycles cleanly through all 3 canonical modes`() {
        assertEquals(InputControlMode.GAMEPAD_ONLY, InputControlMode.INTERACTIVE.nextCycle())
        assertEquals(InputControlMode.VIEW_ONLY, InputControlMode.GAMEPAD_ONLY.nextCycle())
        assertEquals(InputControlMode.INTERACTIVE, InputControlMode.VIEW_ONLY.nextCycle())
    }
}
