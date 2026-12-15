// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.bluetooth

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.SteamBleBridge
import com.tinkernorth.dish.source.system.BluetoothAdapterState
import com.tinkernorth.dish.source.system.BluetoothAdapterStateObserver
import com.tinkernorth.dish.source.system.BluetoothPermissionState
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SteamBleManagerTest {
    private val dispatcher = StandardTestDispatcher()
    private var installedWriters = 0

    private var lastWriter: SteamBleBridge.Writer? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        mockkStatic(ContextCompat::class)
        installedWriters = 0
        lastWriter = null
    }

    @After
    fun tearDown() {
        unmockkAll()
        Dispatchers.resetMain()
    }

    private fun recordBridgeInstall(writer: SteamBleBridge.Writer) {
        lastWriter = writer
        installedWriters++
    }

    @Test
    fun `install registers ACL receiver exported for system Bluetooth broadcasts`() {
        val pm =
            mockk<PackageManager>(relaxed = true) {
                every { hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) } returns true
            }
        val context =
            mockk<Context>(relaxed = true) {
                every { packageManager } returns pm
            }
        every { ContextCompat.registerReceiver(context, any(), any(), any()) } returns null
        val permObserver =
            mockk<BluetoothPermissionStateObserver>(relaxed = true) {
                every { state } returns MutableStateFlow(BluetoothPermissionState.SATISFIED)
            }
        val adapterObserver =
            mockk<BluetoothAdapterStateObserver>(relaxed = true) {
                every { state } returns MutableStateFlow(BluetoothAdapterState.ON)
            }
        val registry =
            mockk<PhysicalGamepadRegistry>(relaxed = true) {
                every { ignoredInputDevices } returns MutableStateFlow(emptyMap())
            }
        val manager =
            SteamBleManager(
                context = context,
                permission = permObserver,
                adapterState = adapterObserver,
                registry = registry,
                native = mockk<PhysicalInputNative>(relaxed = true),
                scope = TestScope(dispatcher),
                bridgeInstaller = ::recordBridgeInstall,
            )

        manager.install()

        assertEquals(1, installedWriters)
        verify(exactly = 1) {
            ContextCompat.registerReceiver(context, any(), any(), ContextCompat.RECEIVER_EXPORTED)
        }
    }
}
