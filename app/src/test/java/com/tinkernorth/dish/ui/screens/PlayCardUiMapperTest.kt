// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.composer.PlayCardStatus
import com.tinkernorth.dish.composer.playCardFactsFor
import com.tinkernorth.dish.core.model.CastTarget
import com.tinkernorth.dish.core.model.CurrentApp
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.net.SATELLITE_VERSION_FOR_SCREEN
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.Viewing
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishTone
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayCardUiMapperTest {
    private val context: Context = stubPlayContext()
    private val desktop = ScreenApp(id = "desktop", kind = ScreenAppKind.DESKTOP, name = "Desktop", running = false)
    private val steam = ScreenApp(id = "steam", kind = ScreenAppKind.STEAM_BIG_PICTURE, name = "Steam Big Picture", running = true)
    private val playnite = ScreenApp(id = "playnite", kind = ScreenAppKind.PLAYNITE, name = "Playnite", running = false)
    private val retro = ScreenApp(id = "retro", kind = ScreenAppKind.OTHER, name = "RetroArch", running = false)
    private val granted = ScreenGrant(asked = true, granted = true)
    private val v6Features = HostFeatureSet.SATELLITE_DEFAULT.copy(protocolVersion = 6, screen = true, sound = true)
    private val v5Features = HostFeatureSet.SATELLITE_DEFAULT.copy(protocolVersion = 5, screen = false, sound = false)

    private fun knownRow(
        live: LinkState = LinkState.Connected,
        label: String = "Desk PC",
        detail: String = "192.168.1.42",
        closedByThePerson: Boolean = false,
        identityChanged: Boolean = false,
    ): SatelliteRow.Known =
        SatelliteRow.Known(
            summary =
                ConnectionSummary(
                    id = "sat-1",
                    kind = ConnectionKind.SATELLITE,
                    label = label,
                    detail = detail,
                    live = live,
                    boundSlotIds = emptyList(),
                    closedByThePerson = closedByThePerson,
                ),
            identityChanged = identityChanged,
        )

    @Test
    fun `play card builds spoken card label, TV status prefix with Sound off tail, and spoken tile labels`() {
        val state =
            ScreenState(
                epoch = 3L,
                apps = listOf(desktop, steam, playnite, retro),
                app = CurrentApp(id = "steam", starting = false),
                video = ScreenPlace.Cast(target = "tv-1", name = "Living Room TV", sentBySelf = true),
                audio = ScreenSound(on = ScreenPlace.Nowhere, route = SoundRoute.OFF),
            )
        val screen = PcScreen(grant = granted, state = state)
        val ui =
            playCardUiFor(
                context = context,
                row = knownRow(),
                screen = screen,
                hostFeatures = v6Features,
                rememberedApps = emptyList(),
                localPictureEnding = null,
                pendingTilePlay = false,
            )

        assertEquals("Play, Desk PC, Satellite, 192.168.1.42, On Living Room TV, Sound off", ui.spokenCardLabel)
        assertEquals("On", ui.statusPrefix)
        assertEquals("Living Room TV", ui.statusDeviceName)
        assertEquals("Sound off", ui.statusTailMuted)
        assertEquals(DishMarkKind.DOT, ui.status.mark)
        assertEquals(DishTone.SUCCESS, ui.status.tone)
        assertEquals(3, ui.tiles.size)
        assertEquals("Play Steam Big Picture on Desk PC, shown on Living Room TV", ui.tiles[1].spokenLabel)
        assertEquals("Running", ui.tiles[1].spokenState)
        assertTrue(ui.tiles[2].isAllApps)
        assertEquals("All apps", ui.tiles[2].spokenLabel)
        assertNotNull(ui.soundAction)
        assertEquals(R.drawable.ic_sound_off, ui.soundAction?.iconRes)
        assertNotNull(ui.stopAction)
    }

    @Test
    fun `play card context menu exposes Show here, Sound here, and adds Sound with the screen when silent`() {
        val tv = ScreenPlace.Cast(target = "tv-1", name = "Living Room TV", sentBySelf = true)
        val tvState =
            ScreenState(
                epoch = 1L,
                apps = listOf(desktop, steam),
                app = CurrentApp(id = "steam", starting = false),
                video = tv,
                audio = ScreenSound(on = tv, route = SoundRoute.WITH_THE_PICTURE),
            )
        assertEquals(
            listOf(MENU_PLAY_OPEN, MENU_PLAY_SHOW_HERE, MENU_PLAY_SOUND_HERE, MENU_PLAY_STOP),
            menuIdsFor(PcScreen(grant = granted, state = tvState)),
        )

        val soundHereState = tvState.copy(audio = ScreenSound(on = ScreenPlace.Here, route = SoundRoute.ONE_DEVICE))
        val viewingSound = Viewing(streamId = 1L, picture = null, sound = true)
        assertEquals(
            listOf(MENU_PLAY_OPEN, MENU_PLAY_SHOW_HERE, MENU_PLAY_SOUND_HERE, MENU_PLAY_STOP),
            menuIdsFor(PcScreen(grant = granted, state = soundHereState, viewing = viewingSound)),
        )

        val silentState = tvState.copy(audio = ScreenSound(on = ScreenPlace.Nowhere, route = SoundRoute.OFF))
        assertEquals(
            listOf(MENU_PLAY_OPEN, MENU_PLAY_SHOW_HERE, MENU_PLAY_SOUND_HERE, MENU_PLAY_SOUND_WITH_SCREEN, MENU_PLAY_STOP),
            menuIdsFor(PcScreen(grant = granted, state = silentState)),
        )
    }

    private fun menuIdsFor(screen: PcScreen): List<String> =
        resolvePlayCardMenuItems(
            context,
            playCardFactsFor(
                playCardInputFor(
                    row = knownRow(),
                    screen = screen,
                    hostFeatures = v6Features,
                    rememberedApps = emptyList(),
                    localPictureEnding = null,
                    pendingTilePlay = false,
                ),
            ),
        ).map { it.id }

    @Test
    fun `PC detail Screen and sound shows Needs Satellite 2_6 for older hosts`() {
        val base = samplePcDetailBase()
        val oldPc =
            base.withScreenAndSound(
                context = context,
                input =
                    PcScreenAndSoundInput(
                        row = knownRow(),
                        screen = PcScreen(grant = ScreenGrant.NotAsked),
                        hostFeatures = v5Features,
                        rememberedApps = emptyList(),
                        localPictureEnding = null,
                        pendingTilePlay = false,
                        showOnPickerOpen = false,
                        searchingTvs = false,
                        castTargets = emptyList(),
                        removedCastTargetIds = emptySet(),
                        viewerStatus = null,
                        scrollToScreenAndSoundToken = 0,
                    ),
            )
        assertEquals("Needs Satellite $SATELLITE_VERSION_FOR_SCREEN or later", oldPc.screenAndSound?.screenLabel)
        assertFalse(oldPc.screenAndSound?.allowed == true)
    }

    @Test
    fun `PC detail shows Disconnect TV note and Forget note gated by sentBySelf`() {
        val base = samplePcDetailBase()
        val tv = ScreenPlace.Cast(target = "tv-1", name = "Living Room TV", sentBySelf = true)
        val sentBySelfState =
            ScreenState(
                epoch = 2L,
                apps = listOf(desktop, steam),
                app = CurrentApp(id = "steam", starting = false),
                video = tv,
                audio = ScreenSound(on = tv, route = SoundRoute.WITH_THE_PICTURE),
            )
        val selfCastDetail =
            base.withScreenAndSound(
                context = context,
                input =
                    sampleDetailInput(
                        screen = PcScreen(grant = granted, state = sentBySelfState),
                        showOnPickerOpen = true,
                        castTargets =
                            listOf(
                                CastTarget("tv-1", "Living Room TV", "Google TV"),
                                CastTarget("tv-2", "Bedroom TV", "Chromecast"),
                            ),
                        removedCastTargetIds = setOf("tv-2"),
                        scrollToken = 2,
                    ),
            )
        assertEquals("The screen stays on Living Room TV.", selfCastDetail.disconnectTvStaysNote)
        assertEquals("Also stops the screen on Living Room TV.", selfCastDetail.forgetAlsoStopsTvNote)
        assertEquals(listOf("tv-1"), selfCastDetail.screenAndSound?.castTargets?.map { it.id })
        assertEquals(2, selfCastDetail.scrollToScreenAndSoundToken)

        val otherCastState = sentBySelfState.copy(video = tv.copy(sentBySelf = false))
        val otherCastDetail =
            base.withScreenAndSound(
                context = context,
                input = sampleDetailInput(screen = PcScreen(grant = granted, state = otherCastState)),
            )
        assertEquals("The screen stays on Living Room TV.", otherCastDetail.disconnectTvStaysNote)
        assertNull(otherCastDetail.forgetAlsoStopsTvNote)
    }

    private fun sampleDetailInput(
        screen: PcScreen,
        showOnPickerOpen: Boolean = false,
        castTargets: List<CastTarget> = emptyList(),
        removedCastTargetIds: Set<String> = emptySet(),
        scrollToken: Int = 0,
    ): PcScreenAndSoundInput =
        PcScreenAndSoundInput(
            row = knownRow(),
            screen = screen,
            hostFeatures = v6Features,
            rememberedApps = emptyList(),
            localPictureEnding = null,
            pendingTilePlay = false,
            showOnPickerOpen = showOnPickerOpen,
            searchingTvs = false,
            castTargets = castTargets,
            removedCastTargetIds = removedCastTargetIds,
            viewerStatus = null,
            scrollToScreenAndSoundToken = scrollToken,
        )

    @Test
    fun `playCardLinkStateFor maps Saved closedByThePerson to NOT_CONNECTED and Saved untouched to OFFLINE`() {
        assertEquals(PlayCardLinkState.NOT_CONNECTED, playCardLinkStateFor(knownRow(live = LinkState.Saved, closedByThePerson = true)))
        assertEquals(PlayCardLinkState.OFFLINE, playCardLinkStateFor(knownRow(live = LinkState.Saved, closedByThePerson = false)))
        assertEquals(
            PlayCardLinkState.SECURITY_IDENTITY_CHANGED,
            playCardLinkStateFor(knownRow(live = LinkState.Saved, identityChanged = true)),
        )
    }

    private fun samplePcDetailBase(): PcDetailUi =
        PcDetailUi(
            id = "sat-1",
            name = "Desk PC",
            kindLabel = "Satellite",
            address = "192.168.1.42",
            status = playStatusUiFor(context, PlayCardStatus.Ready),
            sessionSummary = "",
            pointerSummary = "",
            ownSlots = 0,
            otherSlots = 0,
            maxSlots = 4,
            showSlotMeter = false,
            boundControllerNames = emptyList(),
        )

    private fun stubPlayContext(): Context =
        mockk(relaxed = true) {
            every { getString(R.string.dish_satellite) } returns "Satellite"
            every { getString(R.string.dish_play) } returns "Play"
            every { getString(R.string.dish_desktop) } returns "Desktop"
            every { getString(R.string.dish_all_apps) } returns "All apps"
            every { getString(R.string.dish_sound_here) } returns "Sound here"
            every { getString(R.string.dish_sound_with_the_screen) } returns "Sound with the screen"
            every { getString(R.string.dish_sound_off) } returns "Sound off"
            every { getString(R.string.dish_sound_not_supported) } returns "Sound not supported"
            every { getString(R.string.dish_stop) } returns "Stop"
            every { getString(R.string.dish_open) } returns "Open"
            every { getString(R.string.dish_show_here) } returns "Show here"
            every { getString(R.string.dish_running) } returns "Running"
            every { getString(R.string.dish_closing) } returns "Closing…"
            every { getString(R.string.dish_ready) } returns "Ready"
            every { getString(R.string.dish_allowed) } returns "Allowed"
            every { getString(R.string.dish_off) } returns "Off"
            every { getString(R.string.dish_this_phone) } returns "This phone"
            every { getString(R.string.dish_on_another_device) } returns "On another device"
            every { getString(R.string.dish_on_s, any()) } answers { "On ${secondArg<Array<Any>>()[0]}" }
            every { getString(R.string.dish_play_s_on_s, any(), any()) } answers {
                val args = secondArg<Array<Any>>()
                "Play ${args[0]} on ${args[1]}"
            }
            every { getString(R.string.dish_play_s_on_s_shown_on_s, any(), any(), any()) } answers {
                val args = secondArg<Array<Any>>()
                "Play ${args[0]} on ${args[1]}, shown on ${args[2]}"
            }
            every { getString(R.string.dish_play_s_on_s_shown_on_another_device, any(), any()) } answers {
                val args = secondArg<Array<Any>>()
                "Play ${args[0]} on ${args[1]}, shown on another device"
            }
            every { getString(R.string.dish_needs_satellite_v_or_later, any()) } answers {
                "Needs Satellite ${secondArg<Array<Any>>()[0]} or later"
            }
            every { getString(R.string.dish_the_screen_stays_on_s, any()) } answers {
                "The screen stays on ${secondArg<Array<Any>>()[0]}."
            }
            every { getString(R.string.dish_also_stops_the_screen_on_s, any()) } answers {
                "Also stops the screen on ${secondArg<Array<Any>>()[0]}."
            }
        }
}
