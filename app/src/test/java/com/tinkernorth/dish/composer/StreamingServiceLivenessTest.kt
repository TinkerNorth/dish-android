// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingServiceLivenessTest {
    private val liveness = StreamingServiceLiveness()

    @Test
    fun `before anything asks for it the service is gone`() {
        assertEquals(ServiceLife.GONE, liveness.state.value)
    }

    @Test
    fun `a service that was asked for is on its way until it is up`() {
        liveness.markStarting()
        assertEquals(ServiceLife.STARTING, liveness.state.value)

        liveness.markLive()
        assertEquals(ServiceLife.LIVE, liveness.state.value)
    }

    @Test
    fun `asking again for a service that is up does not make it one that is still on its way`() {
        liveness.markLive()

        liveness.markStarting()

        assertEquals(ServiceLife.LIVE, liveness.state.value)
    }

    @Test
    fun `a service that ended, or a start that was refused, is gone`() {
        liveness.markStarting()

        liveness.markGone()

        assertEquals(ServiceLife.GONE, liveness.state.value)
    }

    @Test
    fun `a service on its way keeps Dish alive as one that is up does, and one that is gone does not`() {
        assertTrue(ServiceLife.STARTING.keepsDishAlive)
        assertTrue(ServiceLife.LIVE.keepsDishAlive)
        assertFalse(ServiceLife.GONE.keepsDishAlive)
    }
}
