// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.store.RememberedMacStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MoonlightDiscoveryControllerTest {
    @Test
    fun `sweep merges mDNS and Punktfunk hosts, preserves custom httpsPort and manual flag, and learns MACs`() =
        runTest {
            val (ctx, _) = mapBackedPrefs()
            val macs = RememberedMacStore(ctx)
            val existing =
                MoonlightHost(
                    name = "Studio",
                    address = "192.168.1.50",
                    httpPort = 47989,
                    httpsPort = 47994,
                    uniqueId = "uid-1",
                    manual = true,
                )
            val foundMdns =
                MoonlightHost(
                    name = "Studio",
                    address = "192.168.1.50",
                    httpPort = 47989,
                    httpsPort = MoonlightHost.DEFAULT_HTTPS_PORT,
                    uniqueId = "",
                    macAddress = "AA:BB:CC:DD:EE:10",
                )
            val foundPunktfunk =
                MoonlightHost(
                    name = "LivingRoom",
                    address = "192.168.1.60",
                    httpPort = 47989,
                    macAddress = "AA:BB:CC:DD:EE:11",
                )

            val controller =
                MoonlightDiscoveryController(
                    scope = this,
                    discoverMoonlight = { listOf(foundMdns) },
                    discoverPunktfunk = { listOf(foundPunktfunk) },
                    rememberedMacs = macs,
                )
            controller.mergeHost(existing)
            controller.startDiscovery()
            advanceUntilIdle()

            assertFalse(controller.isScanning.value)
            assertEquals(2, controller.discovered.value.size)
            val mergedStudio = requireNotNull(controller.findById(existing.id))
            assertEquals(47994, mergedStudio.httpsPort)
            assertEquals("uid-1", mergedStudio.uniqueId)
            assertTrue(mergedStudio.manual)
            assertEquals("AA:BB:CC:DD:EE:10", macs.macFor(existing.id))
            assertEquals("AA:BB:CC:DD:EE:11", macs.macFor(foundPunktfunk.id))

            controller.removeHost(existing.id)
            assertNull(controller.findById(existing.id))
        }
}
