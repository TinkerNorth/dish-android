// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.EndReason
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocalEndingStoreTest {
    @Test
    fun `records local ending, reads purely via activeLocalEndingFor, and expires via scheduled timer`() =
        runTest {
            var nowMs = 1_000L
            val store = LocalEndingStore(scope = this, clockMs = { nowMs })

            store.record("pc-1", EndReason.LAUNCH_FAILED, app = "steam", currentEpoch = 5L)
            assertEquals(EndReason.LAUNCH_FAILED, store.activeFor("pc-1")?.reason)
            assertEquals("steam", store.activeFor("pc-1")?.app)
            assertTrue("pc-1" in store.localEndings.value)

            nowMs += LOCAL_ENDING_TTL_MS + 1L
            assertNull(store.activeFor("pc-1"))
            assertTrue("pc-1" in store.localEndings.value)

            advanceTimeBy(LOCAL_ENDING_TTL_MS + 1L)
            runCurrent()
            assertFalse("pc-1" in store.localEndings.value)
        }

    @Test
    fun `clear removes entry and cancels pending expiry timer`() =
        runTest {
            val store = LocalEndingStore(scope = this, clockMs = { 5_000L })

            store.record("pc-1", EndReason.VIEWER_FAILED, app = null, currentEpoch = 2L)
            assertTrue("pc-1" in store.localEndings.value)

            store.clear("pc-1")
            assertNull(store.activeFor("pc-1"))
            assertFalse("pc-1" in store.localEndings.value)
        }

    @Test
    fun `re-recording replaces earlier timer so newer ending survives first deadline`() =
        runTest {
            var nowMs = 1_000L
            val store = LocalEndingStore(scope = this, clockMs = { nowMs })

            store.record("pc-1", EndReason.LAUNCH_FAILED, app = "a", currentEpoch = 1L)
            advanceTimeBy(LOCAL_ENDING_TTL_MS / 2)
            nowMs += LOCAL_ENDING_TTL_MS / 2
            store.record("pc-1", EndReason.VIEWER_FAILED, app = "b", currentEpoch = 2L)

            advanceTimeBy(LOCAL_ENDING_TTL_MS / 2 + 100L)
            nowMs += LOCAL_ENDING_TTL_MS / 2 + 100L
            runCurrent()

            assertEquals(EndReason.VIEWER_FAILED, store.activeFor("pc-1")?.reason)
            assertEquals("b", store.activeFor("pc-1")?.app)

            advanceTimeBy(LOCAL_ENDING_TTL_MS)
            runCurrent()
            assertFalse("pc-1" in store.localEndings.value)
        }
}
