// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.usb

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PollRateStoreTest {
    @Test
    fun `quantizes measured poll rates to 5 Hz steps`() {
        assertEquals(0, quantizePollRateHz(0))
        assertEquals(0, quantizePollRateHz(-10))
        assertEquals(5, quantizePollRateHz(2))
        assertEquals(250, quantizePollRateHz(249))
        assertEquals(250, quantizePollRateHz(252))
        assertEquals(1000, quantizePollRateHz(998))
    }

    @Test
    fun `hysteresis suppresses jitter within 2 Hz around a live quantized rate and drops to zero immediately when idle`() {
        val store = PollRateStore()
        store.record(-1000, 250)
        val afterFirst = store.rates.value
        assertEquals(250, afterFirst[-1000])

        store.record(-1000, 248)
        assertSame(afterFirst, store.rates.value)
        store.record(-1000, 252)
        assertSame(afterFirst, store.rates.value)

        store.record(-1000, 245)
        assertEquals(245, store.currentRate(-1000))

        store.record(-1000, 0)
        assertEquals(0, store.currentRate(-1000))
    }

    @Test
    fun `retainOnly drops detached devices without re-emitting when already clean`() {
        val store = PollRateStore()
        store.record(-1000, 250)
        store.record(-1001, 500)
        val full = store.rates.value
        store.retainOnly(setOf(-1000, -1001))
        assertSame(full, store.rates.value)

        store.retainOnly(setOf(-1000))
        assertEquals(250, store.currentRate(-1000))
        assertNull(store.currentRate(-1001))
    }

    @Test
    fun `hasSubscribers and rateFor reflect active subscription lifecycle`() =
        runTest(StandardTestDispatcher()) {
            val store = PollRateStore()
            assertFalse(store.hasActiveSubscribers)

            val observed = mutableListOf<Int?>()
            val job = backgroundScope.launch { store.rateFor(-1000).collect(observed::add) }
            runCurrent()
            assertTrue(store.hasActiveSubscribers)

            store.record(-1000, 251)
            store.record(-1001, 500)
            runCurrent()
            assertEquals(listOf(null, 250), observed)

            job.cancel()
            runCurrent()
            assertFalse(store.hasActiveSubscribers)
        }
}
