// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import android.text.format.Formatter
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.PerGameSettingsKey
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.StreamResolutionPreset
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.net.moonlight.EVENT_HDR_MODE
import com.tinkernorth.dish.core.net.moonlight.MoonlightEvent
import com.tinkernorth.dish.core.net.moonlight.MoonlightLaunchOptions
import com.tinkernorth.dish.core.net.moonlight.decodeMoonlightEvent
import com.tinkernorth.dish.core.net.moonlight.resume
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AppLibrarySortingAndFilterTest {
    private val sampleApps =
        listOf(
            ScreenApp(id = "desktop", kind = ScreenAppKind.DESKTOP, name = "Desktop", running = false),
            ScreenApp(id = "steam_bp", kind = ScreenAppKind.STEAM_BIG_PICTURE, name = "Steam Big Picture", running = false),
            ScreenApp(
                id = "hades",
                kind = ScreenAppKind.OTHER,
                name = "Hades II",
                running = false,
                source = "steam",
                lastPlayed = 1735000100L,
                playtimeMinutes = 320,
                genres = listOf("Roguelike"),
            ),
            ScreenApp(
                id = "cyberpunk",
                kind = ScreenAppKind.OTHER,
                name = "Cyberpunk 2077",
                running = true,
                source = "gog",
                lastPlayed = 1734000000L,
                playtimeMinutes = 2400,
                genres = listOf("RPG"),
            ),
            ScreenApp(
                id = "alan",
                kind = ScreenAppKind.OTHER,
                name = "Alan Wake 2",
                running = false,
                source = "epic",
                installed = false,
                lastPlayed = null,
                playtimeMinutes = 45,
                genres = listOf("Horror"),
            ),
        )

    @Test
    fun `smart sort orders Running then Recently played then Most played then A to Z and partitions launchers`() {
        val overrides =
            mapOf(
                PerGameSettingsKey("pc-1", "hades") to StreamSettingsOverride(resolution = StreamResolutionPreset.UHD_4K),
            )
        val items = buildAppLibraryItems(sampleApps, overrides, hostId = "pc-1")
        val sorted =
            filterAndSortAppLibrary(
                items = items,
                query = "",
                quickFilter = AppLibraryQuickFilter.ALL,
                sourceFilter = null,
                sortOrder = AppLibrarySortOrder.SMART,
            )
        val (launchers, games) = partitionPinnedLaunchersAndGames(sorted)
        assertEquals(listOf("desktop", "steam_bp"), launchers.map(AppLibraryItemUi::id))
        assertEquals(listOf("cyberpunk", "hades", "alan"), games.map(AppLibraryItemUi::id))

        val customOnly =
            filterAndSortAppLibrary(
                items = items,
                query = "",
                quickFilter = AppLibraryQuickFilter.CUSTOM_SETTINGS,
                sourceFilter = null,
                sortOrder = AppLibrarySortOrder.ALPHABETICAL,
            )
        assertEquals(listOf("hades"), customOnly.map(AppLibraryItemUi::id))

        val genreSearch =
            filterAndSortAppLibrary(
                items = items,
                query = "roguelike",
                quickFilter = AppLibraryQuickFilter.ALL,
                sourceFilter = null,
                sortOrder = AppLibrarySortOrder.ALPHABETICAL,
            )
        assertEquals(listOf("hades"), genreSearch.map(AppLibraryItemUi::id))
    }

    @Test
    fun `install size and playtime formatters delegate to localized Android Formatter and string resources`() {
        val context =
            mockk<Context> {
                every { getString(R.string.app_playtime_minutes, 45) } returns "45 min"
                every { getString(R.string.app_playtime_hours_decimal, any<Double>()) } answers {
                    val hours = secondArg<Array<Any>>()[0] as Double
                    String.format(java.util.Locale.US, "%.1f h", hours)
                }
                every { getString(R.string.app_playtime_hours_whole, 40) } returns "40 h"
            }
        mockkStatic(Formatter::class)
        try {
            every { Formatter.formatShortFileSize(context, 75_161_927_680L) } returns "75.2 GB"
            every { Formatter.formatShortFileSize(context, 512L * 1024L * 1024L) } returns "537 MB"
            assertEquals("", formatInstallSizeBytes(context, 0L))
            assertEquals("75.2 GB", formatInstallSizeBytes(context, 75_161_927_680L))
            assertEquals("537 MB", formatInstallSizeBytes(context, 512L * 1024L * 1024L))
        } finally {
            unmockkStatic(Formatter::class)
        }
        assertEquals("", formatPlaytimeCompact(context, 0))
        assertEquals("45 min", formatPlaytimeCompact(context, 45))
        assertEquals("5.3 h", formatPlaytimeCompact(context, 320))
        assertEquals("40 h", formatPlaytimeCompact(context, 2400))
    }

    @Test
    fun `Moonlight resume URL carries live mode, refreshRateX100, hdrMode, surroundAudioInfo, and virtualDisplay`() {
        val syntheticKeyHex = ByteArray(16) { it.toByte() }.joinToString("") { "%02x".format(it) }
        val url =
            resume(
                address = "10.0.0.5",
                httpsPort = 47984,
                uniqueId = "dish-1",
                rikeyHex = syntheticKeyHex,
                rikeyId = 7,
                mode = "3840x2160x120",
                options =
                    MoonlightLaunchOptions(
                        audioChannels = 6,
                        hdr = true,
                        virtualDisplay = true,
                        refreshRateX100 = 12000,
                    ),
            )
        assertTrue(url.contains("mode=3840x2160x120"))
        assertTrue(url.contains("refreshRateX100=12000"))
        assertTrue(url.contains("hdrMode=1"))
        assertTrue(url.contains("virtualDisplay=1"))
        assertTrue(url.contains("surroundAudioInfo="))
    }

    @Test
    fun `Moonlight EVENT_HDR_MODE preserves 25-byte CTA-861_3 Type 1 static metadata descriptor`() {
        val packet = ByteBuffer.allocate(4 + 1 + 24).order(ByteOrder.LITTLE_ENDIAN)
        packet.putShort(EVENT_HDR_MODE.toShort())
        packet.putShort(25)
        packet.put(1) // enabled = true
        // 16 bytes primaries/white point + maxLum(1000), minLum(1), maxCll(800), maxFall(400)
        repeat(8) { packet.putShort((it + 1).toShort()) }
        packet.putShort(1000)
        packet.putShort(1)
        packet.putShort(800)
        packet.putShort(400)
        val decoded = decodeMoonlightEvent(packet.array()) as? MoonlightEvent.HdrMode
        assertNotNull(decoded)
        assertTrue(decoded?.enabled == true)
        assertEquals(1000, decoded?.maxDisplayLuminance)
        assertEquals(800, decoded?.maxContentLightLevel)
        assertEquals(400, decoded?.maxFrameAverageLightLevel)
        assertEquals(25, decoded?.hdrStaticInfo25?.size)
        assertEquals(0.toByte(), decoded?.hdrStaticInfo25?.get(0))
    }
}
