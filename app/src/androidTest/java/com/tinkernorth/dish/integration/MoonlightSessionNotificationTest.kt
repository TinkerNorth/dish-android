// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.NotificationManager
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tinkernorth.dish.runtime.MoonlightSessionService
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.notification.MOONLIGHT_NOTIFICATION_ID
import com.tinkernorth.dish.ui.main.MainActivity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.concurrent.thread

/**
 * The Moonlight session's notification goes with its service. Android takes it down as the service is
 * told to stop. The list of hosts the notification names changes a moment later, on another thread,
 * and until the main thread destroys the service, the service hears of it.
 */
@RunWith(AndroidJUnit4::class)
class MoonlightSessionNotificationTest : DirectPadDeviceTest() {
    private val service get() = Intent(context, MoonlightSessionService::class.java)

    private fun isPosted(): Boolean {
        val notifications = context.getSystemService(NotificationManager::class.java)
        return notifications.activeNotifications.any { it.id == MOONLIGHT_NOTIFICATION_ID }
    }

    @Test
    fun theNotificationGoesWithTheServiceThoughAHostLeavesAsItStops() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var moonlight: MoonlightConnectionManager
            scenario.onActivity { moonlight = it.eventDeps.moonlight }
            moonlight.publishSessionHosts(setOf(DEN, ATTIC))
            ContextCompat.startForegroundService(context, service)
            assertTrue("a running session should have its notification", await(condition = ::isPosted))

            instrumentation.runOnMainSync { stopAsAHostLeaves(moonlight) }

            assertTrue("the notification should go with the service", await(LEFTOVER_TIMEOUT_MS) { !isPosted() })
            moonlight.publishSessionHosts(emptySet())
        }
    }

    // On the main thread from end to end, so that the service is not destroyed before the host has left
    // and a collector on another thread has had the time to post.
    private fun stopAsAHostLeaves(moonlight: MoonlightConnectionManager) {
        context.stopService(service)
        assertTrue("Android should take the notification down", await { !isPosted() })
        thread { moonlight.publishSessionHosts(setOf(DEN)) }.join()
        Thread.sleep(COLLECTOR_MS)
    }

    private fun MoonlightConnectionManager.publishSessionHosts(hostIds: Set<String>) {
        val flow = fieldValue("_sessionHostIds")
        flow.javaClass.getMethod("setValue", Any::class.java).invoke(flow, hostIds)
    }

    private companion object {
        const val DEN = "moonlight:127.0.0.1"
        const val ATTIC = "moonlight:127.0.0.2"
        const val COLLECTOR_MS = 1_000L
        const val LEFTOVER_TIMEOUT_MS = 5_000L
    }
}
