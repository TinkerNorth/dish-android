// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

// What one file holds for the whole app: a second holder would not hear of a change to the first.
class SingleOwnerRulesTest {
    private val layout = discoverRepoLayout()
    private val sources = layout.productionKotlinFiles().associate { layout.relativePath(it) to it.readText() }

    private fun filesHolding(text: String): List<String> = sources.filterValues { text in it }.keys.map { it.substringAfterLast('/') }

    @Test
    fun `the preferences file the stores share is named once`() {
        assertEquals(listOf("AppModule.kt"), filesHolding("\"user_preferences\""))
    }
}
