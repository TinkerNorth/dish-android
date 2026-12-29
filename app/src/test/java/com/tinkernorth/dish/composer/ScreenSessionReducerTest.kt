// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.ActiveStreamInfo
import com.tinkernorth.dish.core.model.DisplayTargetRequestDto
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.HostSoundStrategy
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.MultiStreamMeta
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_51
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_71
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.SeparateScreenReason
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.model.StreamPatchResult
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSessionModePreference
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerAudioDto
import com.tinkernorth.dish.core.model.ViewerDisplayDto
import com.tinkernorth.dish.core.model.ViewerDto
import com.tinkernorth.dish.core.model.ViewerSalt
import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.core.net.displaysCatalogAnswer
import com.tinkernorth.dish.core.net.screenStateAnswer
import com.tinkernorth.dish.core.net.streamCreateBody
import com.tinkernorth.dish.core.net.streamPatchAnswer
import com.tinkernorth.dish.core.net.streamPatchBody
import com.tinkernorth.dish.core.net.streamsRosterAnswer
import com.tinkernorth.dish.source.screen.buildStreamCreateRequest
import com.tinkernorth.dish.source.screen.buildStreamPatchRequest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenSessionReducerTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `PATCH fastPath accepts both integer 1-2-3 and legacy boolean fallback (ERR-WIRE-05)`() {
        val intReply =
            HttpReply(
                status = 200,
                body =
                    """{"ok":true,"fastPath":2,"audioChannels":6,"capturedChannels":6,"displayId":"virtual:disp-1",""" +
                        """"stream":{"streamId":42,"hasAudio":true,"audioChannels":6,"soundStrategy":"virtual_sink"}}""",
                etag = null,
            )
        val parsedInt = (streamPatchAnswer(json, intReply) as ScreenAnswer.Ok).value
        assertEquals(2, parsedInt.fastPath)
        assertEquals(SOUND_CHANNELS_51, parsedInt.audioChannels)
        assertEquals(SOUND_CHANNELS_51, parsedInt.capturedChannels)
        assertEquals(HostSoundStrategy.VIRTUAL_SINK, parsedInt.soundStrategy)

        val boolReply = HttpReply(status = 200, body = """{"ok":true,"fastPath":true,"audioChannels":8}""", etag = null)
        val parsedBool = (streamPatchAnswer(json, boolReply) as ScreenAnswer.Ok).value
        assertEquals(1, parsedBool.fastPath)
        assertEquals(SOUND_CHANNELS_71, parsedBool.audioChannels)
    }

    @Test
    fun `applyPatchToV8Stream updates live video, audio channels, and capturedChannels without losing stream keys`() {
        val initial =
            ScreenStream(
                id = 42L,
                port = 9880,
                saltHex = "ab".repeat(16),
                viewerTag = "cd".repeat(8),
                cipher = MediaCipher.AES_256_GCM,
                video = StreamVideo(VideoCodec.HEVC, 3840, 2160, 60),
                hasSound = true,
                audioChannels = SOUND_CHANNELS_71,
                reportEveryFrames = 1,
                maxFrameBytes = 1024,
            )
        val patch =
            StreamPatchResult(
                fastPath = 2,
                streamId = 42L,
                video = StreamVideo(VideoCodec.HEVC, 1920, 1080, 60),
                hasSound = true,
                audioChannels = SOUND_CHANNELS_51,
                capturedChannels = 2,
                soundStrategy = HostSoundStrategy.LOOPBACK_SHARED,
            )
        val updated = applyPatchToV8Stream(initial, patch)
        assertEquals(42L, updated.id)
        assertEquals(initial.saltHex, updated.saltHex)
        assertEquals(1920, updated.video?.width)
        assertEquals(SOUND_CHANNELS_51, updated.audioChannels)
        assertEquals(2, updated.capturedChannels)
        assertEquals(HostSoundStrategy.LOOPBACK_SHARED, updated.soundStrategy)
    }

    @Test
    fun `GET screen displays parses 6-state versionState and snake_case unavailableReason`() {
        val reply =
            HttpReply(
                status = 200,
                body =
                    """{"epoch":4,"maxVirtualDisplays":4,"activeVirtualDisplays":0,"canCreateSeparateScreen":false,""" +
                        """"virtualDisplayUnavailableReason":"driver_outdated",""" +
                        """"virtualDisplayDriver":{"id":"vdd","installed":true,"version":"1.0","bundledVersion":"2.0",""" +
                        """"versionState":"outdated","maxDisplays":4},"displays":[]}""",
                etag = null,
            )
        val catalog = (displaysCatalogAnswer(json, reply) as ScreenAnswer.Ok).value
        assertFalse(catalog.canStartSeparateScreen)
        assertFalse(catalog.virtualDisplayDriver.canCreateVirtual)
        assertEquals(SeparateScreenReason.DRIVER_OUTDATED, catalog.unavailableReason)
        assertEquals("1.0", catalog.virtualDisplayDriver.version)
        assertEquals("2.0", catalog.virtualDisplayDriver.bundledVersion)
    }

    @Test
    fun `GET screen streams parses Admin roster and merges cleanly into ScreenState`() {
        val stateReply =
            HttpReply(
                status = 200,
                body =
                    """{"epoch":10,"protocolVersion":8,"apps":[],"video":{"on":"other"},"audio":{"on":"other","route":"picture"},""" +
                        """"multiStream":{"maxStreams":16,"maxVirtualDisplays":4,"activeVirtualDisplays":0,""" +
                        """"canCreateSeparateScreen":true,"separateScreenReason":null,"capturedAudioChannels":8,""" +
                        """"streams":[],"displays":[{"id":"phys:0","kind":"physical","label":"Display 1","attachCount":1}],""" +
                        """"sessions":[{"displayId":"phys:0","displayLabel":"Display 1",""" +
                        """"viewerCount":1,"joinable":true,"isOwn":false}]}}""",
                etag = null,
            )
        val state = (screenStateAnswer(json, stateReply) as ScreenAnswer.Ok).value
        assertEquals(1, state.sessions.size)
        assertEquals(1, state.multiStream?.activeStreamCount)
        assertTrue(state.multiStream?.canStartSeparateScreen == true)

        val rosterReply =
            HttpReply(
                status = 200,
                body =
                    """{"epoch":10,"maxStreams":16,"maxVirtualDisplays":4,"activeVirtualDisplays":0,""" +
                        """"streams":[{"streamId":7,"ownerRole":"admin","deviceId":"shield-1",""" +
                        """"deviceName":"NVIDIA Shield","displaySourceId":"phys:0","hasVideo":true,""" +
                        """"hasAudio":true,"audioChannels":8,"inputPolicy":"interactive"}],""" +
                        """"displays":[{"id":"phys:0","kind":"physical","label":"Display 1",""" +
                        """"friendlyName":"OLED TV","attachCount":1}]}""",
                etag = null,
            )
        val roster = (streamsRosterAnswer(json, rosterReply, selfDeviceId = "pixel-8") as ScreenAnswer.Ok).value
        val merged = mergeStreamsRosterIntoState(state, roster)
        assertEquals(1, merged.roster.size)
        assertEquals("NVIDIA Shield", merged.roster.single().deviceName)
        assertEquals("OLED TV", merged.displays.single().name)
        assertTrue(merged.multiStream?.isAdmin == true)
    }

    @Test
    fun `v8 403 FORBIDDEN and TAKEOVER_REQUIRES_ADMIN never revoke screenGranted`() {
        val forbiddenReply = HttpReply(403, """{"ok":false,"error":"forbidden","code":"FORBIDDEN"}""", etag = null)
        val takeoverBody = """{"ok":false,"error":"TAKEOVER_REQUIRES_ADMIN","code":"TAKEOVER_REQUIRES_ADMIN"}"""
        val takeoverReply = HttpReply(403, takeoverBody, etag = null)
        val notGrantedReply = HttpReply(403, """{"ok":false,"error":"forbidden","code":"SCREEN_NOT_GRANTED"}""", etag = null)
        val outdatedBody =
            """{"ok":false,"code":"VIRTUAL_DISPLAY_DRIVER_OUTDATED","installedVersion":"1.0",""" +
                """"bundledVersion":"2.0","fallbackAttachDisplayId":"phys:0"}"""
        val outdatedReply = HttpReply(503, outdatedBody, etag = null)
        assertEquals(ScreenAnswer.Forbidden, screenStateAnswer(json, forbiddenReply))
        assertEquals(ScreenAnswer.TakeoverRequiresAdmin, screenStateAnswer(json, takeoverReply))
        assertEquals(ScreenAnswer.NotGranted, screenStateAnswer(json, notGrantedReply))
        val outdated = screenStateAnswer(json, outdatedReply) as ScreenAnswer.VirtualDisplayDriverOutdated
        assertEquals("1.0", outdated.installedVersion)
        assertEquals("2.0", outdated.bundledVersion)
        assertEquals("phys:0", outdated.fallbackDisplayId)
    }

    @Test
    fun `reconcileV8ScreenStateCore preserves v8 credentials and enriches capturedAudioChannels`() {
        val v8Stream =
            ScreenStream(
                id = 99L,
                port = 9880,
                saltHex = "11".repeat(16),
                viewerTag = "22".repeat(8),
                cipher = MediaCipher.AES_256_GCM,
                video = StreamVideo(VideoCodec.HEVC, 1920, 1080, 60),
                hasSound = true,
                audioChannels = SOUND_CHANNELS_71,
                reportEveryFrames = 1,
                maxFrameBytes = 1024,
            )
        val polledState =
            ScreenState(
                epoch = 12,
                audio = ScreenSound(on = ScreenPlace.AnotherDevice, route = SoundRoute.WITH_THE_PICTURE),
                multiStream = MultiStreamMeta(supported = true, capturedAudioChannels = 2),
                streams = listOf(ActiveStreamInfo(99L, "d1", "Pixel", "phys:0", "Display 1", hasAudio = true, audioChannels = 8)),
            )
        val (reconciled, kept) = reconcileV8ScreenStateCore(polledState, v8Stream)
        assertNotNull(kept)
        assertEquals(ScreenPlace.Here, reconciled.video)
        assertEquals(ScreenPlace.Here, reconciled.audio.on)
        assertEquals(2, reconciled.stream?.capturedChannels)
        assertTrue(reconciled.streams.single().isSelf)
    }

    @Test
    fun `v8 create and patch requests serialize sessionMode and audio source cleanly (B5)`() {
        val resolved =
            ResolvedStreamSettings(
                effective = StreamQuickSettings(sessionMode = StreamSessionModePreference.DESKTOP),
                sources =
                    com.tinkernorth.dish.core.model
                        .ResolvedStreamSources(),
                targetWidth = 1920,
                targetHeight = 1080,
                targetRefreshHz = 60,
                hdr10Enabled = false,
                bitrateKbps = 0,
                resolvedAudioChannels = 2,
            )
        val createReq =
            buildStreamCreateRequest(
                app = "steam",
                displayTarget = DisplayTargetRequestDto(mode = "attach", displayId = "phys:0"),
                requestedInputMode = InputControlMode.INTERACTIVE,
                takeOver = false,
                audioRoute = StreamAudioRouteV8.WITH_STREAM,
                viewer =
                    ViewerDto(
                        port = 9880,
                        salt = ViewerSalt("00".repeat(16)),
                        video = emptyList(),
                        display = ViewerDisplayDto(1920, 1080, 60),
                        audio = ViewerAudioDto(codecs = listOf("opus"), maxChannels = 2),
                        aead = listOf("aes-256-gcm"),
                        link = "wifi",
                    ),
                resolved = resolved,
                audioSource = "exclude_voice",
            )
        val createJson = streamCreateBody(createReq)
        assertTrue(createJson.contains(""""sessionMode":"desktop""""))
        assertTrue(createJson.contains(""""source":"exclude_voice""""))

        val patchReq =
            buildStreamPatchRequest(
                audioRoute = StreamAudioRouteV8.BOTH,
                resolved = resolved,
                audioSource = "app_process",
            )
        val patchJson = streamPatchBody(patchReq)
        assertTrue(patchJson.contains(""""sessionMode":"desktop""""))
        assertTrue(patchJson.contains(""""source":"app_process""""))
    }

    @Test
    fun `ADMIN_STOPPED is classified as terminal StayDown end reason (ERR-WIRE-13)`() {
        assertTrue(isTerminalStayDownEndReason(EndReason.ADMIN_STOPPED))
        assertTrue(isTerminalStayDownEndReason(EndReason.SESSION_CLOSED))
        assertFalse(isTerminalStayDownEndReason(EndReason.RESTARTED))
    }
}
