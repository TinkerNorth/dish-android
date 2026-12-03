// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import android.content.pm.ServiceInfo
import android.os.Build
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.source.system.TileSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The streaming service's decisions, pure: what one snapshot asks of the service, what the
// notification says, which sessions stop-all reaches, and which foreground types each API holds.
class StreamingServiceDecisionsTest {
    private fun summary(
        id: String,
        kind: ConnectionKind,
        live: LinkState,
    ) = ConnectionSummary(
        id = id,
        kind = kind,
        label = id,
        detail = "",
        live = live,
        boundSlotIds = emptyList(),
    )

    private fun snapshot(
        streamingSlots: Int = 1,
        directClaims: Int = 0,
        micArmed: Boolean = false,
    ) = StreamingSnapshot(
        streamingSlots = streamingSlots,
        connections = emptyList(),
        directClaims = directClaims,
        micArmed = micArmed,
        micState = MicIndicatorState.HIDDEN,
    )

    @Test
    fun `no streaming slot and no held claim stops the service`() {
        assertEquals(RefreshAction.STOP, refreshActionFor(snapshot(streamingSlots = 0, directClaims = 0), micTypeHeld = false))
    }

    @Test
    fun `a pad waiting for its link keeps a running service up, so a link that re-keys does not stop it`() {
        val waiting = snapshot(streamingSlots = 0, directClaims = 0).copy(waitingSlots = 1)

        assertEquals(RefreshAction.NOTIFY, refreshActionFor(waiting, micTypeHeld = false))
    }

    @Test
    fun `the slots that wait are the ones waiting for their link, and none once streaming has stopped`() {
        val waiting = PlayState(presence = DishPresence.ON_SCREEN, waitingForTheLink = setOf("-1000", "7"))

        assertEquals(2, waitingSlotsFor(StreamingRun(running = true, presence = DishPresence.ON_SCREEN), waiting))
        assertEquals(0, waitingSlotsFor(StreamingRun(running = false, presence = DishPresence.OFF_SCREEN), waiting))
    }

    @Test
    fun `with Dish visible and nothing streaming a pad waiting for its link reads as reconnecting`() {
        assertEquals(StreamingBodyKind.RECONNECTING, streamingBodyKind(streamingSlots = 0, waitingSlots = 1))
    }

    @Test
    fun `with Dish visible a pad that streams beside one that waits reads as streaming`() {
        assertEquals(StreamingBodyKind.STREAMING, streamingBodyKind(streamingSlots = 1, waitingSlots = 1))
    }

    @Test
    fun `a held direct claim keeps the service up with nothing streaming`() {
        assertEquals(RefreshAction.NOTIFY, refreshActionFor(snapshot(streamingSlots = 0, directClaims = 1), micTypeHeld = false))
    }

    @Test
    fun `background play keeps the service up while it streams or waits for its host`() {
        val streamingAway = snapshot(streamingSlots = 0, directClaims = 0).copy(away = AwayPlay.STREAMING)
        val waitingAway = snapshot(streamingSlots = 0, directClaims = 0).copy(away = AwayPlay.RECONNECTING)

        assertEquals(RefreshAction.NOTIFY, refreshActionFor(streamingAway, micTypeHeld = false))
        assertEquals(RefreshAction.NOTIFY, refreshActionFor(waitingAway, micTypeHeld = false))
    }

    @Test
    fun `background play that idled out keeps the service only for a held claim`() {
        val idled = snapshot(streamingSlots = 0, directClaims = 0).copy(away = AwayPlay.IDLE_STOPPED)

        assertEquals(RefreshAction.STOP, refreshActionFor(idled, micTypeHeld = false))
        assertEquals(RefreshAction.NOTIFY, refreshActionFor(idled.copy(directClaims = 1), micTypeHeld = false))
    }

    @Test
    fun `with Dish visible there is no background play to speak of`() {
        val onScreen = StreamingRun(running = true, presence = DishPresence.ON_SCREEN)
        val tile = StreamingRun(running = true, presence = DishPresence.TILE)

        assertEquals(AwayPlay.NONE, awayPlayFor(onScreen, PlayState(playing = setOf(DIRECT_SLOT))))
        assertEquals(AwayPlay.NONE, awayPlayFor(tile, PlayState(playing = setOf(DIRECT_SLOT))))
    }

    @Test
    fun `off screen with a pad playing background play streams`() {
        assertEquals(AwayPlay.STREAMING, awayPlayFor(AWAY, PlayState(playing = setOf(DIRECT_SLOT))))
    }

    @Test
    fun `off screen with only a pad waiting for its link background play is reconnecting`() {
        assertEquals(AwayPlay.RECONNECTING, awayPlayFor(AWAY, PlayState(waitingForTheLink = setOf(DIRECT_SLOT))))
    }

    @Test
    fun `off screen after leaving paused the controllers there is no background play`() {
        val paused = StreamingRun(running = false, presence = DishPresence.OFF_SCREEN)

        assertEquals(AwayPlay.NONE, awayPlayFor(paused, PlayState(playing = setOf(DIRECT_SLOT))))
    }

    @Test
    fun `background play that stopped for want of input says so`() {
        val idled = StreamingRun(running = false, presence = DishPresence.OFF_SCREEN, idle = true)

        assertEquals(AwayPlay.IDLE_STOPPED, awayPlayFor(idled, PlayState(playing = setOf(DIRECT_SLOT))))
    }

    @Test
    fun `the slots that stream are the ones playing, and none once streaming has stopped`() {
        val play = PlayState(playing = setOf(DIRECT_SLOT, "7"))

        assertEquals(2, streamingSlotsFor(AWAY, play))
        assertEquals(0, streamingSlotsFor(StreamingRun.Stopped, play))
    }

    @Test
    fun `each state of background play has a body of its own`() {
        assertEquals(StreamingBodyKind.BACKGROUND, streamingBodyKind(streamingSlots = 1, waitingSlots = 0, away = AwayPlay.STREAMING))
        assertEquals(StreamingBodyKind.RECONNECTING, streamingBodyKind(streamingSlots = 0, waitingSlots = 1, away = AwayPlay.RECONNECTING))
        assertEquals(StreamingBodyKind.IDLE_STOPPED, streamingBodyKind(streamingSlots = 0, waitingSlots = 0, away = AwayPlay.IDLE_STOPPED))
    }

    @Test
    fun `the notification offers the tile while background play carries on, on a phone that floats`() {
        assertTrue(offersTheTileFromTheNotification(AwayPlay.STREAMING, FLOATS))
        assertTrue(offersTheTileFromTheNotification(AwayPlay.RECONNECTING, FLOATS))
    }

    @Test
    fun `the notification offers no tile to float once nothing carries on, or on a phone that cannot`() {
        assertFalse(offersTheTileFromTheNotification(AwayPlay.NONE, FLOATS))
        assertFalse(offersTheTileFromTheNotification(AwayPlay.IDLE_STOPPED, FLOATS))
        assertFalse(offersTheTileFromTheNotification(AwayPlay.STREAMING, NO_TILE))
    }

    @Test
    fun `arming the microphone re-declares the foreground types`() {
        assertEquals(RefreshAction.REDECLARE, refreshActionFor(snapshot(micArmed = true), micTypeHeld = false))
    }

    @Test
    fun `disarming the microphone re-declares them too`() {
        assertEquals(RefreshAction.REDECLARE, refreshActionFor(snapshot(micArmed = false), micTypeHeld = true))
    }

    @Test
    fun `an unchanged microphone type only repaints the notification`() {
        assertEquals(RefreshAction.NOTIFY, refreshActionFor(snapshot(micArmed = true), micTypeHeld = true))
    }

    @Test
    fun `stopping wins over a microphone flip when there is nothing to hold`() {
        val idleWithMicFlip = snapshot(streamingSlots = 0, directClaims = 0, micArmed = true)
        assertEquals(RefreshAction.STOP, refreshActionFor(idleWithMicFlip, micTypeHeld = false))
    }

    @Test
    fun `the primary label is the first connected link of any kind`() {
        val connections =
            listOf(
                summary("sat-a", ConnectionKind.SATELLITE, LinkState.Connecting),
                summary("bt-b", ConnectionKind.BLUETOOTH, LinkState.Connected),
                summary("sat-c", ConnectionKind.SATELLITE, LinkState.Connected),
            )
        assertEquals("bt-b", primaryLabelFor(connections))
    }

    @Test
    fun `no connected link means no primary label`() {
        assertNull(primaryLabelFor(listOf(summary("sat-a", ConnectionKind.SATELLITE, LinkState.Connecting))))
    }

    @Test
    fun `zero streaming slots reads as the usb hold body`() {
        assertEquals(StreamingBodyKind.USB_HOLD, streamingBodyKind(streamingSlots = 0, waitingSlots = 0))
    }

    @Test
    fun `one streaming slot reads as the streaming body`() {
        assertEquals(StreamingBodyKind.STREAMING, streamingBodyKind(streamingSlots = 1, waitingSlots = 0))
    }

    // A link that is faltering or on its way back would otherwise come back after Stop.
    @Test
    fun `stop-all closes every satellite and bluetooth link that is up or on its way back`() {
        val summaries =
            listOf(
                summary("sat-live", ConnectionKind.SATELLITE, LinkState.Connected),
                summary("sat-faltering", ConnectionKind.SATELLITE, LinkState.Unstable),
                summary("sat-linking", ConnectionKind.SATELLITE, LinkState.Connecting),
                summary("bt-live", ConnectionKind.BLUETOOTH, LinkState.Connected),
                summary("bt-acquiring", ConnectionKind.BLUETOOTH, LinkState.Connecting),
            )
        assertEquals(
            SessionsToStop(
                satelliteIds = listOf("sat-live", "sat-faltering", "sat-linking"),
                bluetoothIds = listOf("bt-live", "bt-acquiring"),
            ),
            sessionsToStop(summaries),
        )
    }

    @Test
    fun `stop-all leaves a link that is not up alone`() {
        val summaries =
            listOf(
                summary("sat-found", ConnectionKind.SATELLITE, LinkState.Found),
                summary("sat-saved", ConnectionKind.SATELLITE, LinkState.Saved),
                summary("sat-ready", ConnectionKind.SATELLITE, LinkState.Ready),
                summary("sat-stale", ConnectionKind.SATELLITE, LinkState.Stale),
                summary("bt-saved", ConnectionKind.BLUETOOTH, LinkState.Saved),
            )
        assertEquals(SessionsToStop(satelliteIds = emptyList(), bluetoothIds = emptyList()), sessionsToStop(summaries))
    }

    @Test
    fun `stop-all leaves a moonlight session alone`() {
        val summaries = listOf(summary("ml", ConnectionKind.MOONLIGHT, LinkState.Connected))
        assertEquals(SessionsToStop(satelliteIds = emptyList(), bluetoothIds = emptyList()), sessionsToStop(summaries))
    }

    @Test
    fun `an armed microphone is declared first and falls back to connected device only`() {
        assertEquals(
            listOf(ForegroundDeclaration.CONNECTED_DEVICE_AND_MICROPHONE, ForegroundDeclaration.CONNECTED_DEVICE_ONLY),
            foregroundDeclarationsFor(micArmed = true),
        )
    }

    @Test
    fun `an unarmed microphone never asks for the mic type`() {
        assertEquals(listOf(ForegroundDeclaration.CONNECTED_DEVICE_ONLY), foregroundDeclarationsFor(micArmed = false))
    }

    @Test
    fun `the fallback declaration carries no microphone`() {
        assertFalse(foregroundDeclarationsFor(micArmed = true).last().micArmed)
    }

    @Test
    fun `the named type bits are the platform's`() {
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE, FOREGROUND_TYPE_CONNECTED_DEVICE)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, FOREGROUND_TYPE_MICROPHONE)
    }

    @Test
    fun `no type at all is the platform's zero`() {
        assertEquals(0, FOREGROUND_TYPE_NONE)
    }

    @Test
    fun `from R an armed microphone adds its type`() {
        assertEquals(foregroundServiceTypes(micArmed = true), foregroundServiceTypesForThisApi(Build.VERSION_CODES.R, micArmed = true))
    }

    @Test
    fun `from R an unarmed session is connected device only`() {
        assertEquals(FOREGROUND_TYPE_CONNECTED_DEVICE, foregroundServiceTypesForThisApi(Build.VERSION_CODES.R, micArmed = false))
    }

    @Test
    fun `Q holds the connected-device type even with a microphone armed`() {
        assertEquals(FOREGROUND_TYPE_CONNECTED_DEVICE, foregroundServiceTypesForThisApi(Build.VERSION_CODES.Q, micArmed = true))
    }

    @Test
    fun `below Q there is no type to declare`() {
        assertEquals(FOREGROUND_TYPE_NONE, foregroundServiceTypesForThisApi(Build.VERSION_CODES.P, micArmed = true))
    }

    private companion object {
        const val DIRECT_SLOT = "-1000"
        val AWAY = StreamingRun(running = true, presence = DishPresence.OFF_SCREEN)
        val FLOATS = TileSupport(canFloat = true, floatsOnLeave = true)
        val NO_TILE = TileSupport(canFloat = false, floatsOnLeave = false)
    }
}
