// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionsInputTest {
    @Test
    fun `an empty pin is refused`() {
        assertFalse(isValidPin(""))
        assertFalse(isValidPin(null))
    }

    @Test
    fun `a typed pin is accepted`() {
        assertTrue(isValidPin("1234"))
    }
}
