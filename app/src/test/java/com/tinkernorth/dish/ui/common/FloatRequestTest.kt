// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatRequestTest {
    @Test
    fun `an intent that arrives for the first time is not a replay`() {
        assertFalse(isReplayed(isRecreated = false, launchFlags = Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @Test
    fun `the intent a screen is recreated with is a replay`() {
        assertTrue(isReplayed(isRecreated = true, launchFlags = Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @Test
    fun `the intent a task is reopened with from the recent apps is a replay`() {
        val fromRecents = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
        assertTrue(isReplayed(isRecreated = false, launchFlags = fromRecents))
    }
}
