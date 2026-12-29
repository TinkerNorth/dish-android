// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.dishGridColumnsFor
import org.junit.Assert.assertEquals
import org.junit.Test

class LandscapeHierarchyUnitTest {
    private fun samplePcDetailUi(
        activePairingPin: String? = null,
        identityChanged: Boolean = false,
        showLiveTelemetry: Boolean = false,
    ): PcDetailUi =
        PcDetailUi(
            id = "sat:1",
            name = "Gaming PC",
            kindLabel = "Satellite",
            address = "192.168.1.10",
            status = DishStatusUi(DishMarkKind.DOT, DishTone.SUCCESS, "Connected"),
            sessionSummary = "Connected",
            pointerSummary = "Ready",
            ownSlots = 0,
            otherSlots = 0,
            maxSlots = 4,
            showSlotMeter = true,
            boundControllerNames = emptyList(),
            screenAndSound = PcScreenAndSoundUi(screenLabel = "Allowed", allowed = true),
            activePairingPin = activePairingPin,
            identityChanged = identityChanged,
            showLiveTelemetry = showLiveTelemetry,
        )

    @Test
    fun `screenAndSoundItemIndexFor accounts for activePairingPin banner (LH-AND-12)`() {
        val withoutPin = samplePcDetailUi(activePairingPin = null)
        val withPin = samplePcDetailUi(activePairingPin = "4821")
        assertEquals(2, screenAndSoundItemIndexFor(withoutPin, isTelevision = false))
        assertEquals(3, screenAndSoundItemIndexFor(withPin, isTelevision = false))
        assertEquals(1, screenAndSoundItemIndexFor(withoutPin, isTelevision = true))
        assertEquals(2, screenAndSoundItemIndexFor(withPin, isTelevision = true))
    }

    @Test
    fun `post-rail cutout canvas width selects 2 columns cleanly on 915dp landscape phone (LH-AND-09)`() {
        // 915dp - 80dp nav rail - ~48dp cutout = ~787dp canvas; minus 48dp page insets = 739dp -> 2 columns.
        assertEquals(2, dishGridColumnsFor(availableContentWidth = 739.dp, maxColumns = 2))
        // Narrower post-cutout viewport (< 672dp) safely drops to 1 column without clipping cards.
        assertEquals(1, dishGridColumnsFor(availableContentWidth = 600.dp, maxColumns = 2))
    }
}
