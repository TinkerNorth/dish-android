// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.connections

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.ui.main.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PairPinDialogPreShowTest {
    @Before
    fun markOnboardingComplete() {
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getSharedPreferences("user_preferences", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("onboarding_welcome_completed", true)
            .commit()
    }

    @Test
    fun setting_title_and_subtitle_before_show_does_not_crash_and_persists_after_show() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.onActivity(::assertDialogRetainsTitleAndSubtitle)
        }
    }

    private fun assertDialogRetainsTitleAndSubtitle(activity: MainActivity) {
        var cancelCalls = 0

        fun recordCancel() {
            cancelCalls++
        }

        val dialog = PairPinDialog(activity, onCancel = ::recordCancel) {}

        dialog.dishTitle = "TITLE"
        dialog.dishSubtitle = "SUBTITLE"

        assertEquals("TITLE", dialog.dishTitle.toString())
        assertEquals("SUBTITLE", dialog.dishSubtitle.toString())

        try {
            dialog.show()
            dialog.setBusy(true)

            assertEquals("TITLE", dialog.dishTitle.toString())
            assertEquals("SUBTITLE", dialog.dishSubtitle.toString())
            val cancelButton = dialog.findViewById<android.view.View>(com.tinkernorth.dish.R.id.btnPairCancel)
            org.junit.Assert.assertTrue(cancelButton.isEnabled)
            dialog.cancel()
            assertEquals(1, cancelCalls)
        } finally {
            dialog.dismiss()
        }
    }
}
