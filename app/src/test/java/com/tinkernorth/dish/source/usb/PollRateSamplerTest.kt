// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.usb

import android.content.Context
import android.hardware.input.InputManager
import android.hardware.usb.UsbManager
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PollRateSamplerTest {
    private lateinit var registry: PhysicalGamepadRegistry
    private lateinit var native: PhysicalInputNative
    private lateinit var store: PollRateStore
    private lateinit var sampler: PollRateSampler

    private val deviceId = -1000

    @Before
    fun setUp() {
        val ctx = mockk<Context>()
        every { ctx.getSystemService(Context.INPUT_SERVICE) } returns mockk<InputManager>(relaxed = true)
        every { ctx.getSystemService(Context.USB_SERVICE) } returns mockk<UsbManager>(relaxed = true)
        native = mockk(relaxed = true)
        store = PollRateStore()
        registry = PhysicalGamepadRegistry(ctx, CoroutineScope(SupervisorJob()), native, mockk(relaxed = true))
        sampler = PollRateSampler(registry, CoroutineScope(SupervisorJob()), native, store)
    }

    private fun seedSynthetic() {
        registry.addUsbSynthetic(
            deviceId = deviceId,
            name = "Pad",
            hasGyro = false,
            pollRateHz = 0,
            vendorId = 1,
            productId = 2,
        )
    }

    private fun rateOf(): Int? = store.currentRate(deviceId)

    @Test
    fun `derives Hz from the URB-count delta over the sampling window without mutating registry devices`() {
        seedSynthetic()
        val devicesBefore = registry.devices.value
        every { native.getDeviceUrbCount(deviceId) } returns 0L
        sampler.sampleAll(nowMs = 1000L)
        every { native.getDeviceUrbCount(deviceId) } returns 500L
        sampler.sampleAll(nowMs = 1500L)
        assertEquals(1000, rateOf())
        assertSame(devicesBefore, registry.devices.value)
    }

    @Test
    fun `first sample only snapshots and does not write a rate`() {
        seedSynthetic()
        every { native.getDeviceUrbCount(deviceId) } returns 500L
        sampler.sampleAll(nowMs = 1000L)
        assertNull(rateOf())
    }

    @Test
    fun `an idle controller whose count stops moving reports zero rather than freezing`() {
        seedSynthetic()
        every { native.getDeviceUrbCount(deviceId) } returns 0L
        sampler.sampleAll(nowMs = 1000L)
        every { native.getDeviceUrbCount(deviceId) } returns 500L
        sampler.sampleAll(nowMs = 1500L)
        assertEquals(1000, rateOf())
        sampler.sampleAll(nowMs = 2000L)
        assertEquals(0, rateOf())
    }

    @Test
    fun `a counter reset cannot produce a negative rate`() {
        seedSynthetic()
        every { native.getDeviceUrbCount(deviceId) } returns 1000L
        sampler.sampleAll(nowMs = 1000L)
        every { native.getDeviceUrbCount(deviceId) } returns 5L
        sampler.sampleAll(nowMs = 1500L)
        assertEquals(0, rateOf())
    }

    @Test
    fun `a detached device is not resurrected by a later sample and drops its stored rate`() {
        seedSynthetic()
        every { native.getDeviceUrbCount(deviceId) } returns 100L
        sampler.sampleAll(nowMs = 1000L)
        every { native.getDeviceUrbCount(deviceId) } returns 350L
        sampler.sampleAll(nowMs = 1500L)
        assertEquals(500, rateOf())

        registry.removeUsbSynthetic(deviceId)
        every { native.getDeviceUrbCount(deviceId) } returns 600L
        sampler.sampleAll(nowMs = 2000L)
        assertNull(registry.devices.value[deviceId])
        assertNull(rateOf())
    }

    @Test
    fun `re-attaching the same id after detach starts from a fresh snapshot`() {
        seedSynthetic()
        every { native.getDeviceUrbCount(deviceId) } returns 5000L
        sampler.sampleAll(nowMs = 1000L)
        registry.removeUsbSynthetic(deviceId)
        sampler.sampleAll(nowMs = 1500L)

        seedSynthetic()
        every { native.getDeviceUrbCount(deviceId) } returns 10L
        sampler.sampleAll(nowMs = 2000L)
        assertNull(rateOf())
        every { native.getDeviceUrbCount(deviceId) } returns 510L
        sampler.sampleAll(nowMs = 2500L)
        assertEquals(1000, rateOf())
    }

    @Test
    fun `install performs zero native polling when PollRateStore has no subscribers and wakes on subscribe`() =
        runTest(StandardTestDispatcher()) {
            seedSynthetic()
            var clockMs = 1_000L
            var urbs = 0L
            every { native.getDeviceUrbCount(deviceId) } answers { urbs }
            val gatedSampler = PollRateSampler(registry, backgroundScope, native, store) { clockMs }
            gatedSampler.install()

            advanceTimeBy(5_000L)
            runCurrent()
            verify(exactly = 0) { native.getDeviceUrbCount(any()) }

            val observed = mutableListOf<Int?>()
            val sub = backgroundScope.launch { store.rateFor(deviceId).collect(observed::add) }
            runCurrent()

            urbs = 125L
            clockMs += 500L
            advanceTimeBy(500L)
            runCurrent()

            assertEquals(250, store.currentRate(deviceId))
            verify(exactly = 2) { native.getDeviceUrbCount(deviceId) }

            sub.cancel()
            runCurrent()
            advanceTimeBy(5_000L)
            runCurrent()
            verify(exactly = 2) { native.getDeviceUrbCount(deviceId) }
        }
}
