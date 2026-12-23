// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.source.inputrate.SlotInputRates
import com.tinkernorth.dish.ui.kit.DishBindingCardUi
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.ControllerSlot
import com.tinkernorth.dish.ui.main.SlotAssignment
import com.tinkernorth.dish.ui.main.SlotInputType
import com.tinkernorth.dish.ui.screens.HomeBindingCardItem
import com.tinkernorth.dish.ui.screens.bindingCardUiFrom
import com.tinkernorth.dish.ui.theme.DishTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BindingCardRenderTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun narrowCardShowsBothRatesAndSpeaksFeaturesBeyondTheEllipsis() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val physical = cardWithRates("7", SlotInputType.PHYSICAL)
        val virtual = cardWithRates(VIRTUAL_SLOT_ID, SlotInputType.VIRTUAL)
        val card = mutableStateOf(physical)
        compose.setContent { NarrowCard(card.value) }
        assertVisibleRate("500 Hz")
        assertVisibleRate("250 Hz")
        assertVisibleRate("4 ms")
        compose.onAllNodesWithText("…", useUnmergedTree = true).onLast().assertIsDisplayed()
        compose.onNodeWithContentDescription(physical.fromDestination.description).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.feature_haptic_audio), substring = true).assertIsDisplayed()
        compose.runOnIdle { card.value = virtual }
        assertVisibleRate("250 Hz")
        assertVisibleRate("≤120 Hz")
        assertVisibleRate("4 ms")
        compose.onNodeWithText("500 Hz", substring = true).assertDoesNotExist()
    }

    private fun assertVisibleRate(sample: String) {
        compose.onNodeWithText(sample, substring = true, useUnmergedTree = true).assertIsDisplayed()
    }
}

private fun cardWithRates(
    slotId: String,
    type: SlotInputType,
): DishBindingCardUi {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val pc = ConnectionSummary("sat", ConnectionKind.SATELLITE, "Gaming PC", "", LinkState.Connected, listOf(slotId))
    val all = CapabilitySet(Feature.entries.toSet())
    val row =
        ControllerRow(
            slot = ControllerSlot(slotId, type, "Controller", boundConnectionId = pc.id, boundStatus = pc),
            connections = listOf(pc),
            motionCap = SlotCapabilities(all, all, all, all, all, CapabilitySet.EMPTY),
            inputRates = SlotInputRates(controllerHz = 500, gyroHz = 250),
            screenPeakHz = 120,
            slotAssignment = SlotAssignment(slotNumber = 1, registered = true),
        )
    return requireNotNull(bindingCardUiFrom(context, row, rttMs = 4L))
}

@Composable
private fun NarrowCard(card: DishBindingCardUi) {
    DishTheme {
        HomeBindingCardItem(card = card, onIntent = {}, modifier = Modifier.width(232.dp))
    }
}
