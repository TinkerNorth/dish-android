// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.capabilitySetOf
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.controllerdb.ControllerDbStatus
import com.tinkernorth.dish.source.controllerdb.ControllerDbUpdater
import com.tinkernorth.dish.source.notification.NotificationAccess
import com.tinkernorth.dish.source.notification.NotificationAccessSource
import com.tinkernorth.dish.source.store.CrashReportingStore
import com.tinkernorth.dish.source.store.DeviceNameStore
import com.tinkernorth.dish.source.store.DimTimeoutStore
import com.tinkernorth.dish.source.store.GlobalFeatureSettingsStore
import com.tinkernorth.dish.source.store.LeaveBehaviorStore
import com.tinkernorth.dish.source.store.NotificationAskStore
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.source.store.UsbDefaultPathStore
import com.tinkernorth.dish.source.system.tileSupportFor
import com.tinkernorth.dish.source.update.UpdateNoticeStatus
import com.tinkernorth.dish.source.update.UpdateNotices
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DishSettingsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var packageManager: PackageManager
    private lateinit var context: Context
    private lateinit var stores: SettingsStores
    private lateinit var capabilityState: MutableStateFlow<Map<String, SlotCapabilities>>
    private lateinit var updateStatus: MutableStateFlow<UpdateNoticeStatus>
    private lateinit var dbStatus: MutableStateFlow<ControllerDbStatus>
    private lateinit var services: SettingsPlatformServices
    private lateinit var vm: DishSettingsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        mockkStatic(AppCompatDelegate::class)
        every { AppCompatDelegate.setDefaultNightMode(any()) } just runs
        val (prefsCtx, _) = mapBackedPrefs()
        packageManager =
            mockk(relaxed = true) {
                every { hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) } returns true
            }
        context =
            mockk(relaxed = true) {
                every { packageManager } returns this@DishSettingsViewModelTest.packageManager
                every { getString(any()) } returns "label"
                every { getString(any(), *anyVararg()) } returns "formatted"
                every { getString(R.string.url_privacy_policy) } returns "https://tinkernorth.com/privacy"
            }
        stores =
            SettingsStores(
                deviceName = DeviceNameStore(prefsCtx.getSharedPreferences("user_preferences", Context.MODE_PRIVATE), "Pixel"),
                theme = ThemePreferenceStore(prefsCtx),
                globalFeatures = GlobalFeatureSettingsStore(prefsCtx),
                dimTimeout = DimTimeoutStore(prefsCtx),
                leaveBehavior = LeaveBehaviorStore(prefsCtx),
                usbDefaultPath = UsbDefaultPathStore(prefsCtx),
                crashReporting = CrashReportingStore(prefsCtx),
            )
        capabilityState = MutableStateFlow(emptyMap())
        updateStatus = MutableStateFlow(UpdateNoticeStatus())
        dbStatus = MutableStateFlow(ControllerDbStatus.UNLOADED)
        services =
            SettingsPlatformServices(
                notificationAccess =
                    mockk<NotificationAccessSource>(relaxed = true) {
                        every { state } returns MutableStateFlow(NotificationAccess.ALLOWED)
                    },
                notificationAsks = mockk<NotificationAskStore>(relaxed = true),
                updateNotices =
                    mockk<UpdateNotices>(relaxed = true) {
                        every { supported } returns true
                        every { status } returns updateStatus
                    },
                controllerDbUpdater =
                    mockk<ControllerDbUpdater>(relaxed = true) {
                        every { status } returns dbStatus
                    },
                capabilityComposer =
                    mockk<CapabilityComposer>(relaxed = true) {
                        every { state } returns capabilityState
                    },
            )
        vm = DishSettingsViewModel(context, stores, services, computeDispatcher = null)
    }

    @After
    fun tearDown() {
        unmockkStatic(AppCompatDelegate::class)
        Dispatchers.resetMain()
    }

    @Test
    fun `tileSupport queries PackageManager once at init across multiple emissions`() =
        runTest(dispatcher) {
            val job = backgroundScope.launch { vm.ui.collect {} }
            dispatcher.scheduler.runCurrent()

            vm.setDeviceName("Handset")
            vm.setGlobalMotion(false)
            vm.setGlobalRumble(false)
            capabilityState.value = mapOf("0" to slotCaps(Feature.MOTION, Feature.RUMBLE))
            dispatcher.scheduler.runCurrent()

            assertEquals(tileSupportFor(Build.VERSION.SDK_INT, true).canFloat, vm.canFloatTile)
            assertEquals("Handset", vm.ui.value.deviceName)
            verify(exactly = 1) { packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }
            job.cancel()
        }

    @Test
    fun `constructing DishSettingsViewModel performs zero synchronous string resolution until ui is subscribed`() =
        runTest(dispatcher) {
            verify(exactly = 0) { context.getString(any()) }
            verify(exactly = 0) { context.getString(any(), *anyVararg()) }

            val job = backgroundScope.launch { vm.ui.collect {} }
            dispatcher.scheduler.runCurrent()
            assertEquals("tinkernorth.com/privacy", vm.ui.value.privacyPolicyHost)
            job.cancel()
        }

    @Test
    fun `themeMode and deviceName expose lightweight updates without unrelated settings churn`() =
        runTest(dispatcher) {
            val themes = mutableListOf<ThemeMode>()
            val names = mutableListOf<String>()
            val tJob = backgroundScope.launch { vm.themeMode.collect(themes::add) }
            val nJob = backgroundScope.launch { vm.deviceName.collect(names::add) }
            dispatcher.scheduler.runCurrent()

            val themeCountBefore = themes.size
            val nameCountBefore = names.size
            vm.setGlobalTouchpad(false)
            dbStatus.value = ControllerDbStatus.UNLOADED.copy(activeVersion = 3)
            capabilityState.value = mapOf("0" to slotCaps(Feature.LIGHTBAR))
            dispatcher.scheduler.runCurrent()

            assertEquals(themeCountBefore, themes.size)
            assertEquals(nameCountBefore, names.size)

            vm.setThemeMode(ThemeMode.DARK)
            vm.setDeviceName("Pocket")
            dispatcher.scheduler.runCurrent()

            assertEquals(ThemeMode.DARK, vm.themeMode.value)
            assertEquals("Pocket", vm.deviceName.value)
            tJob.cancel()
            nJob.cancel()
        }

    @Test
    fun `unrelated capability changes outside motion rumble touchpad lightbar emit zero ui updates`() =
        runTest(dispatcher) {
            val states = mutableListOf<SettingsScreenUi>()
            val job = backgroundScope.launch { vm.ui.collect(states::add) }
            dispatcher.scheduler.runCurrent()
            val settled = states.size

            capabilityState.value = mapOf("0" to slotCaps(Feature.MIC, Feature.SPEAKER))
            dispatcher.scheduler.runCurrent()

            assertEquals(settled, states.size)
            assertFalse(vm.ui.value.anyPadHasMotion)

            capabilityState.value = mapOf("0" to slotCaps(Feature.MIC, Feature.MOTION))
            dispatcher.scheduler.runCurrent()
            assertEquals(settled + 1, states.size)
            assertTrue(vm.ui.value.anyPadHasMotion)
            job.cancel()
        }

    @Test
    fun `buildUiFlow executes mapping off Main on Dispatchers Default`() =
        runTest(dispatcher) {
            dispatcher.scheduler.runCurrent()
            var resolveThread = ""
            every { context.getString(R.string.url_privacy_policy) } answers {
                resolveThread = Thread.currentThread().name
                "https://tinkernorth.com/privacy"
            }

            val mapped = vm.buildUiFlow(Dispatchers.Default).first()

            assertEquals("tinkernorth.com/privacy", mapped.privacyPolicyHost)
            assertFalse(mapped.localStreamCapabilities.chroma444Supported)
            assertFalse(mapped.localStreamCapabilities.pyrowaveSupported)
            assertTrue("Expected DefaultDispatcher worker, got $resolveThread", resolveThread.startsWith("DefaultDispatcher-worker"))
        }

    private fun slotCaps(vararg features: Feature): SlotCapabilities =
        SlotCapabilities(
            controller = capabilitySetOf(*features),
            transport = capabilitySetOf(*features),
            type = capabilitySetOf(*features),
            host = capabilitySetOf(*features),
            userEnabled = CapabilitySet.EMPTY,
            runtimeDown = CapabilitySet.EMPTY,
        )
}
