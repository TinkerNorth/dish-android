// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.packHeartbeatAck
import com.tinkernorth.dish.repository.RememberedScreenGrant
import com.tinkernorth.dish.source.store.ScreenAccess
import com.tinkernorth.dish.source.store.ScreenNotice
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val HANDLE = 5

@OptIn(ExperimentalCoroutinesApi::class)
class SatelliteScreenGrantTest : SatelliteConnectionManagerFixture() {
    private fun grantBody(
        screen: String?,
        protocol: Int = 6,
        epoch: Int = 1,
    ): String {
        val features = """"mouseControl":{"granted":true}""" + screen?.let { ""","screen":$it""" }.orEmpty()
        return """{"connectionId":"conn_1","token":"00000001","sessionSalt":"0102030405060708",""" +
            """"epoch":$epoch,"protocolVersion":$protocol,"controllers":[],"hostFeatures":{$features}}"""
    }

    private fun viewBody(
        screen: String,
        epoch: Int,
    ) = """{"connectionId":"conn_1","epoch":$epoch,"controllers":[],""" +
        """"hostFeatures":{"mouseControl":{"granted":true},"screen":$screen}}"""

    private fun stubPuts(body: String) {
        stubStoredKey()
        coEvery {
            discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns ok(body)
        every { controllerRepo.openSocket(any(), any()) } returns HANDLE
    }

    private fun hostCan(screen: Boolean) {
        hostFeaturesStore.setFeatures(
            serverId,
            HostFeatureSet.SATELLITE_DEFAULT.copy(screen = screen, sound = screen, protocolVersion = 6),
        )
    }

    private fun verifyPuts(
        count: Int,
        askingForTheScreen: Boolean,
    ) = coVerify(exactly = count) {
        discoveryRepo.putSession(any(), any(), any(), any(), any(), any(), any(), any(), eq(askingForTheScreen))
    }

    @Test
    fun `a PC that can is asked, and its grant reaches the store and the native session`() =
        runMgrTest { mgr, _ ->
            deviceShowsAScreen = true
            hostCan(true)
            stubPuts(grantBody("""{"granted":true}"""))
            connectLive(mgr)

            verifyPuts(1, askingForTheScreen = true)
            assertEquals(ScreenAccess(HANDLE, ScreenGrant(asked = true, granted = true)), screenFacts.grants.accessFor(serverId))
            verify(exactly = 1) { controllerRepo.setScreenEpoch(HANDLE, true, 0L) }
        }

    @Test
    fun `a device below the gate never asks, whatever the PC can do`() =
        runMgrTest { mgr, _ ->
            hostCan(true)
            stubPuts(grantBody(null))
            connectLive(mgr)
            mgr.askForTheScreenOnce(serverId)

            verifyPuts(0, askingForTheScreen = true)
            verifyPuts(1, askingForTheScreen = false)
            verify(exactly = 0) { controllerRepo.setScreenEpoch(any(), any(), any()) }
        }

    @Test
    fun `a PC that cannot is not asked`() =
        runMgrTest { mgr, _ ->
            deviceShowsAScreen = true
            hostCan(false)
            stubPuts(grantBody(null))
            connectLive(mgr)
            mgr.askForTheScreenOnce(serverId)
            verifyPuts(0, askingForTheScreen = true)
        }

    @Test
    fun `a session below protocol 6 is not asked`() =
        runMgrTest { mgr, _ ->
            deviceShowsAScreen = true
            hostFeaturesStore.setFeatures(serverId, HostFeatureSet.SATELLITE_DEFAULT.copy(screen = true, protocolVersion = 5))
            stubPuts(grantBody(null, protocol = 5))
            connectLive(mgr)
            mgr.askForTheScreenOnce(serverId)
            verifyPuts(0, askingForTheScreen = true)
        }

    @Test
    fun `a session opened before the capabilities were read asks once, and a denial settles it`() =
        runMgrTest { mgr, _ ->
            deviceShowsAScreen = true
            stubPuts(grantBody("""{"granted":false,"reason":"disabledByHost"}"""))
            connectLive(mgr)
            verifyPuts(0, askingForTheScreen = true)

            hostCan(true)
            repeat(3) { mgr.askForTheScreenOnce(serverId) }
            scope.testScheduler.advanceTimeBy(5_000)

            verifyPuts(1, askingForTheScreen = true)
            val grant = screenFacts.grants.accessFor(serverId)?.grant
            assertEquals(ScreenGrant(asked = true, granted = false, denyReason = "disabledByHost"), grant)
        }

    @Test
    fun `the PC's switch reaches the grant through the reconcile read, without a new PUT`() =
        runMgrTest { mgr, _ ->
            deviceShowsAScreen = true
            hostCan(true)
            stubPuts(grantBody("""{"granted":false,"reason":"disabledByHost"}"""))
            connectLive(mgr)

            every { controllerRepo.getPackedHeartbeatAck(HANDLE) } returns packHeartbeatAck(true, 0, epoch = 2, activeBitmap = 0)
            coEvery { discoveryRepo.getSession(any(), any(), any(), any(), any()) } returns
                ok(viewBody("""{"granted":true}""", epoch = 2))
            scope.testScheduler.advanceTimeBy(1_100)
            assertEquals(ScreenGrant(asked = true, granted = true), screenFacts.grants.accessFor(serverId)?.grant)
            verify { controllerRepo.setScreenEpoch(HANDLE, true, 0L) }

            every { controllerRepo.getPackedHeartbeatAck(HANDLE) } returns packHeartbeatAck(true, 0, epoch = 3, activeBitmap = 0)
            coEvery { discoveryRepo.getSession(any(), any(), any(), any(), any()) } returns
                ok(viewBody("""{"granted":false,"reason":"disabledByHost"}""", epoch = 3))
            scope.testScheduler.advanceTimeBy(1_000)
            assertEquals(
                false,
                screenFacts.grants
                    .accessFor(serverId)
                    ?.grant
                    ?.granted,
            )
            verifyPuts(1, askingForTheScreen = true)
        }

    @Test
    fun `a session's end takes its grant and its notice with it`() =
        runMgrTest { mgr, _ ->
            deviceShowsAScreen = true
            hostCan(true)
            stubPuts(grantBody("""{"granted":true}"""))
            connectLive(mgr)
            screenFacts.notices.note(HANDLE, 7L)

            mgr.disconnect(serverId)
            assertNull(screenFacts.grants.accessFor(serverId))
            assertEquals(emptyMap<Int, ScreenNotice>(), screenFacts.notices.state.value)
        }

    @Test
    fun `the last answer outlives the session, and a PC that was not asked leaves none`() =
        runMgrTest { mgr, _ ->
            stubPuts(grantBody(null))
            connectLive(mgr)
            assertEquals(emptyMap<String, RememberedScreenGrant>(), rememberedScreens.entries.value)
            mgr.disconnect(serverId)

            deviceShowsAScreen = true
            hostCan(true)
            stubPuts(grantBody("""{"granted":false,"reason":"disabledByHost"}"""))
            connectLive(mgr)
            val denied = RememberedScreenGrant(serverId, granted = false, denyReason = "disabledByHost")
            assertEquals(mapOf(serverId to denied), rememberedScreens.entries.value)

            every { controllerRepo.getPackedHeartbeatAck(HANDLE) } returns packHeartbeatAck(true, 0, epoch = 2, activeBitmap = 0)
            coEvery { discoveryRepo.getSession(any(), any(), any(), any(), any()) } returns
                ok(viewBody("""{"granted":true}""", epoch = 2))
            scope.testScheduler.advanceTimeBy(1_100)
            mgr.disconnect(serverId)
            assertEquals(mapOf(serverId to RememberedScreenGrant(serverId, granted = true)), rememberedScreens.entries.value)
        }
}
