// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.donate

import com.tinkernorth.dish.repository.mapBackedPrefs
import org.junit.Assert.assertFalse
import org.junit.Test

// A GitHub build's tips are paid on pages outside the app, so it holds no record of a supporter.
class GithubSupporterCheckTest {
    private val supporters: SupporterCheck get() = (TIP_OFFER as TipOffer.Ask).supporters

    @Test
    fun `a GitHub build counts no install as a supporter, so the pill keeps asking until dismissed`() {
        val (install, _) = mapBackedPrefs()

        assertFalse(supporters.isSupporter(install))
    }

    @Test
    fun `the record a Play build keeps of a supporter does not make a GitHub install one`() {
        val (install, _) = mapBackedPrefs(mutableMapOf("supporter_active" to true))

        assertFalse(supporters.isSupporter(install))
    }
}
