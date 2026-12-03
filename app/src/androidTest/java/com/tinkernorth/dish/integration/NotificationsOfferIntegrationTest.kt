// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.os.Build
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.common.OFFER_TAG
import com.tinkernorth.dish.ui.main.BaseInputOverlayActivity
import com.tinkernorth.dish.ui.main.MainActivity
import com.tinkernorth.dish.ui.main.MouseOverlayActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The offer Dish makes once, the first time a Direct pad plays while its notifications are off: on
 * whatever screen is in front, with a way to bring up Android's prompt and a way to decline that
 * says where notifications can be turned on later. On a fresh install nothing has asked, so these
 * start with notifications off.
 */
@RunWith(AndroidJUnit4::class)
class NotificationsOfferIntegrationTest : DirectPadDeviceTest() {
    override val startsWithNotificationsAllowed: Boolean get() = false

    @Before
    fun onlyWhereAndroidAsks() {
        assumeTrue("Android asks for notifications from API 33", Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
    }

    private fun FragmentActivity.offer(): DialogFragment? = supportFragmentManager.findFragmentByTag(OFFER_TAG) as DialogFragment?

    private fun <A : FragmentActivity> ActivityScenario<A>.isOffered(): Boolean {
        val shown = AtomicBoolean()
        onActivity { shown.set(it.offer()?.dialog?.isShowing == true) }
        return shown.get()
    }

    private fun <A : FragmentActivity> ActivityScenario<A>.answer(button: Int) =
        onActivity { activity -> (checkNotNull(activity.offer()).dialog as AlertDialog).getButton(button).performClick() }

    private fun <A : Activity> ActivityScenario<A>.messageShown(): String {
        val text = AtomicReference("")
        onActivity {
            text.set(
                it
                    .findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
                    ?.text
                    ?.toString()
                    .orEmpty(),
            )
        }
        return text.get()
    }

    @Test
    fun theFirstDirectPadToPlayWithNotificationsOffBringsTheOffer() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(QUIET_MS)
            assertFalse("with nothing playing nothing is offered", scenario.isOffered())

            aDirectPadBoundToASatellite()

            assertTrue("the offer should come up once the Direct pad plays", await { scenario.isOffered() })
        }
    }

    @Test
    fun notNowSaysWhereToTurnThemOnLaterAndTheOfferDoesNotComeBack() {
        aDirectPadBoundToASatellite()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue(await { scenario.isOffered() })

            scenario.answer(DialogInterface.BUTTON_NEGATIVE)

            assertTrue(
                "declining should say where notifications are turned on later",
                await { scenario.messageShown() == context.getString(R.string.notifications_later) },
            )
            scenario.recreate()
            Thread.sleep(QUIET_MS)
            assertFalse("an offer answered once is not made again", scenario.isOffered())
        }
    }

    @Test
    fun turnOnBringsUpAndroidsPrompt() {
        aDirectPadBoundToASatellite()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue(await { scenario.isOffered() })

            scenario.answer(DialogInterface.BUTTON_POSITIVE)

            assertTrue(
                "Android's prompt should come up; on top of Dish's tasks: ${onTopOfDishsTasks(context)}",
                await(timeoutMs = PROMPT_TIMEOUT_MS) { androidsPromptIsUp(context) },
            )
            closeDishsTasks(context)
        }
    }

    @Test
    fun withNotificationsAllowedNothingIsOffered() {
        allowNotifications()
        aDirectPadBoundToASatellite()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue(await(condition = ::isPlaying))
            Thread.sleep(QUIET_MS)

            assertFalse("there is nothing to offer", scenario.isOffered())
        }
    }

    @Test
    fun theOfferComesUpOnTheMouseScreenToo() {
        val satellite = aDirectPadBoundToASatellite()
        val mouse =
            Intent(context, MouseOverlayActivity::class.java)
                .putExtra(BaseInputOverlayActivity.EXTRA_CONNECTION_ID, satelliteConnectionIdFor(satellite.server()))
        ActivityScenario.launch<MouseOverlayActivity>(mouse).use { scenario ->
            assertTrue("the offer should come up over the mouse screen", await { scenario.isOffered() })
        }
    }
}
