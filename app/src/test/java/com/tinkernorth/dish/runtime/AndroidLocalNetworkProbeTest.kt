// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import android.content.Context
import android.content.pm.PackageInfo
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.store.LOCAL_NETWORK_ASKS_FILE
import com.tinkernorth.dish.source.store.USER_PREFERENCES_FILE
import com.tinkernorth.dish.source.store.verifyOnlyPrefsFile
import io.mockk.every
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// What Android was asked about the local network used to be in the file the stores share, which a
// backup takes to another phone.
class AndroidLocalNetworkProbeTest {
    private val own = mutableMapOf<String, Any?>()
    private val inTheSharedFile = mutableMapOf<String, Any?>(THEME to "dark")
    private val context = mapBackedPrefs(own).first
    private val shared = mapBackedPrefs(inTheSharedFile).first.getSharedPreferences(USER_PREFERENCES_FILE, Context.MODE_PRIVATE)

    private fun probeAfter(lastUpdateMs: Long): AndroidLocalNetworkProbe {
        val installed = PackageInfo()
        installed.firstInstallTime = FIRST_INSTALL_MS
        installed.lastUpdateTime = lastUpdateMs
        every { context.packageManager.getPackageInfo(any<String>(), any<Int>()) } returns installed
        return AndroidLocalNetworkProbe(context, shared)
    }

    @Test
    fun `an answer is kept in the file backups leave out`() {
        val probe = probeAfter(lastUpdateMs = FIRST_INSTALL_MS)

        probe.markRequested()
        probe.setDenied(true)

        assertTrue(probe.wasRequested())
        assertTrue(probe.isDenied())
        assertEquals(mapOf<String, Any?>(THEME to "dark"), inTheSharedFile)
        verifyOnlyPrefsFile(context, LOCAL_NETWORK_ASKS_FILE)
    }

    @Test
    fun `an update moves this phone's answers out of the shared file, once`() {
        inTheSharedFile += mapOf(REQUESTED to true, DENIED to true)

        val updated = probeAfter(lastUpdateMs = FIRST_INSTALL_MS + 1)

        assertTrue(updated.wasRequested())
        assertTrue(updated.isDenied())
        assertEquals(mapOf<String, Any?>(THEME to "dark"), inTheSharedFile)

        updated.setDenied(false)
        assertFalse("a later start should not bring the old answer back", probeAfter(FIRST_INSTALL_MS + 1).isDenied())
    }

    @Test
    fun `answers a backup brought to a new phone are dropped`() {
        inTheSharedFile += mapOf(REQUESTED to true, DENIED to true)

        val restored = probeAfter(lastUpdateMs = FIRST_INSTALL_MS)

        assertFalse(restored.wasRequested())
        assertFalse(restored.isDenied())
        assertEquals(mapOf<String, Any?>(THEME to "dark"), inTheSharedFile)
    }

    private companion object {
        const val FIRST_INSTALL_MS = 1_000L

        // The keys as the build that wrote them spelled them.
        const val REQUESTED = "local_network_permission_requested"
        const val DENIED = "local_network_permission_denied"
        const val THEME = "theme_mode"
    }
}
