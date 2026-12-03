// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.AwayNumbers
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.source.system.StoppedInBackground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainScreenFactsTest {
    private fun summary(live: LinkState) =
        ConnectionSummary(
            id = "s:${live.name}",
            kind = ConnectionKind.SATELLITE,
            label = "PC",
            detail = "",
            live = live,
            boundSlotIds = emptyList(),
        )

    @Test
    fun `no connections reads tap to manage`() {
        assertEquals(ConnectionsSummary.TapToManage, connectionsSummary(emptyList()))
    }

    @Test
    fun `remembered hosts with none online are counted as remembered`() {
        val summary = connectionsSummary(listOf(summary(LinkState.Saved), summary(LinkState.Connecting)))
        assertEquals(ConnectionsSummary.Remembered(totalCount = 2), summary)
    }

    @Test
    fun `online hosts read as x of y`() {
        val summary = connectionsSummary(listOf(summary(LinkState.Connected), summary(LinkState.Saved)))
        assertEquals(ConnectionsSummary.ConnectedOf(liveCount = 1, totalCount = 2), summary)
    }

    @Test
    fun `an unstable link is still online`() {
        assertEquals(
            ConnectionsSummary.ConnectedOf(liveCount = 1, totalCount = 1),
            connectionsSummary(listOf(summary(LinkState.Unstable))),
        )
    }

    @Test
    fun `a failed native load outranks the welcome gate`() {
        assertEquals(
            DashboardRedirect.NATIVE_UNAVAILABLE,
            dashboardRedirect(nativeLoadFailed = true, welcomeCompleted = false),
        )
        assertEquals(
            DashboardRedirect.NATIVE_UNAVAILABLE,
            dashboardRedirect(nativeLoadFailed = true, welcomeCompleted = true),
        )
    }

    @Test
    fun `a first run is sent to setup`() {
        assertEquals(DashboardRedirect.SETUP, dashboardRedirect(nativeLoadFailed = false, welcomeCompleted = false))
    }

    @Test
    fun `a welcomed user with native code stays on the dashboard`() {
        assertNull(dashboardRedirect(nativeLoadFailed = false, welcomeCompleted = true))
    }

    @Test
    fun `a stop that was Android's doing points at what usually prevents it`() {
        assertEquals(R.string.stopped_in_background_body_android, stoppedInBackgroundBodyFor(StoppedInBackground.BY_ANDROID))
    }

    @Test
    fun `a stop with no cause on record is told without one`() {
        assertEquals(R.string.stopped_in_background_body_unknown, stoppedInBackgroundBodyFor(StoppedInBackground.CAUSE_UNKNOWN))
    }

    @Test
    fun `a trip away with checks counted and no drop says the checks alone`() {
        val lines = awayLinesFor(AwayNumbers(minutes = 12, checksSent = 360, checksAnswered = 358, drops = 0))

        assertEquals(listOf(AwayLine.Checks(answered = 358, sent = 360)), lines)
    }

    @Test
    fun `a trip away on which the connection dropped says so after the checks`() {
        val lines = awayLinesFor(AwayNumbers(minutes = 12, checksSent = 360, checksAnswered = 300, drops = 2))

        assertEquals(listOf(AwayLine.Checks(answered = 300, sent = 360), AwayLine.Drops(2)), lines)
    }

    @Test
    fun `a host with no checks of Dish's to count is not said to have answered none`() {
        val lines = awayLinesFor(AwayNumbers(minutes = 12, checksSent = 0, checksAnswered = 0, drops = 1))

        assertEquals(listOf(AwayLine.Drops(1)), lines)
    }

    @Test
    fun `a trip away with nothing counted says only how long it was`() {
        assertEquals(emptyList<AwayLine>(), awayLinesFor(AwayNumbers(minutes = 12, checksSent = 0, checksAnswered = 0, drops = 0)))
    }

    @Test
    fun `a stop for memory is said as that`() {
        assertEquals(R.string.stopped_in_background_body_memory, stoppedInBackgroundBodyFor(StoppedInBackground.FOR_MEMORY))
    }

    @Test
    fun `the way to the app's settings is offered only where a setting there is the usual cause`() {
        assertTrue(offersAppSettingsFor(StoppedInBackground.BY_ANDROID))
        assertFalse(offersAppSettingsFor(StoppedInBackground.FOR_MEMORY))
        assertFalse(offersAppSettingsFor(StoppedInBackground.CAUSE_UNKNOWN))
    }
}
