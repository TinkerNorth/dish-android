// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.repository

import com.tinkernorth.dish.core.model.TOUCHPAD_MODES
import com.tinkernorth.dish.core.model.TOUCHPAD_MODE_DS4
import com.tinkernorth.dish.core.model.TOUCHPAD_MODE_MOUSE
import com.tinkernorth.dish.core.model.TOUCHPAD_MODE_OFF
import org.junit.Assert.assertEquals
import org.junit.Test

class TouchpadModeValueTest {
    @Test
    fun `TOUCHPAD_MODES holds exactly the declared modes, in wire order`() {
        assertEquals(listOf(TOUCHPAD_MODE_OFF, TOUCHPAD_MODE_DS4, TOUCHPAD_MODE_MOUSE), TOUCHPAD_MODES)
    }
}
