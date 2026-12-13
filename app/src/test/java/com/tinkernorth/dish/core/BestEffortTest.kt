// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class BestEffortTest {
    @Test
    fun `bestEffort absorbs non-cancellation exceptions`() {
        var ran = false
        bestEffort {
            ran = true
            failWithIo()
        }
        assertTrue(ran)
    }

    @Test
    fun `bestEffort rethrows CancellationException`() {
        try {
            bestEffort(::failWithCancellation)
            fail("expected CancellationException to propagate")
        } catch (expected: CancellationException) {
            assertTrue(expected.message == "cancelled")
        }
    }
}

private fun failWithIo(): Unit = throw IOException("socket already closed")

private fun failWithCancellation(): Unit = throw CancellationException("cancelled")
