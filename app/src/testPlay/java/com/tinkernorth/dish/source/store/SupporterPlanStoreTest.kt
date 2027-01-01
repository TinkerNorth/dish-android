// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.di.USER_PREFERENCES_NAME
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.billing.ExpectedPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SupporterPlanStoreTest {
    private fun newStore(): Pair<SupporterPlanStore, MutableMap<String, Any?>> {
        val (ctx, backing) = mapBackedPrefs()
        val prefs = ctx.getSharedPreferences(USER_PREFERENCES_NAME, 0)
        return SupporterPlanStore(prefs) to backing
    }

    @Test
    fun `planFor returns null until a matching purchase token is remembered`() {
        val (store, _) = newStore()
        assertNull(store.planFor("token-a"))

        store.remember(purchaseToken = "token-a", basePlanId = "monthly-5")

        assertEquals("monthly-5", store.planFor("token-a"))
        assertNull(store.planFor("token-b"))
    }

    @Test
    fun `remember overwrites the previous token and plan cleanly`() {
        val (store, _) = newStore()
        store.remember(purchaseToken = "token-old", basePlanId = "monthly-1")
        store.remember(purchaseToken = "token-new", basePlanId = "monthly-10")

        assertNull(store.planFor("token-old"))
        assertEquals("monthly-10", store.planFor("token-new"))
    }

    @Test
    fun `expect, expected, and forgetExpected round-trip pending plan changes`() {
        val (store, _) = newStore()
        assertNull(store.expected())

        store.expect(basePlanId = "monthly-25", replacingToken = "token-old")
        assertEquals(ExpectedPlan(basePlanId = "monthly-25", replacingToken = "token-old"), store.expected())

        store.expect(basePlanId = "monthly-5", replacingToken = null)
        assertEquals(ExpectedPlan(basePlanId = "monthly-5", replacingToken = null), store.expected())

        store.forgetExpected()
        assertNull(store.expected())
    }
}
