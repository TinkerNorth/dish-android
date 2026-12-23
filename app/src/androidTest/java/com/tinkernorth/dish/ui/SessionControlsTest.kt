// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishSessionBar
import com.tinkernorth.dish.ui.kit.DishSessionBarUi
import com.tinkernorth.dish.ui.kit.DishSessionEntryUi
import com.tinkernorth.dish.ui.kit.dishListOf
import com.tinkernorth.dish.ui.theme.DishTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionControlsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun onlyAnArmedMicExposesMuteAndTracksTheSwitch() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val mute = context.getString(R.string.mic_action_mute)
        val unmute = context.getString(R.string.mic_action_unmute)
        val ui = mutableStateOf(DishSessionBarUi(visible = true, summaryText = "Den", canDim = true))
        compose.setContent { SessionControlsHost(ui, mutableListOf()) }
        compose.onNodeWithContentDescription(mute).assertDoesNotExist()
        compose.onNodeWithContentDescription(unmute).assertDoesNotExist()
        compose.runOnIdle { ui.value = ui.value.copy(micLive = true) }
        compose.onNodeWithContentDescription(mute).performClick()
        compose.onNodeWithContentDescription(unmute).performClick()
        compose.onNodeWithContentDescription(mute).assertExists()
    }

    @Test
    fun collapsedControlsHaveNoTextAndOnlyExpandedRowsCanPickBetweenPcs() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val expand = context.getString(R.string.session_bar_expand)
        val collapse = context.getString(R.string.session_bar_collapse)
        val office = DishSessionEntryUi("office", "Office", 1, "1 pad", false)
        val den = DishSessionEntryUi("den", "Den", 1, "1 pad", true)
        val mouseOnDen = context.getString(R.string.session_bar_open_mouse_on, den.pcName)
        val ui =
            mutableStateOf(
                DishSessionBarUi(
                    visible = true,
                    summaryText = "2 PCs",
                    canDim = true,
                    entries = dishListOf(office, den),
                ),
            )
        val opened = mutableListOf<String?>()
        compose.setContent { SessionControlsHost(ui, opened) }
        compose.onAllNodesWithText("2 PCs").assertCountEquals(0)
        compose.onAllNodesWithText("Dim").assertCountEquals(0)
        compose.onNodeWithContentDescription(mouseOnDen).assertDoesNotExist()
        compose.onNodeWithContentDescription(expand, substring = true).performClick()
        compose.onNodeWithText("2 PCs").assertExists()
        compose.onNodeWithContentDescription(mouseOnDen).performClick()
        compose.onNodeWithContentDescription(collapse).performClick()
        compose.onNodeWithText("2 PCs").assertDoesNotExist()
        compose.runOnIdle { ui.value = ui.value.copy(entries = dishListOf(den), canOpenMouse = true, summaryText = "Den") }
        compose.onNodeWithContentDescription(mouseOnDen).performClick()
        compose.onNodeWithContentDescription(expand, substring = true).performClick()
        compose.onNodeWithText("Den").assertExists()
        compose.runOnIdle { ui.value = DishSessionBarUi() }
        compose.onNodeWithContentDescription(collapse).assertDoesNotExist()
        assertEquals(listOf("den", "den"), opened)
    }
}

@Composable
private fun SessionControlsHost(
    ui: MutableState<DishSessionBarUi>,
    opened: MutableList<String?>,
) {
    DishTheme {
        DishSessionBar(
            ui = ui.value,
            micLiveLabel = "Mic live",
            openMouseLabel = stringResource(R.string.dish_open_mouse),
            dimLabel = "Dim",
            onOpenMouse = { opened += it },
            onDimNow = {},
            onToggleMicMute = { ui.value = ui.value.copy(micMuted = !ui.value.micMuted) },
        )
    }
}
