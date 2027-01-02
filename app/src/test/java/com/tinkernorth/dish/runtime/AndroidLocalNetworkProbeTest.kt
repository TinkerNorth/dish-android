// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.store.LOCAL_NETWORK_ASKS_FILE
import com.tinkernorth.dish.source.store.verifyOnlyPrefsFile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidLocalNetworkProbeTest {
    @Test
    fun `answers default to false and persist only in the file backups leave out`() {
        val backing = mutableMapOf<String, Any?>()
        val (context, _) = mapBackedPrefs(backing)
        val probe = AndroidLocalNetworkProbe(context)

        assertFalse(probe.wasRequested())
        assertFalse(probe.isDenied())

        probe.markRequested()
        probe.setDenied(true)

        assertTrue(probe.wasRequested())
        assertTrue(probe.isDenied())
        verifyOnlyPrefsFile(context, LOCAL_NETWORK_ASKS_FILE)

        probe.setDenied(false)
        assertFalse(probe.isDenied())
    }
}
