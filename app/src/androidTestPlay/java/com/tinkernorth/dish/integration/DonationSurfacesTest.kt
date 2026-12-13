// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.donate.DonateActivity
import com.tinkernorth.dish.ui.settings.SettingsActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Play build asks for tips through Google Play Billing. Settings carries every donation
 * surface a layout has (the toolbar heart on a phone, the floating pill and the support card
 * everywhere), each in the Play flavor's own words, and DonateActivity opens cleanly without
 * closing itself even when Play Billing is unavailable on an emulator.
 */
@RunWith(AndroidJUnit4::class)
class DonationSurfacesTest {
    @Before
    fun bringBackTheDonatePill() {
        donatePillMemory().edit().remove(DISMISSED_AT).commit()
    }

    @After
    fun putAwayTheDonatePill() {
        donatePillMemory().edit().putLong(DISMISSED_AT, System.currentTimeMillis()).commit()
    }

    @Test
    fun settingsShowsTheToolbarHeartWhereTheLayoutHasOne() {
        onSettings { activity ->
            val heart = activity.findViewById<View>(R.id.btnDonate)
            assumeTrue("the tablet Settings layout has no toolbar heart", heart != null)
            assertEquals(View.VISIBLE, heart.visibility)
        }
    }

    @Test
    fun settingsShowsTheSupportCardInTheFlavorsWords() {
        onSettings { activity ->
            val card = activity.findViewById<View>(R.id.cardSupport)
            val body = card.findViewById<TextView>(R.id.cardRowSubtitle).text.toString()

            assertEquals(View.VISIBLE, card.visibility)
            assertEquals(activity.getString(R.string.settings_support_body), body)
        }
    }

    @Test
    fun settingsShowsTheDonatePillInTheFlavorsWords() {
        onSettings { activity ->
            val pill = activity.findViewById<View>(R.id.donatePill)
            val ask = pill.findViewById<TextView>(R.id.donatePillAsk).text.toString()

            assertEquals(activity.getString(R.string.donate_bar_ask), ask)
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

    private fun donatePillMemory() =
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getSharedPreferences(DONATE_PILL_PREFS, Context.MODE_PRIVATE)

    private fun onSettings(check: (SettingsActivity) -> Unit) {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario -> scenario.onActivity { check(it) } }
    }

    private companion object {
        const val DONATE_PILL_PREFS = "user_preferences"
        const val DISMISSED_AT = "donate_pill_dismissed_at"
    }
}
