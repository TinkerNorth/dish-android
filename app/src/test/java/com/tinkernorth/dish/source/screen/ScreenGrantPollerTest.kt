// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.source.store.ScreenAccess
import com.tinkernorth.dish.source.store.ScreenNoticeStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenGrantPollerTest {
    private class FakePollerHost(
        private val pollerRef: AtomicReference<ScreenGrantPoller?> = AtomicReference(null),
        private val failFirstRead: Boolean = false,
    ) : ScreenGrantPollerHost {
        var readCalls = 0
        var releaseCalls = 0

        override suspend fun releaseViewer() {
            releaseCalls += 1
        }

        override suspend fun readSettlingTerminal(): Boolean {
            readCalls += 1
            if (failFirstRead && readCalls < 2) return false
            val epoch = if (readCalls <= 2) 1L else 2L
            pollerRef.get()?.noteAdoptedEpoch(epoch)
            return true
        }
    }

    @Test
    fun `follow retries transient read failures with backoff and re-reads only on novel epochs`() =
        runTest {
            val screens = PcScreenStore()
            val notices = ScreenNoticeStore()
            val pollerRef = AtomicReference<ScreenGrantPoller?>(null)
            val host = FakePollerHost(pollerRef = pollerRef, failFirstRead = true)
            val poller =
                ScreenGrantPoller(
                    id = "sat:1",
                    screens = screens,
                    notices = notices,
                    host = host,
                    accessGraceMs = 500L,
                    firstReadPauseMs = 100L,
                    longestReadPauseMs = 400L,
                )
            pollerRef.set(poller)

            val job =
                backgroundScope.launch {
                    poller.follow(ScreenAccess(handle = 7, grant = ScreenGrant(asked = true, granted = true)))
                }
            runCurrent()
            assertEquals(1, host.readCalls)

            advanceTimeBy(100L)
            runCurrent()
            assertEquals(2, host.readCalls)

            // Duplicate epoch 1 notice is ignored; epoch 2 triggers a fresh read.
            notices.note(sessionHandle = 7, epoch = 1L)
            runCurrent()
            assertEquals(2, host.readCalls)

            notices.note(sessionHandle = 7, epoch = 2L)
            runCurrent()
            assertEquals(3, host.readCalls)
            assertEquals(0, host.releaseCalls)
            job.cancel()
        }

    @Test
    fun `follow waits accessGraceMs before clearing on null access and clears immediately on refusal`() =
        runTest {
            val screens = PcScreenStore()
            val notices = ScreenNoticeStore()
            val host = FakePollerHost()
            val poller =
                ScreenGrantPoller(
                    id = "sat:1",
                    screens = screens,
                    notices = notices,
                    host = host,
                    accessGraceMs = 500L,
                )
            val refusal = ScreenGrant(asked = true, granted = false, denyReason = ScreenGrant.DENY_DISABLED_BY_HOST)
            poller.follow(ScreenAccess(handle = 1, grant = refusal))
            assertEquals(1, host.releaseCalls)
            assertEquals(refusal, screens.screenOf("sat:1")?.grant)

            val nullJob = backgroundScope.launch { poller.follow(null) }
            advanceTimeBy(499L)
            runCurrent()
            assertEquals(1, host.releaseCalls)
            assertEquals(refusal, screens.screenOf("sat:1")?.grant)

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(2, host.releaseCalls)
            assertNull(screens.screenOf("sat:1"))
            nullJob.cancel()
        }

    @Test
    fun `isTerminalReadAnswer stops retry on Ok, NotGranted, and HTTP 401 only`() {
        assertTrue(isTerminalReadAnswer(ScreenAnswer.Ok(ScreenState(epoch = 1L))))
        assertTrue(isTerminalReadAnswer(ScreenAnswer.NotGranted))
        assertTrue(isTerminalReadAnswer(ScreenAnswer.Refused(HttpURLConnection.HTTP_UNAUTHORIZED)))
        assertFalse(isTerminalReadAnswer(ScreenAnswer.Unreachable))
        assertFalse(isTerminalReadAnswer(ScreenAnswer.Refused(HttpURLConnection.HTTP_INTERNAL_ERROR)))
    }
}
