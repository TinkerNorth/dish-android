// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBt
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.bluetooth.BtStaleReason
import com.tinkernorth.dish.source.store.BluetoothPermissionBannerStore
import com.tinkernorth.dish.source.system.BluetoothAdapterState
import com.tinkernorth.dish.source.system.BluetoothAdapterStateObserver
import com.tinkernorth.dish.source.system.BluetoothPermissionState
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import com.tinkernorth.dish.source.system.NetworkState
import com.tinkernorth.dish.source.system.NetworkStateObserver
import com.tinkernorth.dish.ui.kit.DishTone
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionsBlockersTest {
    private val btOk = BluetoothPermissionState(required = true, connectGranted = true, scanGranted = true)
    private val btMissingConnect = BluetoothPermissionState(required = true, connectGranted = false, scanGranted = true)
    private val remembered =
        RememberedBt(
            id = "bt:aa",
            name = "Living PC",
            mac = "AA:BB:CC:DD:EE:FF",
            profileName = GamepadProfile.XBOX.name,
        )

    @Test
    fun `wifi on with healthy bluetooth and permissions produces no blockers`() {
        val blockers =
            buildConnectionBlockers(
                network = NetworkState.WIFI,
                btAdapter = BluetoothAdapterState.ON,
                btPermission = btOk,
                btBannerDismissed = false,
                staleBt = emptyMap(),
                rememberedBt = listOf(remembered),
            )
        assertTrue(blockers.isEmpty())
    }

    @Test
    fun `no network, cellular, bt off, bt permission, and stale bt map to distinct blockers`() {
        val noNet =
            buildConnectionBlockers(
                network = NetworkState.NONE,
                btAdapter = BluetoothAdapterState.OFF,
                btPermission = btMissingConnect,
                btBannerDismissed = false,
                staleBt = mapOf("bt:aa" to BtStaleReason.BOND_REMOVED),
                rememberedBt = listOf(remembered),
            )
        assertEquals(
            listOf(BLOCKER_NETWORK_NONE, BLOCKER_BT_PERMISSION, BLOCKER_BT_ADAPTER_OFF, "bt-stale:bt:aa"),
            noNet.map(ConnectionBlockerDescriptor::id),
        )
        assertEquals(DishTone.ERROR, noNet[0].tone)
        assertEquals("Living PC", noNet[3].titleArg)

        val cellular =
            buildConnectionBlockers(
                network = NetworkState.CELLULAR,
                btAdapter = BluetoothAdapterState.UNSUPPORTED,
                btPermission = btMissingConnect,
                btBannerDismissed = true,
                staleBt = emptyMap(),
                rememberedBt = emptyList(),
            )
        assertEquals(listOf(BLOCKER_NETWORK_CELLULAR, BLOCKER_BT_ADAPTER_UNSUPPORTED), cellular.map(ConnectionBlockerDescriptor::id))
        assertEquals(DishTone.WARNING, cellular[0].tone)
        assertNull(cellular[1].actionLabelRes)
        assertEquals(R.string.notif_bt_unsupported_title, cellular[1].titleRes)
    }

    private fun buildConnectionBlockers(
        network: NetworkState,
        btAdapter: BluetoothAdapterState,
        btPermission: BluetoothPermissionState,
        btBannerDismissed: Boolean,
        staleBt: Map<String, BtStaleReason>,
        rememberedBt: List<RememberedBt>,
    ) = buildConnectionBlockerDescriptorsForPlatform(
        network = network,
        btAdapter = btAdapter,
        btPermission = btPermission,
        btBannerDismissed = btBannerDismissed,
        staleBt = staleBt,
        rememberedBt = rememberedBt,
        includeBluetooth = true,
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `ConnectionsBlockerFeed observes rememberedBtFlow without calling rememberedBt and exposes lightweight isNetworkBlocked`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val context =
                mockk<Context>(relaxed = true) {
                    every { getString(any()) } returns "str"
                    every { getString(any(), *anyVararg()) } returns "fmt"
                }
            val networkFlow = MutableStateFlow(NetworkState.WIFI)
            val btAdapterFlow = MutableStateFlow(BluetoothAdapterState.ON)
            val btPermFlow = MutableStateFlow(btOk)
            val btDismissedFlow = MutableStateFlow(false)
            val staleBtFlow = MutableStateFlow<Map<String, BtStaleReason>>(emptyMap())
            val rememberedBtFlow = MutableStateFlow<List<RememberedBt>>(emptyList())

            val store =
                mockk<ConnectionStore>(relaxed = true) {
                    every { this@mockk.rememberedBtFlow } returns rememberedBtFlow
                }
            val feed =
                ConnectionsBlockerFeed(
                    context = context,
                    networkState = mockk<NetworkStateObserver> { every { state } returns networkFlow },
                    btAdapterState = mockk<BluetoothAdapterStateObserver> { every { state } returns btAdapterFlow },
                    btPermissionState = mockk<BluetoothPermissionStateObserver> { every { state } returns btPermFlow },
                    btPermissionBannerStore = mockk<BluetoothPermissionBannerStore> { every { state } returns btDismissedFlow },
                    btRegistry = mockk<BluetoothGamepadRegistry> { every { staleBtIds } returns staleBtFlow },
                    store = store,
                    scope = backgroundScope,
                    computeDispatcher = dispatcher,
                )

            // Subscribing only to isNetworkBlocked never resolves localized blocker strings.
            val netJob = backgroundScope.launch { feed.isNetworkBlocked.collect {} }
            runCurrent()
            assertFalse(feed.isNetworkBlocked.value)

            networkFlow.value = NetworkState.NONE
            runCurrent()
            assertTrue(feed.isNetworkBlocked.value)
            verify(exactly = 0) { context.getString(any()) }
            verify(exactly = 0) { store.rememberedBt() }

            // Subscribing to blockers reacts to rememberedBtFlow updates without polling rememberedBt().
            val blockersJob = backgroundScope.launch { feed.blockers.collect {} }
            runCurrent()
            staleBtFlow.value = mapOf("bt:aa" to BtStaleReason.BOND_REMOVED)
            rememberedBtFlow.value = listOf(remembered)
            runCurrent()

            assertTrue(feed.blockers.value.any { it.id == "bt-stale:bt:aa" })
            assertEquals("AA:BB:CC:DD:EE:FF", feed.staleBtMacForBlocker("bt-stale:bt:aa"))
            verify(exactly = 0) { store.rememberedBt() }

            netJob.cancel()
            blockersJob.cancel()
        }

    @Test
    fun `television connections suppress Bluetooth blockers while keeping network blockers`() {
        val blockers =
            buildConnectionBlockerDescriptorsForPlatform(
                network = NetworkState.NONE,
                btAdapter = BluetoothAdapterState.OFF,
                btPermission = btMissingConnect,
                btBannerDismissed = false,
                staleBt = mapOf("bt:aa" to BtStaleReason.BOND_REMOVED),
                rememberedBt = listOf(remembered),
                includeBluetooth = false,
            )
        assertEquals(listOf(BLOCKER_NETWORK_NONE), blockers.map { it.id })
    }
}
