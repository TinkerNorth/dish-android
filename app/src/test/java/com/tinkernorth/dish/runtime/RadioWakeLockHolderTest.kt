// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RadioWakeLockHolderTest {
    @Test
    fun `renews wake lock across marathon sessions past 6 hours and cancels cleanly on release`() =
        runTest(StandardTestDispatcher()) {
            val wakeLock = mockk<PowerManager.WakeLock>(relaxed = true) { every { isHeld } returns true }
            val wifiLock = mockk<WifiManager.WifiLock>(relaxed = true) { every { isHeld } returns true }
            val power = mockk<PowerManager> { every { newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Dish::Test") } returns wakeLock }
            val wifi = mockk<WifiManager> { every { createWifiLock(any<Int>(), "Dish::TestWifi") } returns wifiLock }
            val context =
                mockk<Context> {
                    every { getSystemService(Context.POWER_SERVICE) } returns power
                    every { getSystemService(Context.WIFI_SERVICE) } returns wifi
                }

            val holder = RadioWakeLockHolder(context, backgroundScope, "Dish::Test", "Dish::TestWifi")
            holder.acquire()
            runCurrent()
            verify(exactly = 1) { wakeLock.setReferenceCounted(false) }
            verify(exactly = 1) { wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS) }
            verify(exactly = 1) { wifiLock.acquire() }

            // Advance 7 hours (84 x 5-minute renewal intervals) to prove >6h sessions never expire.
            advanceTimeBy(7L * 60L * 60L * 1000L)
            runCurrent()
            verify(exactly = 85) { wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS) }

            holder.release()
            verify(exactly = 1) { wakeLock.release() }
            verify(exactly = 1) { wifiLock.release() }

            // Further time advances must never renew a released lock.
            advanceTimeBy(WAKE_LOCK_RENEW_MS * 3)
            runCurrent()
            verify(exactly = 85) { wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS) }
        }
}
