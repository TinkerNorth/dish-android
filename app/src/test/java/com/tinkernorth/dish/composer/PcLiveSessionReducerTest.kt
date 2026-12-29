// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CurrentApp
import com.tinkernorth.dish.core.model.DisplaySourceInfo
import com.tinkernorth.dish.core.model.DriverVersionState
import com.tinkernorth.dish.core.model.MultiStreamMeta
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SeparateScreenReason
import com.tinkernorth.dish.core.model.SessionSummaryInfo
import com.tinkernorth.dish.core.model.VirtualDisplayDriverInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcLiveSessionReducerTest {
    private val re4 = ScreenApp("re4", ScreenAppKind.OTHER, "Resident Evil 4", running = true)

    @Test
    fun `Guest caller with empty privacy-filtered streams still detects Shield stream via sessions and displays`() {
        val guestState =
            ScreenState(
                epoch = 5,
                apps = listOf(re4),
                app = CurrentApp("re4", starting = false),
                video = ScreenPlace.AnotherDevice,
                multiStream =
                    MultiStreamMeta(
                        supported = true,
                        callerRole = "guest",
                        canStartSeparateScreen = true,
                        activeStreamCount = 1,
                        virtualDisplayDriver =
                            VirtualDisplayDriverInfo(
                                available = true,
                                versionState = DriverVersionState.CURRENT,
                                maxVirtualDisplays = 4,
                                activeVirtualDisplays = 0,
                            ),
                    ),
                streams = emptyList(), // privacy-filtered on GET /api/screen
                displays = listOf(DisplaySourceInfo("phys:0", "Display 1", active = true, attachCount = 1)),
                sessions =
                    listOf(
                        SessionSummaryInfo(
                            displayId = "phys:0",
                            displayLabel = "Display 1",
                            activeAppId = "re4",
                            activeAppName = "Resident Evil 4",
                            viewerCount = 1,
                            joinable = true,
                            isOwn = false,
                        ),
                    ),
            )
        val live = resolvePcLiveSession(guestState, viewingHere = false)
        assertEquals(1, live.effectiveStreamCount)
        assertTrue(live.hasActiveOtherStream)
        assertEquals("Resident Evil 4", live.activeAppName)
        assertEquals("phys:0", live.joinableDisplayId)
        assertEquals(PcLiveActionKind.JOIN_STREAM, live.primaryAction)
        assertEquals(PcLiveActionKind.START_NEW_SCREEN, live.secondaryAction)
        assertFalse(live.isAdmin)
    }

    @Test
    fun `Guest caller with outdated VDD hides Start new screen and carries driver_outdated reason`() {
        val state =
            ScreenState(
                epoch = 6,
                multiStream =
                    MultiStreamMeta(
                        supported = true,
                        callerRole = "guest",
                        canStartSeparateScreen = false,
                        separateScreenReason = SeparateScreenReason.DRIVER_OUTDATED,
                        activeStreamCount = 1,
                        virtualDisplayDriver =
                            VirtualDisplayDriverInfo(
                                available = true,
                                versionState = DriverVersionState.OUTDATED,
                                maxVirtualDisplays = 4,
                                activeVirtualDisplays = 0,
                            ),
                    ),
                sessions = listOf(SessionSummaryInfo("phys:0", "Display 1", viewerCount = 1, joinable = true)),
            )
        val live = resolvePcLiveSession(state, viewingHere = false)
        assertEquals(PcLiveActionKind.JOIN_STREAM, live.primaryAction)
        assertNull(live.secondaryAction)
        assertEquals(SeparateScreenReason.DRIVER_OUTDATED, live.separateScreenReason)
        assertFalse(state.multiStream!!.virtualDisplayDriver.canCreateVirtual)
    }

    @Test
    fun `newer VDD versionState is treated as ready (100-reconciled)`() {
        val vdd =
            VirtualDisplayDriverInfo(
                available = true,
                version = "2.1.0",
                bundledVersion = "2.0.0",
                versionState = DriverVersionState.NEWER,
                maxVirtualDisplays = 4,
                activeVirtualDisplays = 1,
            )
        assertTrue(vdd.versionState.isReady)
        assertTrue(vdd.canCreateVirtual)
    }

    @Test
    fun `local active viewer resolves Return to stream and Leave stream`() {
        val state =
            ScreenState(
                epoch = 7,
                video = ScreenPlace.Here,
                multiStream = MultiStreamMeta(supported = true, callerRole = "admin", activeStreamCount = 2),
            )
        val live = resolvePcLiveSession(state, viewingHere = true)
        assertEquals(2, live.effectiveStreamCount)
        assertEquals(1, live.otherActiveViewers)
        assertEquals(PcLiveActionKind.RETURN_TO_STREAM, live.primaryAction)
        assertEquals(PcLiveActionKind.LEAVE_STREAM, live.secondaryAction)
    }

    @Test
    fun `active Cast session distinguishes CASTING_BY_SELF vs CASTING_BY_OTHER (M2)`() {
        val otherCast =
            ScreenState(
                epoch = 8,
                video = ScreenPlace.Cast("cast:tv1", "Living Room TV", sentBySelf = false),
                multiStream = MultiStreamMeta(supported = true, callerRole = "admin", activeStreamCount = 1),
            )
        val liveOther = resolvePcLiveSession(otherCast, viewingHere = false)
        assertTrue(liveOther.castingElsewhere)
        assertEquals("Living Room TV", liveOther.castTargetName)
        assertEquals(PcLiveActionKind.OPEN_REMOTE, liveOther.primaryAction)
        assertEquals(PcLiveActionKind.PULL_TO_THIS_DEVICE, liveOther.secondaryAction)

        val selfCast =
            otherCast.copy(video = ScreenPlace.Cast("cast:tv1", "Living Room TV", sentBySelf = true))
        val liveSelf = resolvePcLiveSession(selfCast, viewingHere = false)
        assertEquals(PcLiveActionKind.OPEN_REMOTE, liveSelf.primaryAction)
        assertEquals(PcLiveActionKind.STOP_CASTING, liveSelf.secondaryAction)
    }

    @Test
    fun `running game in sessions or apps takes priority over desktop app id (MS-AND-12)`() {
        val desktop = ScreenApp("desktop", ScreenAppKind.DESKTOP, "Desktop", running = true)
        val state =
            ScreenState(
                epoch = 9,
                apps = listOf(desktop, re4),
                app = CurrentApp("desktop", starting = false),
                video = ScreenPlace.AnotherDevice,
                multiStream = MultiStreamMeta(supported = true, activeStreamCount = 1),
                sessions =
                    listOf(
                        SessionSummaryInfo(
                            displayId = "phys:0",
                            displayLabel = "Display 1",
                            activeAppId = "re4",
                            activeAppName = "Resident Evil 4",
                            viewerCount = 1,
                        ),
                    ),
            )
        val live = resolvePcLiveSession(state, viewingHere = false)
        assertEquals("re4", live.activeAppId)
        assertEquals("Resident Evil 4", live.activeAppName)
        val closeable =
            closeableAppFor(
                com.tinkernorth.dish.source.screen.PcScreen(
                    grant =
                        com.tinkernorth.dish.core.model
                            .ScreenGrant(asked = true, granted = true),
                    state = state,
                ),
            )
        assertEquals("re4", closeable?.id)
    }
}
