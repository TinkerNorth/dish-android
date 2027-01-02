// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import com.tinkernorth.dish.core.net.screenWriteBody
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamSettingsCascadeAndWireTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `3-tier plus live session cascade resolves Auto from native max display up to 240 Hz and HDR10`() {
        val resolved =
            resolveStreamSettings(
                global = StreamQuickSettings(),
                perPc = StreamSettingsOverride.EMPTY,
                perGame = StreamSettingsOverride.EMPTY,
                liveSession = StreamSettingsOverride.EMPTY,
                displayWidth = 3840,
                displayHeight = 2160,
                displayRefreshHz = 240,
                displayHdr10 = true,
                deviceAudioMaxChannels = 8,
            )
        assertEquals(3840, resolved.targetWidth)
        assertEquals(2160, resolved.targetHeight)
        assertEquals(240, resolved.targetRefreshHz)
        assertTrue(resolved.hdr10Enabled)
        assertEquals(0, resolved.bitrateKbps)
        assertEquals(8, resolved.resolvedAudioChannels)
        assertEquals(StreamSettingTier.AUTO_DISPLAY, resolved.sources.resolution)
        assertEquals(StreamSettingTier.AUTO_DISPLAY, resolved.sources.refreshRateHz)
        assertEquals(StreamSettingTier.AUTO_DISPLAY, resolved.sources.hdr)
    }

    @Test
    fun `sparse per-PC, per-game, and live overrides merge with strict precedence and clean reset`() {
        val global = StreamQuickSettings(resolution = StreamResolutionPreset.QHD_1440, bitrateMbps = 80)
        val perPc = StreamSettingsOverride(refreshRateHz = 120, codec = StreamCodecPreference.HEVC)
        val perGame = StreamSettingsOverride(hdr = StreamHdrPreference.OFF, pacing = StreamFramePacing.LOWEST_LATENCY)
        val live = StreamSettingsOverride(bitrateMbps = 150)

        val resolved =
            resolveStreamSettings(
                global = global,
                perPc = perPc,
                perGame = perGame,
                liveSession = live,
                displayWidth = 3840,
                displayHeight = 2160,
                displayRefreshHz = 165,
                displayHdr10 = true,
            )
        assertEquals(2560, resolved.targetWidth)
        assertEquals(1440, resolved.targetHeight)
        assertEquals(StreamSettingTier.GLOBAL, resolved.sources.resolution)
        assertEquals(120, resolved.targetRefreshHz)
        assertEquals(StreamSettingTier.PER_PC, resolved.sources.refreshRateHz)
        assertEquals(StreamCodecPreference.HEVC, resolved.effective.codec)
        assertFalse(resolved.hdr10Enabled)
        assertEquals(StreamSettingTier.PER_GAME, resolved.sources.hdr)
        assertEquals(StreamFramePacing.LOWEST_LATENCY, resolved.effective.pacing)
        assertEquals(150_000, resolved.bitrateKbps)
        assertEquals(StreamSettingTier.LIVE_SESSION, resolved.sources.bitrateMbps)

        val promotedGame =
            sparseOverrideFrom(
                desired = resolved.effective,
                parent = resolveStreamSettings(global = global, perPc = perPc).effective,
            )
        assertEquals(StreamHdrPreference.OFF, promotedGame.hdr)
        assertEquals(StreamFramePacing.LOWEST_LATENCY, promotedGame.pacing)
        assertEquals(150, promotedGame.bitrateMbps)
        assertNull(promotedGame.resolution)
        assertNull(promotedGame.refreshRateHz)
        assertNull(promotedGame.codec)
    }

    @Test
    fun `live reconfigure classifies Fast Path 1, 2, and 3 accurately for Satellite and Moonlight`() {
        val base = VideoStreamConfig()
        assertEquals(
            LiveReconfigurePath.FAST_PATH_1_ATOMIC,
            classifyVideoReconfigurePath(base, base.copy(bitrateMbps = 80), isMoonlight = false),
        )
        assertEquals(
            LiveReconfigurePath.FAST_PATH_1_ATOMIC,
            classifyVideoReconfigurePath(base, base.copy(pacing = StreamFramePacing.SMOOTH), isMoonlight = true),
        )
        assertEquals(
            LiveReconfigurePath.FAST_PATH_2_IN_PLACE,
            classifyVideoReconfigurePath(
                base,
                base.copy(resolution = StreamResolutionPreset.UHD_4K, hdr = StreamHdrPreference.ON),
                isMoonlight = false,
            ),
        )
        assertEquals(
            LiveReconfigurePath.FAST_PATH_3_RECONNECT,
            classifyVideoReconfigurePath(base, base.copy(codec = StreamCodecPreference.AV1), isMoonlight = false),
        )
        assertEquals(
            LiveReconfigurePath.FAST_PATH_3_RECONNECT,
            classifyVideoReconfigurePath(base, base.copy(bitrateMbps = 100), isMoonlight = true),
        )
    }

    @Test
    fun `live POST api screen wire payload emits explicit reset sentinels for all resettable Auto knobs`() {
        val autoResolved = resolveStreamSettings(displayWidth = 3840, displayHeight = 2160, displayRefreshHz = 120, displayHdr10 = true)
        val liveBody =
            screenWriteBody(
                ScreenWriteDto(
                    video = PLACE_SELF,
                    keep = 42L,
                    sessionMode = autoResolved.effective.sessionMode.wire,
                    quickSettings = autoResolved.toWireQuickSettings(includeAutoResets = true),
                ),
            )
        assertTrue(liveBody.contains("\"keep\":42"))
        assertTrue(liveBody.contains("\"sessionMode\":\"auto\""))
        assertTrue(liveBody.contains("\"quickSettings\":{"))
        assertTrue(liveBody.contains("\"maxWidth\":0"))
        assertTrue(liveBody.contains("\"maxHeight\":0"))
        assertTrue(liveBody.contains("\"maxFps\":0"))
        assertTrue(liveBody.contains("\"maxBitrateKbps\":0"))
        assertTrue(liveBody.contains("\"audioChannels\":0"))
        assertTrue(liveBody.contains("\"codec\":\"auto\""))
        assertTrue(liveBody.contains("\"hdr\":\"auto\""))
        assertTrue(liveBody.contains("\"displayStrategy\":\"auto\""))
        assertTrue(liveBody.contains("\"chroma\":\"420\""))
        assertTrue(liveBody.contains("\"pacingMode\":\"balanced\""))

        val customResolved =
            resolveStreamSettings(
                global =
                    StreamQuickSettings(
                        resolution = StreamResolutionPreset.UHD_4K,
                        refreshRateHz = 144,
                        bitrateMbps = 120,
                        hdr = StreamHdrPreference.ON,
                        codec = StreamCodecPreference.AV1,
                        chroma = StreamChromaPreference.YUV_444,
                        audioChannels = StreamAudioChannelsPreference.SURROUND_71,
                        pacing = StreamFramePacing.LOWEST_LATENCY,
                        displayStrategy = StreamDisplayStrategyPreference.VIRTUAL,
                    ),
            )
        val customBody =
            screenWriteBody(
                ScreenWriteDto(
                    app = "steam-123",
                    video = PLACE_SELF,
                    quickSettings = customResolved.toWireQuickSettings(includeAutoResets = false),
                ),
            )
        assertTrue(customBody.contains("\"maxWidth\":3840"))
        assertTrue(customBody.contains("\"maxHeight\":2160"))
        assertTrue(customBody.contains("\"maxFps\":144"))
        assertTrue(customBody.contains("\"maxBitrateKbps\":120000"))
        assertTrue(customBody.contains("\"hdr\":\"hdr10\""))
        assertTrue(customBody.contains("\"codec\":\"av1\""))
        assertTrue(customBody.contains("\"chroma\":\"444\""))
        assertTrue(customBody.contains("\"audioChannels\":8"))
        assertTrue(customBody.contains("\"displayStrategy\":\"virtual\""))
    }

    @Test
    fun `screenStateOf filters hidden apps alongside screenLibraryOf`() {
        val stateDto =
            ScreenStateDto(
                epoch = 5,
                apps =
                    listOf(
                        ScreenAppDto(id = "desktop", kind = "desktop", name = "Desktop", hidden = false),
                        ScreenAppDto(id = "secret-tool", kind = "other", name = "Hidden Tool", hidden = true),
                    ),
            )
        val state = screenStateOf(stateDto)
        assertEquals(listOf("desktop"), state.apps.map(ScreenApp::id))
    }

    @Test
    fun `ScreenLibraryDto parses additive D-104 metadata and art slots while dropping hidden apps`() {
        val raw =
            """
            {
              "epoch": 7,
              "apps": [
                {
                  "id": "steam:1091500",
                  "kind": "other",
                  "name": "Cyberpunk 2077",
                  "sortTitle": "Cyberpunk 2077",
                  "source": "steam",
                  "installed": true,
                  "lastPlayed": 1735000000,
                  "playtimeMinutes": 2450,
                  "sizeOnDiskBytes": 75161927680,
                  "releaseYear": 2020,
                  "genres": ["RPG", "Action"],
                  "favorite": true,
                  "hdrSupported": true,
                  "art": {
                    "cover": {"available": true, "etag": "\"abc123\"", "aspect": "2:3"},
                    "hero": {"available": true, "etag": "\"hero9\"", "aspect": "16:9"}
                  }
                },
                {
                  "id": "hidden-tool",
                  "kind": "other",
                  "name": "Hidden Utility",
                  "hidden": true
                }
              ]
            }
            """.trimIndent()
        val library = screenLibraryOf(json.decodeFromString(ScreenLibraryDto.serializer(), raw))
        assertEquals(1, library.apps.size)
        val app = library.apps.first()
        assertEquals("steam:1091500", app.id)
        assertEquals("steam", app.source)
        assertEquals(1735000000L, app.lastPlayed)
        assertEquals(2450, app.playtimeMinutes)
        assertEquals(75161927680L, app.sizeOnDiskBytes)
        assertEquals(2020, app.releaseYear)
        assertEquals(listOf("RPG", "Action"), app.genres)
        assertTrue(app.favorite)
        assertTrue(app.hdrSupported)
        assertTrue(app.hasArt)
        assertEquals("\"abc123\"", app.artEtag)
        assertEquals("\"hero9\"", app.art?.hero?.etag)
    }
}
