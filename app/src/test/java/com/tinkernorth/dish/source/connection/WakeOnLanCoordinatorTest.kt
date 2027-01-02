// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.net.WOL_POLL_BUDGET_MS
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WakeOnLanCoordinatorTest {
    @Test
    fun `sends magic packet on injected IO dispatcher and stops polling once host is reachable`() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            val sent = mutableListOf<Pair<String, String?>>()
            val reconnects = mutableListOf<String>()
            var reachable = false
            val coordinator =
                WakeOnLanCoordinator(
                    scope = this,
                    ioDispatcher = ioDispatcher,
                    sendPacket = { mac, ip ->
                        sent.add(mac to ip)
                        true
                    },
                )

            coordinator.wakePc(
                connectionId = "pc-1",
                macAddress = "AA:BB:CC:DD:EE:FF",
                hostIp = "192.168.1.20",
                reconnect = reconnects::add,
                isReachable = { reachable },
            )
            runCurrent()
            assertEquals(listOf("AA:BB:CC:DD:EE:FF" to "192.168.1.20"), sent)
            assertEquals(listOf("pc-1"), reconnects)
            assertEquals(setOf("pc-1"), coordinator.wakingConnectionIds.value)

            reachable = true
            advanceTimeBy(5_000L)
            advanceUntilIdle()
            assertEquals(1, reconnects.size)
            assertEquals(emptySet<String>(), coordinator.wakingConnectionIds.value)
        }

    @Test
    fun `does not poll reconnect when packet send fails and cancel stops active poll`() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            val reconnects = mutableListOf<String>()
            val failing = WakeOnLanCoordinator(scope = this, ioDispatcher = ioDispatcher, sendPacket = { _, _ -> false })

            failing.wakePc("pc-1", "AA:BB:CC:DD:EE:FF", null, reconnect = reconnects::add, isReachable = { false })
            advanceUntilIdle()
            assertEquals(emptyList<String>(), reconnects)
            assertEquals(emptySet<String>(), failing.wakingConnectionIds.value)

            val succeeding = WakeOnLanCoordinator(scope = this, ioDispatcher = ioDispatcher, sendPacket = { _, _ -> true })
            succeeding.wakePc("pc-2", "AA:BB:CC:DD:EE:FF", null, reconnect = reconnects::add, isReachable = { false })
            runCurrent()
            assertEquals(listOf("pc-2"), reconnects)
            assertEquals(setOf("pc-2"), succeeding.wakingConnectionIds.value)
            succeeding.cancel("pc-2")
            assertEquals(emptySet<String>(), succeeding.wakingConnectionIds.value)
            advanceUntilIdle()
            assertEquals(1, reconnects.size)
        }

    @Test
    fun `polling budget is 90 seconds so slow-booting PCs keep polling past 35 seconds`() =
        runTest {
            assertEquals(90_000L, WOL_POLL_BUDGET_MS)
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            val reconnects = mutableListOf<String>()
            val coordinator =
                WakeOnLanCoordinator(scope = this, ioDispatcher = ioDispatcher, sendPacket = { _, _ -> true })

            coordinator.wakePc("pc-slow", "AA:BB:CC:DD:EE:FF", "192.168.1.20", reconnect = reconnects::add, isReachable = { false })
            advanceTimeBy(60_000L)
            runCurrent()
            assertEquals(13, reconnects.size)
            assertEquals(setOf("pc-slow"), coordinator.wakingConnectionIds.value)

            advanceTimeBy(30_000L)
            advanceUntilIdle()
            assertEquals(18, reconnects.size)
            assertEquals(emptySet<String>(), coordinator.wakingConnectionIds.value)
        }
}
