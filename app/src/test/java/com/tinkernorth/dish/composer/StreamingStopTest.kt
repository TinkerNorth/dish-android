// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingStopTest {
    private fun stepOf(step: StopStep): Int = STOP_STEPS.indexOf(step)

    @Test
    fun `Stop ends play before it closes anything`() {
        assertTrue(stepOf(StopStep.END_THE_RUN) < stepOf(StopStep.CLOSE_SESSIONS))
        assertTrue(stepOf(StopStep.END_THE_RUN) < stepOf(StopStep.RELEASE_DIRECT))
    }

    @Test
    fun `the service is quiet before any link closes, so nothing it posts can outlive it`() {
        assertTrue(stepOf(StopStep.QUIET_THE_SERVICE) < stepOf(StopStep.CLOSE_SESSIONS))
    }

    @Test
    fun `the service is let go last, once its sessions and claims are handed back`() {
        assertEquals(StopStep.LET_THE_SERVICE_GO, STOP_STEPS.last())
    }

    @Test
    fun `every step is taken, once`() {
        assertEquals(StopStep.entries.toList(), STOP_STEPS.sortedBy(StopStep::ordinal))
    }

    @Test
    fun `a service posts only while it is in the foreground`() {
        assertFalse(postsIn(ServicePhase.STARTING))
        assertTrue(postsIn(ServicePhase.FOREGROUND))
        assertFalse(postsIn(ServicePhase.STOPPING))
    }

    @Test
    fun `promotion puts a starting service in the foreground`() {
        assertEquals(ServicePhase.FOREGROUND, servicePhaseAfter(ServicePhase.STARTING, ServiceEvent.PROMOTED))
    }

    @Test
    fun `a stop is final, whatever the service was doing and whatever comes after`() {
        for (phase in ServicePhase.entries) {
            assertEquals(ServicePhase.STOPPING, servicePhaseAfter(phase, ServiceEvent.STOP))
        }
        for (event in ServiceEvent.entries) {
            assertEquals(ServicePhase.STOPPING, servicePhaseAfter(ServicePhase.STOPPING, event))
        }
    }
}
