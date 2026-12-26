// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CurrentApp
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.repository.RememberedScreenGrant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayCardFactsTest {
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
    private val granted = ScreenGrant(asked = true, granted = true)

    private val desktop = ScreenApp("desktop", ScreenAppKind.DESKTOP, "Desktop", running = false)
    private val steam = ScreenApp("steam", ScreenAppKind.STEAM_BIG_PICTURE, "Steam Big Picture", running = false)
    private val playnite = ScreenApp("playnite", ScreenAppKind.PLAYNITE, "Playnite", running = false)
    private val custom1 = ScreenApp("custom1", ScreenAppKind.OTHER, "Emulators", running = false)
    private val custom2 = ScreenApp("custom2", ScreenAppKind.OTHER, "Media center", running = false)
    private val threeApps = listOf(desktop, steam, playnite)

    private fun grantedInput(
        state: ScreenState = ScreenState(1, apps = threeApps),
        linkState: PlayCardLinkState = PlayCardLinkState.ONLINE,
        features: HostFeatureSet? = v6Features,
        holdsViewer: Boolean = true,
        localEnding: EndedViewing? = null,
        pendingPlay: Boolean = false,
    ) = PlayCardInput(
        linkState = linkState,
        hostFeatures = features,
        grant = granted,
        state = state,
        holdsViewer = holdsViewer,
        rememberedApps = threeApps,
        localPictureEnding = localEnding,
        pendingTilePlay = pendingPlay,
    )

    // ----- Covering states A1..A33 (phone/tablet) -----

    @Test
    fun `A1 ready Desktop alone has one tile, no actions, Ready status`() {
        val f = playCardFactsFor(grantedInput(ScreenState(1, apps = listOf(desktop))))
        assertEquals(PlayCardStatus.Ready, f.status)
        assertEquals(1, f.tiles.size)
        assertEquals(ScreenAppKind.DESKTOP, f.tiles.single().kind)
        assertFalse(f.showSoundHere)
        assertFalse(f.showStop)
        assertNull(f.fix)
        assertEquals(listOf(PlayCardMenuAction.OPEN), f.menuActions)
    }

    @Test
    fun `A2 ready three apps and A3 one app running keep order and put dot only on running non-Desktop`() {
        val a2 = playCardFactsFor(grantedInput(ScreenState(1, apps = threeApps)))
        assertEquals(PlayCardStatus.Ready, a2.status)
        assertEquals(listOf("desktop", "steam", "playnite"), a2.tiles.map { it.id })
        assertTrue(a2.tiles.none { it.running })

        val runningApps = listOf(desktop.copy(running = true), steam.copy(running = true), playnite)
        val a3 = playCardFactsFor(grantedInput(ScreenState(1, apps = runningApps)))
        assertEquals(PlayCardStatus.Ready, a3.status)
        assertEquals(listOf("desktop", "steam", "playnite"), a3.tiles.map { it.id })
        // Desktop never carries the running dot even if the PC reports running=true.
        assertEquals(listOf(false, true, false), a3.tiles.map { it.running })
    }

    @Test
    fun `A4 starting on a TV shows Starting status while keeping Sound here and Stop live`() {
        val state =
            ScreenState(
                epoch = 2,
                apps = threeApps,
                app = CurrentApp("steam", starting = true),
                video = ScreenPlace.Cast("cast:1", "Living room TV"),
                audio = ScreenSound(ScreenPlace.Cast("cast:1", "Living room TV"), SoundRoute.WITH_THE_PICTURE),
            )
        val f = playCardFactsFor(grantedInput(state))
        assertEquals(PlayCardStatus.Starting, f.status)
        assertTrue(f.showSoundHere)
        assertTrue(f.soundEnabled)
        assertTrue(f.showStop)
        assertTrue(f.stopEnabled)
        assertEquals(listOf(false, true, false), f.tiles.map { it.selected })
        assertEquals(PlayTileDestination.Tv("Living room TV"), f.playsOn)
    }

    @Test
    fun `A5 on another device and A6 with sound here`() {
        val a5State =
            ScreenState(
                epoch = 2,
                apps = listOf(desktop, steam.copy(running = true), playnite),
                app = CurrentApp("steam", starting = false),
                video = ScreenPlace.AnotherDevice,
                audio = ScreenSound(ScreenPlace.AnotherDevice, SoundRoute.WITH_THE_PICTURE),
            )
        val a5 = playCardFactsFor(grantedInput(a5State))
        assertEquals(PlayCardStatus.OnAnotherDevice, a5.status)
        assertTrue(a5.showSoundHere)
        assertFalse(a5.soundOn)
        assertEquals(PlaySoundSpeaker.PLAIN, a5.soundSpeaker)
        assertTrue(a5.showStop)
        assertEquals(PlayTileDestination.AnotherDevice, a5.playsOn)
        assertEquals(
            listOf(PlayCardMenuAction.OPEN, PlayCardMenuAction.SHOW_HERE, PlayCardMenuAction.SOUND_HERE, PlayCardMenuAction.STOP),
            a5.menuActions,
        )

        val a6State = a5State.copy(audio = ScreenSound(ScreenPlace.Here, SoundRoute.ONE_DEVICE))
        val a6 = playCardFactsFor(grantedInput(a6State))
        assertEquals(PlayCardStatus.OnAnotherDevice, a6.status)
        assertTrue(a6.soundOn)
        assertEquals(PlaySoundSpeaker.WAVES, a6.soundSpeaker)
    }

    @Test
    fun `A7 on a named TV carries TV name and Sound here plus Stop`() {
        val state =
            ScreenState(
                epoch = 2,
                apps = threeApps,
                app = CurrentApp("desktop", starting = false),
                video = ScreenPlace.Cast("cast:1", "Living room TV"),
                audio = ScreenSound(ScreenPlace.Cast("cast:1", "Living room TV"), SoundRoute.WITH_THE_PICTURE),
            )
        val f = playCardFactsFor(grantedInput(state))
        assertEquals(PlayCardStatus.OnTv("Living room TV"), f.status)
        assertTrue(f.showSoundHere)
        assertTrue(f.showStop)
        assertFalse(f.tailSoundOff)
    }

    @Test
    fun `A8 A10 A11 A12 A13 picture endings map when picture is nowhere and never hide an elsewhere picture`() {
        val cases =
            listOf(
                EndReason.APP_EXITED to PlayCardStatus.AppClosed,
                EndReason.CLOSED to PlayCardStatus.AppClosed,
                EndReason.STOPPED to PlayCardStatus.Stopped,
                EndReason.DISABLED_BY_HOST to PlayCardStatus.Stopped,
                EndReason.LAUNCH_FAILED to PlayCardStatus.CouldntStart,
                EndReason.CAPTURE_FAILED to PlayCardStatus.CouldntShow,
                EndReason.ENCODER_FAILED to PlayCardStatus.CouldntShow,
                EndReason.VIEWER_FAILED to PlayCardStatus.CouldntShow,
                EndReason.VIEWER_LOST to PlayCardStatus.PictureConnectionLost,
                EndReason.SESSION_CLOSED to PlayCardStatus.PictureConnectionLost,
            )
        for ((reason, expected) in cases) {
            val state =
                ScreenState(
                    epoch = 3,
                    apps = threeApps,
                    ended = EndedViewing(reason, EndedPart.PICTURE, "steam", 3),
                )
            assertEquals("reason=$reason", expected, playCardFactsFor(grantedInput(state)).status)
        }

        // An ending NEVER hides where the picture is (including takeover).
        val takeover =
            ScreenState(
                epoch = 3,
                apps = threeApps,
                video = ScreenPlace.AnotherDevice,
                ended = EndedViewing(EndReason.TAKEN_OVER, EndedPart.PICTURE, "steam", 3),
            )
        assertEquals(PlayCardStatus.OnAnotherDevice, playCardFactsFor(grantedInput(takeover)).status)

        // Takeover when picture is nowhere reads Ready (never its own status).
        val takeoverNowhere = takeover.copy(video = ScreenPlace.Nowhere)
        assertEquals(PlayCardStatus.Ready, playCardFactsFor(grantedInput(takeoverNowhere)).status)

        // Shutdown & restarted say nothing of their own on the card.
        val restarted = ScreenState(3, apps = threeApps, ended = EndedViewing(EndReason.RESTARTED, EndedPart.PICTURE, "steam", 3))
        assertEquals(PlayCardStatus.Ready, playCardFactsFor(grantedInput(restarted)).status)
        val shutdown = ScreenState(3, apps = threeApps, ended = EndedViewing(EndReason.SHUTDOWN, EndedPart.PICTURE, "steam", 3))
        assertEquals(PlayCardStatus.Ready, playCardFactsFor(grantedInput(shutdown)).status)

        // Sound endings NEVER appear on the card.
        val soundEnd = ScreenState(3, apps = threeApps, ended = EndedViewing(EndReason.VIEWER_LOST, EndedPart.SOUND, "steam", 3))
        assertEquals(PlayCardStatus.Ready, playCardFactsFor(grantedInput(soundEnd)).status)

        // Unknown ended.what (null) says nothing on the card.
        val unknownWhat = ScreenState(3, apps = threeApps, ended = EndedViewing(EndReason.STOPPED, null, "steam", 3))
        assertEquals(PlayCardStatus.Ready, playCardFactsFor(grantedInput(unknownWhat)).status)
    }

    @Test
    fun `A9 Not connected, A26 Connecting, and A33 Starting after tile press keep tiles live with no fix`() {
        val a9 = playCardFactsFor(PlayCardInput(PlayCardLinkState.NOT_CONNECTED, rememberedApps = threeApps))
        assertEquals(PlayCardStatus.NotConnected, a9.status)
        assertTrue(a9.tilesEnabled)
        assertNull(a9.fix)
        assertFalse(a9.showSoundHere)
        assertFalse(a9.showStop)

        val a26 = playCardFactsFor(PlayCardInput(PlayCardLinkState.CONNECTING, rememberedApps = threeApps))
        assertEquals(PlayCardStatus.Connecting, a26.status)
        assertTrue(a26.tilesEnabled)
        assertNull(a26.fix)

        val a33 = playCardFactsFor(PlayCardInput(PlayCardLinkState.CONNECTING, rememberedApps = threeApps, pendingTilePlay = true))
        assertEquals(PlayCardStatus.Starting, a33.status)
        assertTrue(a33.tilesEnabled)
        assertTrue(a33.tiles.none { it.selected })
        assertNull(a33.fix)

        val a33FromNotConnected =
            playCardFactsFor(PlayCardInput(PlayCardLinkState.NOT_CONNECTED, rememberedApps = threeApps, pendingTilePlay = true))
        assertEquals(PlayCardStatus.Starting, a33FromNotConnected.status)
        assertTrue(a33FromNotConnected.tilesEnabled)
    }

    @Test
    fun `A14 Stopped responding and A25 Stopped responding on TV disable tiles and keep actions disabled`() {
        val a14 = playCardFactsFor(grantedInput(ScreenState(1, apps = threeApps), linkState = PlayCardLinkState.STOPPED_RESPONDING))
        assertEquals(PlayCardStatus.StoppedResponding, a14.status)
        assertFalse(a14.tilesEnabled)
        assertNull(a14.fix)
        assertFalse(a14.showSoundHere)
        assertFalse(a14.showStop)

        val tvState =
            ScreenState(
                epoch = 2,
                apps = threeApps,
                app = CurrentApp("steam", starting = false),
                video = ScreenPlace.Cast("cast:1", "Living room TV"),
                audio = ScreenSound(ScreenPlace.Cast("cast:1", "Living room TV"), SoundRoute.WITH_THE_PICTURE),
            )
        val a25 = playCardFactsFor(grantedInput(tvState, linkState = PlayCardLinkState.STOPPED_RESPONDING))
        assertEquals(PlayCardStatus.StoppedResponding, a25.status)
        assertFalse(a25.tilesEnabled)
        assertTrue(a25.showSoundHere)
        assertFalse(a25.soundEnabled)
        assertTrue(a25.showStop)
        assertFalse(a25.stopEnabled)
        assertNull(a25.fix)
        assertEquals(listOf(PlayCardMenuAction.OPEN), a25.menuActions)
    }

    @Test
    fun `A15 five apps shows first two plus All apps carrying hidden running and selected marks`() {
        val apps =
            listOf(
                desktop,
                steam,
                playnite,
                custom1.copy(running = true),
                custom2,
            )
        val state =
            ScreenState(
                epoch = 2,
                apps = apps,
                app = CurrentApp("custom1", starting = false),
                video = ScreenPlace.AnotherDevice,
            )
        val f = playCardFactsFor(grantedInput(state))
        assertEquals(3, f.tiles.size)
        assertEquals(listOf("desktop", "steam", ALL_APPS_TILE_ID), f.tiles.map { it.id })
        assertTrue(f.tiles[2].isAllApps)
        assertTrue(f.tiles[2].running)
        assertTrue(f.tiles[2].selected)
        assertEquals(5, f.totalAppCount)
    }

    @Test
    fun `A16 unknown app kind preserves PC name`() {
        val f = playCardFactsFor(grantedInput(ScreenState(1, apps = listOf(desktop, custom1))))
        assertEquals(ScreenAppKind.OTHER, f.tiles[1].kind)
        assertEquals("Emulators", f.tiles[1].openName)
    }

    @Test
    fun `A17 Ready with sound here shows Sound here on alone and no Stop`() {
        val state =
            ScreenState(
                epoch = 2,
                apps = threeApps,
                video = ScreenPlace.Nowhere,
                audio = ScreenSound(ScreenPlace.Here, SoundRoute.ONE_DEVICE),
            )
        val f = playCardFactsFor(grantedInput(state))
        assertEquals(PlayCardStatus.Ready, f.status)
        assertTrue(f.showSoundHere)
        assertTrue(f.soundOn)
        assertEquals(PlaySoundSpeaker.WAVES, f.soundSpeaker)
        assertFalse(f.showStop)
        assertEquals(listOf(PlayCardMenuAction.OPEN, PlayCardMenuAction.SOUND_HERE), f.menuActions)
    }

    @Test
    fun `A18 two running one selected, A19 Desktop selected while app running, A20 closing app`() {
        val a18State =
            ScreenState(
                epoch = 2,
                apps = listOf(desktop, steam.copy(running = true), playnite.copy(running = true)),
                app = CurrentApp("playnite", starting = false),
                video = ScreenPlace.Cast("cast:1", "Living room TV"),
            )
        val a18 = playCardFactsFor(grantedInput(a18State))
        assertEquals(listOf(false, true, true), a18.tiles.map { it.running })
        assertEquals(listOf(false, false, true), a18.tiles.map { it.selected })

        val a19State = a18State.copy(app = CurrentApp("desktop", starting = false))
        val a19 = playCardFactsFor(grantedInput(a19State))
        assertEquals(listOf(false, true, true), a19.tiles.map { it.running })
        assertEquals(listOf(true, false, false), a19.tiles.map { it.selected })

        val a20State =
            ScreenState(
                epoch = 2,
                apps = listOf(desktop, steam.copy(running = true, closing = true), playnite),
                app = CurrentApp("steam", starting = false),
                video = ScreenPlace.AnotherDevice,
            )
        val a20 = playCardFactsFor(grantedInput(a20State))
        assertTrue(a20.tiles[1].running)
        assertTrue(a20.tiles[1].closing)
        assertTrue(a20.tiles[1].selected)
    }

    @Test
    fun `A21 Offline, A27 Connection lost, A28 Security identity changed, busy, pairing, update fixes`() {
        val a21 = playCardFactsFor(PlayCardInput(PlayCardLinkState.OFFLINE, rememberedApps = threeApps))
        assertEquals(PlayCardStatus.Offline, a21.status)
        assertFalse(a21.tilesEnabled)
        assertNull(a21.fix)

        val a27 = playCardFactsFor(PlayCardInput(PlayCardLinkState.CONNECTION_LOST, rememberedApps = threeApps))
        assertEquals(PlayCardStatus.PcConnectionLost, a27.status)
        assertFalse(a27.tilesEnabled)
        assertEquals(PlayCardFix.RECONNECT_NOW, a27.fix)
        assertTrue(a27.fix!!.filled)

        val a28 = playCardFactsFor(PlayCardInput(PlayCardLinkState.SECURITY_IDENTITY_CHANGED, rememberedApps = threeApps))
        assertEquals(PlayCardStatus.SecurityIdentityChanged, a28.status)
        assertFalse(a28.tilesEnabled)
        assertEquals(PlayCardFix.PAIR_AGAIN_TONAL, a28.fix)
        assertFalse(a28.fix!!.filled)
        assertEquals(listOf(PlayCardMenuAction.OPEN, PlayCardMenuAction.FIX), a28.menuActions)

        val busy = playCardFactsFor(PlayCardInput(PlayCardLinkState.PC_IS_BUSY, rememberedApps = threeApps))
        assertEquals(PlayCardFix.TRY_AGAIN, busy.fix)
        assertTrue(busy.fix!!.filled)

        val pairing = playCardFactsFor(PlayCardInput(PlayCardLinkState.NEEDS_PAIRING, rememberedApps = threeApps))
        assertEquals(PlayCardFix.PAIR_AGAIN_FILLED, pairing.fix)
        assertTrue(pairing.fix!!.filled)

        val satUpdate = playCardFactsFor(PlayCardInput(PlayCardLinkState.SATELLITE_UPDATE_NEEDED, rememberedApps = threeApps))
        assertEquals(PlayCardFix.HOW_TO_UPDATE, satUpdate.fix)
        assertFalse(satUpdate.fix!!.filled)

        val dishUpdate = playCardFactsFor(PlayCardInput(PlayCardLinkState.DISH_UPDATE_NEEDED, rememberedApps = threeApps))
        assertEquals(PlayCardFix.UPDATE_DISH, dishUpdate.fix)
        assertFalse(dishUpdate.fix!!.filled)
    }

    @Test
    fun `A22 Screen off, A23 Screen not supported, A24 Screen not available, and unknown refusal reason`() {
        val a22 =
            playCardFactsFor(
                PlayCardInput(
                    linkState = PlayCardLinkState.ONLINE,
                    hostFeatures = v6Features,
                    grant = ScreenGrant(asked = true, granted = false, denyReason = ScreenGrant.DENY_DISABLED_BY_HOST),
                    rememberedApps = threeApps,
                ),
            )
        assertEquals(PlayCardStatus.ScreenOffOnPc, a22.status)
        assertFalse(a22.tilesEnabled)
        assertFalse(a22.showSoundHere)

        val a23ByFeature =
            playCardFactsFor(
                PlayCardInput(
                    linkState = PlayCardLinkState.ONLINE,
                    hostFeatures = v6Features.copy(screen = false),
                    grant = ScreenGrant.NotAsked,
                    rememberedApps = threeApps,
                ),
            )
        assertEquals(PlayCardStatus.ScreenNotSupported, a23ByFeature.status)

        val a23ByGrant =
            playCardFactsFor(
                PlayCardInput(
                    linkState = PlayCardLinkState.ONLINE,
                    hostFeatures = v6Features,
                    grant = ScreenGrant(asked = true, granted = false, denyReason = ScreenGrant.DENY_NOT_SUPPORTED),
                    rememberedApps = threeApps,
                ),
            )
        assertEquals(PlayCardStatus.ScreenNotSupported, a23ByGrant.status)

        val a24 =
            playCardFactsFor(
                PlayCardInput(
                    linkState = PlayCardLinkState.ONLINE,
                    hostFeatures = v6Features,
                    grant = ScreenGrant(asked = true, granted = false, denyReason = ScreenGrant.DENY_BACKEND_UNAVAILABLE),
                    rememberedApps = threeApps,
                ),
            )
        assertEquals(PlayCardStatus.ScreenNotAvailable, a24.status)

        val unknownDeny =
            playCardFactsFor(
                PlayCardInput(
                    linkState = PlayCardLinkState.ONLINE,
                    hostFeatures = v6Features,
                    grant = ScreenGrant(asked = true, granted = false, denyReason = "someFutureReason"),
                    rememberedApps = threeApps,
                ),
            )
        assertEquals(PlayCardStatus.ScreenNotAvailable, unknownDeny.status)
    }

    @Test
    fun `A29 no sound supported disables only Sound here while Stop stays live`() {
        val state =
            ScreenState(
                epoch = 2,
                apps = threeApps,
                app = CurrentApp("steam", starting = false),
                video = ScreenPlace.AnotherDevice,
                audio = ScreenSound(ScreenPlace.Nowhere, SoundRoute.OFF),
            )
        val f = playCardFactsFor(grantedInput(state, features = v6Features.copy(sound = false)))
        assertTrue(f.showSoundHere)
        assertFalse(f.soundEnabled)
        assertTrue(f.soundDisabledByNoSound)
        assertFalse(f.silent)
        assertFalse(f.tailSoundOff)
        assertEquals(PlaySoundSpeaker.PLAIN, f.soundSpeaker)
        assertTrue(f.showStop)
        assertTrue(f.stopEnabled)
        assertEquals(listOf(PlayCardMenuAction.OPEN, PlayCardMenuAction.SHOW_HERE, PlayCardMenuAction.STOP), f.menuActions)
    }

    @Test
    fun `A32 sound off on TV shows tail Sound off, struck speaker, and Sound with the screen in menu`() {
        val state =
            ScreenState(
                epoch = 2,
                apps = threeApps,
                app = CurrentApp("desktop", starting = false),
                video = ScreenPlace.Cast("cast:1", "Living room TV"),
                audio = ScreenSound(ScreenPlace.Nowhere, SoundRoute.OFF),
            )
        val f = playCardFactsFor(grantedInput(state))
        assertEquals(PlayCardStatus.OnTv("Living room TV"), f.status)
        assertTrue(f.silent)
        assertTrue(f.tailSoundOff)
        assertEquals(PlaySoundSpeaker.STRUCK, f.soundSpeaker)
        assertEquals(
            listOf(
                PlayCardMenuAction.OPEN,
                PlayCardMenuAction.SHOW_HERE,
                PlayCardMenuAction.SOUND_HERE,
                PlayCardMenuAction.SOUND_WITH_SCREEN,
                PlayCardMenuAction.STOP,
            ),
            f.menuActions,
        )
    }

    @Test
    fun `unheld viewer for video self or audio self reads Ready with no actions`() {
        val unheldVideo =
            ScreenState(
                epoch = 2,
                apps = threeApps,
                app = CurrentApp("desktop", starting = false),
                video = ScreenPlace.Here,
                audio = ScreenSound(ScreenPlace.Here, SoundRoute.WITH_THE_PICTURE),
            )
        val fv = playCardFactsFor(grantedInput(unheldVideo, holdsViewer = false))
        assertEquals(PlayCardStatus.Ready, fv.status)
        assertFalse(fv.showSoundHere)
        assertFalse(fv.showStop)

        val unheldAudio =
            ScreenState(
                epoch = 2,
                apps = threeApps,
                video = ScreenPlace.Nowhere,
                audio = ScreenSound(ScreenPlace.Here, SoundRoute.ONE_DEVICE),
            )
        val fa = playCardFactsFor(grantedInput(unheldAudio, holdsViewer = false))
        assertEquals(PlayCardStatus.Ready, fa.status)
        assertFalse(fa.showSoundHere)
    }

    @Test
    fun `unknown audio route null reads as not silent and not sound here`() {
        val state =
            ScreenState(
                epoch = 2,
                apps = threeApps,
                video = ScreenPlace.AnotherDevice,
                audio = ScreenSound(ScreenPlace.Here, route = null),
            )
        val f = playCardFactsFor(grantedInput(state))
        assertFalse(f.soundHere)
        assertFalse(f.silent)
        assertEquals(PlaySoundSpeaker.PLAIN, f.soundSpeaker)
    }

    @Test
    fun `client-side local ending displays until cleared or superseded by newer server ending`() {
        val local = EndedViewing(EndReason.LAUNCH_FAILED, EndedPart.PICTURE, "gone", epoch = 5)
        val f1 = playCardFactsFor(grantedInput(ScreenState(5, apps = threeApps), localEnding = local))
        assertEquals(PlayCardStatus.CouldntStart, f1.status)

        val newerServer = EndedViewing(EndReason.APP_EXITED, EndedPart.PICTURE, "steam", epoch = 6)
        val f2 = playCardFactsFor(grantedInput(ScreenState(6, apps = threeApps, ended = newerServer), localEnding = local))
        assertEquals(PlayCardStatus.AppClosed, f2.status)
    }

    @Test
    fun `sound ended message table covers every sound ending and ignores picture or restart`() {
        assertEquals(
            SoundEndedMessage.ANOTHER_DEVICE_TOOK_THE_SOUND,
            soundEndedMessageFor(EndedViewing(EndReason.TAKEN_OVER, EndedPart.SOUND, null, 1)),
        )
        assertEquals(
            SoundEndedMessage.COULDNT_PLAY_THE_SOUND,
            soundEndedMessageFor(EndedViewing(EndReason.CAPTURE_FAILED, EndedPart.SOUND, null, 1)),
        )
        assertEquals(
            SoundEndedMessage.COULDNT_PLAY_THE_SOUND,
            soundEndedMessageFor(EndedViewing(EndReason.ENCODER_FAILED, EndedPart.SOUND, null, 1)),
        )
        assertEquals(
            SoundEndedMessage.COULDNT_PLAY_THE_SOUND,
            soundEndedMessageFor(EndedViewing(EndReason.VIEWER_FAILED, EndedPart.SOUND, null, 1)),
        )
        assertEquals(
            SoundEndedMessage.SOUND_CONNECTION_LOST,
            soundEndedMessageFor(EndedViewing(EndReason.VIEWER_LOST, EndedPart.SOUND, null, 1)),
        )
        assertEquals(
            SoundEndedMessage.SOUND_CONNECTION_LOST,
            soundEndedMessageFor(EndedViewing(EndReason.SESSION_CLOSED, EndedPart.SOUND, null, 1)),
        )
        assertEquals(
            SoundEndedMessage.SOUND_STOPPED,
            soundEndedMessageFor(EndedViewing(EndReason.STOPPED, EndedPart.SOUND, null, 1)),
        )
        assertEquals(
            SoundEndedMessage.SOUND_STOPPED,
            soundEndedMessageFor(EndedViewing(EndReason.DISABLED_BY_HOST, EndedPart.SOUND, null, 1)),
        )
        assertNull(soundEndedMessageFor(EndedViewing(EndReason.RESTARTED, EndedPart.SOUND, null, 1)))
        assertNull(soundEndedMessageFor(EndedViewing(EndReason.TAKEN_OVER, EndedPart.PICTURE, null, 1)))
    }

    @Test
    fun `leaving TV note follows sentBySelf for Forget and always notes stays for Disconnect`() {
        val tvSentBySelf = ScreenPlace.Cast("cast:1", "Living room TV", sentBySelf = true)
        val tvSentByOther = ScreenPlace.Cast("cast:1", "Living room TV", sentBySelf = false)
        assertEquals(LeavingTvNote.StaysOn("Living room TV"), leavingTvNoteFor(LeavingPcAct.DISCONNECT, tvSentBySelf))
        assertEquals(LeavingTvNote.StaysOn("Living room TV"), leavingTvNoteFor(LeavingPcAct.DISCONNECT, tvSentByOther))
        assertEquals(LeavingTvNote.AlsoStopsOn("Living room TV"), leavingTvNoteFor(LeavingPcAct.FORGET, tvSentBySelf))
        assertNull(leavingTvNoteFor(LeavingPcAct.FORGET, tvSentByOther))
        assertNull(leavingTvNoteFor(LeavingPcAct.DISCONNECT, ScreenPlace.AnotherDevice))
    }

    @Test
    fun `play card visibility survives restart when granted, stays on refusal during run, disappears next start`() {
        val grantedMem = RememberedScreenGrant("pc", granted = true)
        val deniedMem = RememberedScreenGrant("pc", granted = false, denyReason = ScreenGrant.DENY_DISABLED_BY_HOST)
        val refusedLive = ScreenGrant(asked = true, granted = false, denyReason = ScreenGrant.DENY_DISABLED_BY_HOST)

        assertTrue(shouldShowPlayCardFor(ScreenGrant.NotAsked, grantedMem, shownInThisRun = false))
        assertFalse(shouldShowPlayCardFor(ScreenGrant.NotAsked, deniedMem, shownInThisRun = false))
        assertFalse(shouldShowPlayCardFor(ScreenGrant.NotAsked, null, shownInThisRun = false))
        // Card was shown this run -> PC turns switch off -> card stays for this run.
        assertTrue(shouldShowPlayCardFor(refusedLive, deniedMem, shownInThisRun = true))
        // Fresh launch after switch off -> card is gone.
        assertFalse(shouldShowPlayCardFor(refusedLive, deniedMem, shownInThisRun = false))
    }

    @Test
    fun `PC detail Screen row covers every state including Needs Satellite 2_6 and Allowed sub-status`() {
        val older =
            pcDetailScreenRowStatusFor(
                PlayCardInput(
                    linkState = PlayCardLinkState.ONLINE,
                    hostFeatures = v6Features.copy(protocolVersion = 5, screen = false),
                ),
            )
        assertEquals(PcDetailScreenRowStatus.NeedsSatellite, older)

        val allowedReady = pcDetailScreenRowStatusFor(grantedInput(ScreenState(1, apps = threeApps)))
        assertEquals(PcDetailScreenRowStatus.Allowed(cardStatus = null), allowedReady)

        val allowedEnding =
            pcDetailScreenRowStatusFor(
                grantedInput(
                    ScreenState(2, apps = threeApps, ended = EndedViewing(EndReason.APP_EXITED, EndedPart.PICTURE, "steam", 2)),
                ),
            )
        assertEquals(PcDetailScreenRowStatus.Allowed(cardStatus = PlayCardStatus.AppClosed), allowedEnding)

        val notConnStarting =
            pcDetailScreenRowStatusFor(PlayCardInput(PlayCardLinkState.NOT_CONNECTED, pendingTilePlay = true))
        assertEquals(PcDetailScreenRowStatus.NotAvailable(starting = true), notConnStarting)
    }

    @Test
    fun `picture figures use mono tabular middle-dot format`() {
        assertEquals("1920 × 1080 · 60 fps · 14 ms", formatPictureFigures(1920, 1080, 60, 14))
    }
}
