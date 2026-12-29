// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.StrictMode
import android.os.strictmode.Violation
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.integration.AppSingletons
import com.tinkernorth.dish.ui.diagnostics.DiagnosticsActivity
import com.tinkernorth.dish.ui.main.MainActivity
import com.tinkernorth.dish.ui.onboarding.HelpActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor

/**
 * Verifies that launching, recreating, and closing every primary Dish screen leaves no leaked
 * Activities, BroadcastReceivers/ServiceConnections, SQLite objects, or Closeables under
 * StrictMode VmPolicy.
 */
@RunWith(AndroidJUnit4::class)
class StrictModeLifecycleTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val violations = CopyOnWriteArrayList<Violation>()
    private var previousPolicy: StrictMode.VmPolicy? = null

    @Before
    fun setUp() {
        assumeTrue("StrictMode penaltyListener requires API 28+", Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
        AppSingletons.grab()
        context
            .getSharedPreferences("user_preferences", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("onboarding_welcome_completed", true)
            .putLong("donate_pill_dismissed_at", System.currentTimeMillis())
            .commit()
        violations.clear()
        previousPolicy = StrictMode.getVmPolicy()
        val policy =
            StrictMode.VmPolicy
                .Builder()
                .detectActivityLeaks()
                .detectLeakedClosableObjects()
                .detectLeakedRegistrationObjects()
                .detectLeakedSqlLiteObjects()
                .penaltyListener(DirectExecutor(), ViolationCollector(violations))
                .build()
        StrictMode.setVmPolicy(policy)
    }

    @After
    fun tearDown() {
        previousPolicy?.let(StrictMode::setVmPolicy)
    }

    @Test
    fun primaryScreens_recreateAndCloseWithoutVmLeaks() {
        exercise(Intent(context, MainActivity::class.java))
        exercise(
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse("dish://connections")),
        )
        exercise(
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse("dish://settings")),
        )
        exercise(
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse("dish://bindings/$VIRTUAL_SLOT_ID")),
        )
        exercise(Intent(context, HelpActivity::class.java))
        exercise(Intent(context, DiagnosticsActivity::class.java))

        instrumentation.waitForIdleSync()

        val summary = violations.map { violation -> "${violation.javaClass.simpleName}: ${violation.message}" }
        assertEquals("StrictMode detected VM leaks across screen lifecycles", emptyList<String>(), summary)
    }

    private fun exercise(intent: Intent) {
        ActivityScenario.launch<Activity>(intent).use { scenario ->
            instrumentation.waitForIdleSync()
            scenario.recreate()
            instrumentation.waitForIdleSync()
        }
        instrumentation.waitForIdleSync()
    }

    private class DirectExecutor : Executor {
        override fun execute(command: Runnable) {
            command.run()
        }
    }

    private class ViolationCollector(
        private val target: CopyOnWriteArrayList<Violation>,
    ) : StrictMode.OnVmViolationListener {
        override fun onVmViolation(v: Violation) {
            target.add(v)
        }
    }
}
