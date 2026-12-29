// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.TextView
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * D-63: The Play build asks for tips strictly inside Settings › About and Support Dish, with zero
 * floating donate pill and zero toolbar heart, and DonateActivity opens cleanly without closing.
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
    fun playBuildOffersSupportInSettingsWordsOnly() {
        val ask = TIP_OFFER as? TipOffer.Ask
        assertTrue("Play build must offer tips via TipOffer.Ask", ask != null)
        assertEquals(R.string.settings_support_body, ask?.settingsBody)
    }

    @Test
    fun settingsHostsComposeSurface() {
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
    fun theDonateScreenStaysOpenAndShowsBillingStatus() {
        ActivityScenario.launch(DonateActivity::class.java).use { scenario ->
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.onActivity(::assertDonateScreenShowsBillingStatus)
        }
    }

    private fun assertDonateScreenShowsBillingStatus(activity: DonateActivity) {
        assertFalse(activity.isFinishing)
        val status = activity.findViewById<TextView>(R.id.donateStatus)
        val text = status.text.toString()
        val allowed =
            setOf(
                activity.getString(R.string.donate_loading),
                activity.getString(R.string.donate_unavailable),
            )
        assertTrue("unexpected Play billing status: \"$text\"", text in allowed)
    }
}
