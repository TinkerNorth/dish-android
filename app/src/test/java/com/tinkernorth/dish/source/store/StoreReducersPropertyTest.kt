// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.fakes.PropGen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreReducersPropertyTest {
    @Test
    fun `withEntryIfAbsent and withoutEntry preserve reference identity on no-ops and map semantics across 3000 ops`() {
        val rng = PropGen()
        val seed = rng.initialSeed
        val keys = List(16) { "k-$it" }

        var current: Map<String, Int> = emptyMap()
        val oracle = LinkedHashMap<String, Int>()

        for (step in 0 until 3_000) {
            val key = rng.pick(keys)
            if (rng.nextBoolean()) {
                val value = step
                val existed = key in oracle
                val next = withEntryIfAbsent(current, key, value)
                if (existed) {
                    assertSame("seed=$seed step=$step no-op insert must return same map reference", current, next)
                    assertEquals("seed=$seed step=$step value preserved", oracle[key], next[key])
                } else {
                    oracle[key] = value
                    assertEquals("seed=$seed step=$step inserted value", value, next[key])
                    assertTrue("seed=$seed step=$step key present", key in next)
                }
                current = next
            } else {
                val existed = key in oracle
                val next = withoutEntry(current, key)
                if (!existed) {
                    assertSame("seed=$seed step=$step no-op remove must return same map reference", current, next)
                } else {
                    oracle.remove(key)
                    assertFalse("seed=$seed step=$step key removed", key in next)
                }
                current = next
            }
            assertEquals("seed=$seed step=$step matches oracle", oracle, current)
        }
    }
}
