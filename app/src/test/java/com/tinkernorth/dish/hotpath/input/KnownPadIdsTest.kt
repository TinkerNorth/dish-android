// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.hotpath.input

import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import com.tinkernorth.dish.architecture.testing.freshAppInstanceOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.function.LongSupplier

private const val KNOWN_PAD_CYCLES = 2000

private class KnownPadLookupCycle :
    Runnable,
    LongSupplier {
    private val devices = mapOf(-1000 to "usb", 3 to "pad", 7 to "pad", 130 to "pad", 70000 to "pad")
    private val ids = knownPadIdsOf(devices)
    private var hits = 0L

    override fun run() {
        repeat(KNOWN_PAD_CYCLES) { i ->
            val probe = if ((i and 1) == 0) 7 else 999
            if (ids.isTakenFrom(devices) && probe in ids) hits++
        }
    }

    override fun getAsLong(): Long = hits
}

class KnownPadIdsTest {
    private val devices = mapOf(-1000 to "usb", 3 to "pad", 7 to "pad", 130 to "pad", 70000 to "pad")

    @Test
    fun `the snapshot answers every id as the map does`() {
        val ids = knownPadIdsOf(devices)
        val probes = (-2000..300) + listOf(Int.MIN_VALUE, -1, 0, 69999, 70000, 70001, Int.MAX_VALUE)
        for (id in probes) {
            assertEquals("id $id", devices.containsKey(id), id in ids)
        }
    }

    @Test
    fun `an empty registry knows no pad`() {
        val ids = knownPadIdsOf(emptyMap<Int, String>())
        assertFalse(0 in ids)
        assertFalse(-1000 in ids)
    }

    @Test
    fun `a snapshot is taken from its own map and no equal copy of it`() {
        val ids = knownPadIdsOf(devices)
        assertTrue(ids.isTakenFrom(devices))
        assertFalse(ids.isTakenFrom(devices.toMap()))
    }

    @Test
    fun `steady-state id checks allocate nothing per input event`() {
        val cycle = freshAppInstanceOf(KnownPadLookupCycle::class.java)
        val run = cycle as Runnable
        repeat(WARMUP_CYCLES) { run.run() }

        val allocated = fewestAllocatedBytesDuring(MEASURED_RUNS, run::run)

        assertTrue("probes hit the table", (cycle as LongSupplier).asLong > 0)
        assertEquals("expected zero bytes allocated across $KNOWN_PAD_CYCLES lookups", 0L, allocated)
    }

    private companion object {
        const val WARMUP_CYCLES = 20
        const val MEASURED_RUNS = 3
    }
}
