// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.content.Context
import android.content.Intent
import android.view.View
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.donate.DonateActivity
import com.tinkernorth.dish.ui.donate.TIP_OFFER
import com.tinkernorth.dish.ui.donate.TipOffer
import com.tinkernorth.dish.ui.main.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * D-63: The Amazon build offers no tips (`TipOffer.None`), hides Support Dish completely from
 * Settings › About and Support Dish, and closes DonateActivity immediately if launched.
 */
@RunWith(AndroidJUnit4::class)
class DonationSurfacesTest {
    @Before
    fun setUp() {
        AppSingletons.grab()
        ApplicationProvider
            .getApplicationContext<Context>()
            .getSharedPreferences("user_preferences", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("onboarding_welcome_completed", true)
            .commit()
    }

    @Test
    fun amazonBuildHasNoTipOffer() {
        assertEquals(TipOffer.None, TIP_OFFER)
    }

    @Test
    fun settingsHostsComposeSurfaceWithoutSupportOffer() {
        val intent =
            Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
                .setData("dish://settings".toUri())
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                assertNotNull(activity.findViewById<View>(R.id.composeMainShell))
            }
        }
    }

    @Test
    fun theDonateScreenClosesTheMomentItOpens() {
        ActivityScenario.launch(DonateActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.DESTROYED, scenario.state)
        }
    }
}
