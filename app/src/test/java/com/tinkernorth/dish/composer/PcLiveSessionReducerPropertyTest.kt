// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.ActiveStreamInfo
import com.tinkernorth.dish.core.model.CurrentApp
import com.tinkernorth.dish.core.model.DisplaySourceInfo
import com.tinkernorth.dish.core.model.DriverVersionState
import com.tinkernorth.dish.core.model.MultiStreamMeta
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SessionSummaryInfo
import com.tinkernorth.dish.core.model.VirtualDisplayDriverInfo
import com.tinkernorth.dish.fakes.PropGen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcLiveSessionReducerPropertyTest {
    @Test
    fun `occupancy, otherActiveViewers, and primary-secondary actions satisfy all D-112 invariants over 2000 states`() {
        val rng = PropGen()
        val seed = rng.initialSeed

        for (step in 0 until 2_000) {
            val viewingHere = rng.nextBoolean()
            val state = if (rng.nextInt(15) == 0) null else randomPcScreenState(rng, step)
            val live = resolvePcLiveSession(state, viewingHere = viewingHere)
            val count = effectiveActiveStreamCountFor(state, viewingHere = viewingHere)
            assertLiveSessionInvariants(live, count, viewingHere, "seed=$seed step=$step")
        }
    }
}

private fun randomPcScreenState(
    rng: PropGen,
    step: Int,
): ScreenState {
    val multiSupported = rng.nextBoolean()
    val canSeparate = rng.nextBoolean()
    val video =
        when (rng.nextInt(5)) {
            0 -> ScreenPlace.Nowhere
            1 -> ScreenPlace.Here
            2 -> ScreenPlace.AnotherDevice
            3 -> ScreenPlace.Cast("cast:1", "Living Room TV", sentBySelf = true)
            else -> ScreenPlace.Cast("cast:2", "Bedroom TV", sentBySelf = false)
        }
    val sessions =
        List(rng.nextInt(3)) { idx ->
            SessionSummaryInfo(
                displayId = "disp:$idx",
                displayLabel = "Display $idx",
                activeAppId = if (rng.nextBoolean()) "game:$idx" else "desktop",
                activeAppName = if (rng.nextBoolean()) "Game $idx" else "Desktop",
                viewerCount = rng.nextInt(3),
                joinable = rng.nextBoolean(),
                isOwn = rng.nextBoolean(),
                includesCast = rng.nextInt(6) == 0,
                castTargetName = if (rng.nextBoolean()) "Cast TV" else null,
            )
        }
    val displays =
        List(rng.nextInt(3)) { i -> DisplaySourceInfo("phys:$i", "Mon $i", active = rng.nextBoolean(), attachCount = rng.nextInt(3)) }
    val streams =
        List(rng.nextInt(3)) { i -> ActiveStreamInfo(i.toLong() + 1L, "dev-$i", "Dev $i", "phys:0", "Mon 0") }
    return ScreenState(
        epoch = step.toLong(),
        apps =
            listOf(
                ScreenApp("desktop", ScreenAppKind.DESKTOP, "Desktop", running = true),
                ScreenApp("game:0", ScreenAppKind.OTHER, "Game 0", running = rng.nextBoolean()),
            ),
        app = if (rng.nextBoolean()) CurrentApp("desktop", starting = false) else null,
        video = video,
        multiStream =
            MultiStreamMeta(
                supported = multiSupported,
                callerRole = if (rng.nextBoolean()) "admin" else "guest",
                canStartSeparateScreen = canSeparate,
                activeStreamCount = rng.nextInt(5),
                virtualDisplayDriver =
                    VirtualDisplayDriverInfo(
                        available = canSeparate,
                        versionState = if (canSeparate) DriverVersionState.CURRENT else DriverVersionState.OUTDATED,
                        maxVirtualDisplays = 4,
                        activeVirtualDisplays = 0,
                    ),
            ),
        streams = streams,
        displays = displays,
        sessions = sessions,
    )
}

private fun assertLiveSessionInvariants(
    live: PcLiveSessionState,
    count: Int,
    viewingHere: Boolean,
    ctx: String,
) {
    assertEquals("$ctx count", count, live.effectiveStreamCount)
    assertTrue("$ctx non-negative", live.effectiveStreamCount >= 0)
    assertTrue("$ctx other non-negative", live.otherActiveViewers >= 0)
    if (viewingHere) {
        assertTrue("$ctx viewingHere >= 1", live.effectiveStreamCount >= 1)
        assertEquals("$ctx viewingHere primary", PcLiveActionKind.RETURN_TO_STREAM, live.primaryAction)
        assertEquals("$ctx viewingHere secondary", PcLiveActionKind.LEAVE_STREAM, live.secondaryAction)
        assertFalse("$ctx hasActiveOtherStream", live.hasActiveOtherStream)
        return
    }
    assertEquals("$ctx other == effective", live.effectiveStreamCount, live.otherActiveViewers)
    assertEquals("$ctx hasActiveOtherStream", live.effectiveStreamCount > 0, live.hasActiveOtherStream)
    assertNotViewingHereActions(live, ctx)
}

private fun assertNotViewingHereActions(
    live: PcLiveSessionState,
    ctx: String,
) {
    when {
        live.castingElsewhere -> assertEquals("$ctx cast primary", PcLiveActionKind.OPEN_REMOTE, live.primaryAction)
        live.effectiveStreamCount == 0 -> {
            assertEquals("$ctx idle primary", PcLiveActionKind.PLAY, live.primaryAction)
            assertNull("$ctx idle secondary", live.secondaryAction)
        }
        live.multiStreamSupported -> {
            assertEquals("$ctx multi primary", PcLiveActionKind.JOIN_STREAM, live.primaryAction)
            val expectedSec = if (live.canStartSeparateScreen) PcLiveActionKind.START_NEW_SCREEN else null
            assertEquals("$ctx multi secondary", expectedSec, live.secondaryAction)
        }
        else -> {
            assertEquals("$ctx single primary", PcLiveActionKind.PULL_TO_THIS_DEVICE, live.primaryAction)
            assertEquals("$ctx single secondary", PcLiveActionKind.LEAVE_STREAM, live.secondaryAction)
        }
    }
}
