// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
import com.tinkernorth.dish.core.net.moonlight.ServerInfo
import com.tinkernorth.dish.core.net.moonlight.moonlightHostIdFor
import com.tinkernorth.dish.repository.MoonlightBindingRepository
import com.tinkernorth.dish.repository.RememberedBinding
import com.tinkernorth.dish.repository.RememberedMoonlightRepository
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.RememberedMacStore
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MoonlightAddressMigratorTest {
    private class FakeMigrationHost(
        private val probeReply: ServerInfo?,
    ) : MoonlightAddressMigrationHost {
        val releasedIds = mutableListOf<String>()
        val removedConnections = mutableListOf<String>()
        val clearedFlags = mutableListOf<String>()
        val mergedHosts = mutableListOf<MoonlightHost>()
        val removedDiscovered = mutableListOf<String>()
        var publishedCount = 0

        override suspend fun probeServerInfo(
            address: String,
            httpPort: Int,
        ): ServerInfo? = probeReply

        override fun hostFor(hostId: String): MoonlightHost? = null

        override fun rememberInterest(host: MoonlightHost) = Unit

        override fun releaseSessionFor(
            hostId: String,
            host: MoonlightHost?,
        ) {
            releasedIds.add(hostId)
        }

        override fun removeConnection(hostId: String) {
            removedConnections.add(hostId)
        }

        override fun clearHostFlags(hostId: String) {
            clearedFlags.add(hostId)
        }

        override fun mergeDiscoveredHost(host: MoonlightHost) {
            mergedHosts.add(host)
        }

        override fun removeDiscoveredHost(hostId: String) {
            removedDiscovered.add(hostId)
        }

        override fun publishSessionHosts() {
            publishedCount += 1
        }
    }

    private fun serverInfo(
        hostname: String,
        uniqueId: String,
        httpsPort: Int = 47984,
    ): ServerInfo =
        ServerInfo(
            hostname = hostname,
            uniqueId = uniqueId,
            pairStatus = 1,
            currentGame = 0,
            state = "SUNSHINE_SERVER_FREE",
            httpsPort = httpsPort,
            externalPort = null,
            mac = "AA:BB:CC:DD:EE:FF",
            localIp = "192.168.1.25",
        )

    @Test
    fun `updateRememberedAddress migrates bindings, folds pins, and rejects sibling collisions`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val (ctx, _) = mapBackedPrefs()
            val json = Json { ignoreUnknownKeys = true }
            val store = RememberedMoonlightRepository(ctx, json)
            val bindings = MoonlightBindingRepository(ctx, json)
            val hostFacts = MoonlightHostFactsStore()
            val macs = RememberedMacStore(ctx)
            val gateway =
                mockk<MoonlightHttpGateway>(relaxed = true) {
                    every { foldPins(any(), any(), any()) } returns true
                }

            val oldId = moonlightHostIdFor("192.168.1.10", 47989)
            val siblingId = moonlightHostIdFor("192.168.1.11", 47989)
            val newId = moonlightHostIdFor("192.168.1.25", 47989)
            store.put(RememberedMoonlight(oldId, "Desk", "192.168.1.10", 47989, 47984, "uid-desk", paired = true))
            store.put(RememberedMoonlight(siblingId, "Other", "192.168.1.11", 47989, 47984, "uid-other", paired = true))
            bindings.put(RememberedBinding("pad-1", oldId, 1))

            val host = FakeMigrationHost(serverInfo(hostname = "Desk", uniqueId = "uid-desk"))
            val migrator =
                MoonlightAddressMigrator(
                    deps =
                        MoonlightAddressMigrationDeps(
                            ioDispatcher = dispatcher,
                            gateway = gateway,
                            store = store,
                            bindings = bindings,
                            hostFacts = hostFacts,
                            rememberedMacs = macs,
                            epochs = MoonlightHostEpochs(),
                            convergeLock = Mutex(),
                        ),
                    host = host,
                )

            val collision = migrator.updateRememberedAddress(oldId, "192.168.1.11", 47989)
            assertTrue(collision is MoonlightManualAddResult.Failed)
            assertTrue((collision as MoonlightManualAddResult.Failed).error is MoonlightError.AddressAlreadyInUse)

            var retargeted: Pair<String, String>? = null
            val migrated =
                migrator.updateRememberedAddress(oldId, "192.168.1.25", 47989) { old, next ->
                    retargeted = old to next
                }
            assertTrue(migrated is MoonlightManualAddResult.Added)
            assertTrue((migrated as MoonlightManualAddResult.Added).alreadyPaired)
            assertEquals(oldId to newId, retargeted)
            assertNull(store.get(oldId))
            assertEquals("192.168.1.25", store.get(newId)?.address)
            assertEquals(listOf(newId), bindings.forHost(newId).map { it.hostId })
            assertEquals(listOf(oldId), host.releasedIds)
            assertEquals(listOf(oldId), host.removedDiscovered)
            verify(exactly = 1) { gateway.foldPins(oldId, newId, trustedHostId = oldId) }
        }

    @Test
    fun `updateRememberedAddress forgets pin and clears paired flag when uniqueId changes`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val (ctx, _) = mapBackedPrefs()
            val json = Json { ignoreUnknownKeys = true }
            val store = RememberedMoonlightRepository(ctx, json)
            val bindings = MoonlightBindingRepository(ctx, json)
            val gateway = mockk<MoonlightHttpGateway>(relaxed = true)
            val oldId = moonlightHostIdFor("192.168.1.10", 47989)
            store.put(RememberedMoonlight(oldId, "Desk", "192.168.1.10", 47989, 47984, "uid-old", paired = true))

            val host = FakeMigrationHost(serverInfo(hostname = "NewPC", uniqueId = "uid-new"))
            val migrator =
                MoonlightAddressMigrator(
                    deps =
                        MoonlightAddressMigrationDeps(
                            ioDispatcher = dispatcher,
                            gateway = gateway,
                            store = store,
                            bindings = bindings,
                            hostFacts = MoonlightHostFactsStore(),
                            rememberedMacs = null,
                            epochs = MoonlightHostEpochs(),
                            convergeLock = Mutex(),
                        ),
                    host = host,
                )

            val result = migrator.updateRememberedAddress(oldId, "192.168.1.10", 47989)
            assertTrue(result is MoonlightManualAddResult.Added)
            assertFalse((result as MoonlightManualAddResult.Added).alreadyPaired)
            assertFalse(store.get(oldId)?.paired == true)
            verify(exactly = 1) { gateway.forgetPin(oldId) }
        }
}
