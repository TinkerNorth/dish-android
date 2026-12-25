// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.tv

import com.tinkernorth.dish.composer.ALL_APPS_TILE_ID
import com.tinkernorth.dish.composer.PlayCardFix
import com.tinkernorth.dish.composer.PlayCardInput
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.composer.PlayCardNoAppsLine
import com.tinkernorth.dish.composer.PlayCardStatus
import com.tinkernorth.dish.composer.PlayTileDestination
import com.tinkernorth.dish.composer.TV_PLAY_TILE_LIMIT
import com.tinkernorth.dish.composer.playCardFactsFor
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SoundRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvPlayCardAndOmissionsTest {
    private val v6Features =
        HostFeatureSet(
            hasCatalog = true,
            mouseControl = true,
            keyboardControl = false,
            rumbleReturn = true,
            screen = true,
            sound = true,
            protocolVersion = 6,
        )

    private val v5Features =
        HostFeatureSet(
            hasCatalog = true,
            mouseControl = true,
            keyboardControl = false,
            rumbleReturn = true,
            screen = false,
            sound = false,
            protocolVersion = 5,
        )

    private val fiveApps =
        listOf(
            ScreenApp("desktop", ScreenAppKind.DESKTOP, "Desktop", running = false, closing = false),
            ScreenApp("bp", ScreenAppKind.STEAM_BIG_PICTURE, "Steam Big Picture", running = true, closing = false),
            ScreenApp("playnite", ScreenAppKind.PLAYNITE, "Playnite", running = false, closing = false),
            ScreenApp("emu", ScreenAppKind.OTHER, "Emulators", running = false, closing = false),
            ScreenApp("media", ScreenAppKind.OTHER, "Media center", running = true, closing = false),
        )

    @Test
    fun `TV play lane caps at 4 tiles, never shows Sound here or context menu, and always plays here`() {
        val facts =
            playCardFactsFor(
                PlayCardInput(
                    linkState = PlayCardLinkState.ONLINE,
                    hostFeatures = v6Features,
                    grant = ScreenGrant(asked = true, granted = true),
                    state =
                        ScreenState(
                            epoch = 1,
                            apps = fiveApps,
                            app = null,
                            video = ScreenPlace.Cast(target = "tv-2", name = "Bedroom TV", sentBySelf = false),
                            audio = ScreenSound(route = SoundRoute.OFF, on = ScreenPlace.Nowhere),
                            ended = null,
                        ),
                    isTelevision = true,
                ),
            )

        assertEquals(TV_PLAY_TILE_LIMIT, facts.tiles.size)
        assertEquals(ALL_APPS_TILE_ID, facts.tiles.last().id)
        assertTrue(facts.tiles.last().running)
        assertFalse(facts.showSoundHere)
        assertTrue(facts.showStop)
        assertTrue(facts.menuActions.isEmpty())
        assertEquals(PlayTileDestination.Here, facts.playsOn)
        assertTrue(facts.tailSoundOff)
    }

    @Test
    fun `TV lane with no remembered apps shows empty tiles and exact noAppsLine plus Connect or How to update fix`() {
        val notConnected =
            playCardFactsFor(
                PlayCardInput(
                    linkState = PlayCardLinkState.NOT_CONNECTED,
                    rememberedApps = emptyList(),
                    isTelevision = true,
                ),
            )
        assertTrue(notConnected.tiles.isEmpty())
        assertEquals(PlayCardFix.CONNECT, notConnected.fix)
        assertEquals(PlayCardNoAppsLine.PC_SESSION_DETAIL, notConnected.noAppsLine)

        val olderSatellite =
            playCardFactsFor(
                PlayCardInput(
                    linkState = PlayCardLinkState.ONLINE,
                    hostFeatures = v5Features,
                    rememberedApps = emptyList(),
                    isTelevision = true,
                ),
            )
        assertEquals(PlayCardStatus.NeedsSatellite, olderSatellite.status)
        assertTrue(olderSatellite.tiles.isEmpty())
        assertEquals(PlayCardFix.HOW_TO_UPDATE, olderSatellite.fix)
        assertEquals(PlayCardNoAppsLine.UPDATE_SATELLITE_TO_PLAY, olderSatellite.noAppsLine)

        val screenOff =
            playCardFactsFor(
                PlayCardInput(
                    linkState = PlayCardLinkState.ONLINE,
                    hostFeatures = v6Features,
                    grant = ScreenGrant(asked = true, granted = false, denyReason = ScreenGrant.DENY_DISABLED_BY_HOST),
                    rememberedApps = emptyList(),
                    isTelevision = true,
                ),
            )
        assertEquals(PlayCardStatus.ScreenOffOnPc, screenOff.status)
        assertTrue(screenOff.tiles.isEmpty())
        assertNull(screenOff.fix)
        assertEquals(PlayCardNoAppsLine.TURN_ON_SCREEN_IN_SATELLITE, screenOff.noAppsLine)

        val connecting =
            playCardFactsFor(
                PlayCardInput(
                    linkState = PlayCardLinkState.CONNECTING,
                    rememberedApps = emptyList(),
                    isTelevision = true,
                ),
            )
        assertTrue(connecting.tiles.isEmpty())
        assertNull(connecting.fix)
        assertNull(connecting.noAppsLine)
    }
}
