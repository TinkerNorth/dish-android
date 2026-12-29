// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishOverlayDetailTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishPredictiveBackContainer
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishStatusMark
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.TV_HALO_GUTTER
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.rememberDishClearedContentPadding
import com.tinkernorth.dish.ui.kit.rememberTvBringIntoViewSpec
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Dedicated hardware Controller Detail screen (D-88): 100% immediate apply — ZERO Save button,
 * ZERO bottom Draft footer, ZERO dirty-draft leave guard.
 *
 * Sections:
 * 1. Top Binding summary card (`Open binding ›` or filled `Bind` jumping to [EditBindingScreen])
 * 2. Immediate `Input path` (`Standard` | `Direct`) for USB Direct-capable controllers
 * 3. Per-controller hardware features (filtered to features supported on this transport, including
 *    per-controller `Light bar`)
 * 4. On-screen controller ONLY (`Pad skin`, `PadArrange`, `Show pad title bar`)
 * 5. Hardware capabilities readout
 * 6. Dead zones & Button remap (physical), live hardware input telemetry leaf, and `Check buttons`
 */
@Composable
fun ControllerDetailScreen(
    ui: ControllerDetailUi,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onIntent: (ControllerDetailIntent) -> Unit,
    modifier: Modifier = Modifier,
    directPollBadge: (@Composable () -> Unit)? = null,
    hardwareTelemetry: (@Composable () -> Unit)? = null,
) {
    val listState = remember(ui.slotId) { LazyListState() }
    val isTv = LocalIsTelevision.current
    if (isTv) {
        BackHandler(enabled = true, onBack = onBack)
        TvControllerDetailBody(
            ui = ui,
            listState = listState,
            directPollBadge = directPollBadge,
            hardwareTelemetry = hardwareTelemetry,
            onIntent = onIntent,
            modifier = modifier,
        )
        return
    }

    DishPredictiveBackContainer(
        enabled = showBackButton,
        onBack = onBack,
        modifier = modifier.fillMaxSize(),
    ) {
        Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) {
            DishOverlayDetailTopAppBarContainer(
                title = ui.name,
                subtitle = ui.transportLabel,
                showBackButton = showBackButton,
                backDescription = stringResource(id = R.string.action_back),
                onBack = onBack,
                resetKey = ui.slotId,
                actions = { ControllerDetailStatusAction(status = ui.status) },
                modifier = Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize(),
            ) { topBarPadding ->
                ControllerDetailBody(
                    ui = ui,
                    listState = listState,
                    topBarPadding = topBarPadding,
                    directPollBadge = directPollBadge,
                    hardwareTelemetry = hardwareTelemetry,
                    onIntent = onIntent,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
private fun TvControllerDetailBody(
    ui: ControllerDetailUi,
    listState: LazyListState,
    directPollBadge: (@Composable () -> Unit)?,
    hardwareTelemetry: (@Composable () -> Unit)?,
    onIntent: (ControllerDetailIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bringIntoViewSpec = rememberTvBringIntoViewSpec()
    CompositionLocalProvider(LocalBringIntoViewSpec provides bringIntoViewSpec) {
        LazyColumn(
            state = listState,
            contentPadding =
                PaddingValues(
                    start = TV_HALO_GUTTER,
                    top = TV_SAFE_VERTICAL,
                    end = TV_SAFE_HORIZONTAL,
                    bottom = TV_SAFE_VERTICAL,
                ),
            verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
            modifier = modifier.fillMaxSize().focusRestorer(),
        ) {
            item(key = "tv_header", contentType = "tv_header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        DishText(text = ui.name, style = DishType.title, color = DishTheme.colors.onSurface)
                        DishText(text = ui.transportLabel, style = DishType.detail, color = DishTheme.colors.muted)
                    }
                    ControllerDetailStatusAction(status = ui.status)
                }
            }
            controllerDetailItems(
                ui = ui,
                directPollBadge = directPollBadge,
                hardwareTelemetry = hardwareTelemetry,
                onIntent = onIntent,
            )
        }
    }
}

@Composable
private fun ControllerDetailBody(
    ui: ControllerDetailUi,
    listState: LazyListState,
    topBarPadding: Dp,
    directPollBadge: (@Composable () -> Unit)?,
    hardwareTelemetry: (@Composable () -> Unit)?,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    val contentPadding =
        rememberDishClearedContentPadding(
            start = DishSpace.s8,
            top = topBarPadding + DishSpace.s6,
            end = DishSpace.s8,
            baseBottom = DishSpace.s6,
        )
    LazyColumn(
        state = listState,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = Modifier.fillMaxSize(),
    ) {
        controllerDetailItems(
            ui = ui,
            directPollBadge = directPollBadge,
            hardwareTelemetry = hardwareTelemetry,
            onIntent = onIntent,
        )
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.controllerDetailItems(
    ui: ControllerDetailUi,
    directPollBadge: (@Composable () -> Unit)?,
    hardwareTelemetry: (@Composable () -> Unit)?,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    item(key = "binding_summary", contentType = "controller_binding_summary") {
        ControllerBindingSummaryCard(ui = ui, onIntent = onIntent)
    }
    if (ui.usbDirectCapable) {
        item(key = "input_path", contentType = "input_path_section") {
            HardwareInputPathSection(ui = ui, directPollBadge = directPollBadge, onIntent = onIntent)
        }
    }
    if (hasAnyHardwareControl(ui)) {
        item(key = "toggles", contentType = "controller_toggles_card") {
            ControllerTogglesCard(ui = ui, onIntent = onIntent)
        }
    }
    if (ui.isOnScreen) {
        item(key = "onscreen_pad", contentType = "controller_onscreen_card") {
            ControllerOnScreenPadCard(ui = ui, onIntent = onIntent)
        }
    }
    item(key = "capabilities", contentType = "controller_capabilities_card") {
        ControllerCapabilitiesCard(ui = ui)
    }
    if (ui.showDeadzonesAndRemap) {
        item(key = "tuning", contentType = "controller_tuning_card") {
            ControllerTuningCard(ui = ui, onIntent = onIntent)
        }
    }
    if (hardwareTelemetry != null) {
        item(key = "hardware_telemetry", contentType = "controller_telemetry_card") {
            ControllerHardwareTelemetryCard(hardwareTelemetry = hardwareTelemetry)
        }
    }
    item(key = "inspect", contentType = "check_buttons") {
        ControllerHardwareToolsCard(onIntent = onIntent)
    }
}

@Composable
private fun ControllerHardwareTelemetryCard(hardwareTelemetry: @Composable () -> Unit) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.controller_detail_hardware_telemetry))
        Spacer(modifier = Modifier.height(DishSpace.s2))
        hardwareTelemetry()
    }
}

@Composable
private fun ControllerHardwareToolsCard(onIntent: (ControllerDetailIntent) -> Unit) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.controller_detail_tools_eyebrow))
        Spacer(modifier = Modifier.height(DishSpace.s4))
        DishSecondaryButton(
            text = stringResource(id = R.string.dish_check_buttons),
            onClick = { onIntent(ControllerDetailIntent.CheckButtons) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ControllerDetailStatusAction(status: DishStatusUi) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier = Modifier.padding(end = DishSpace.s2),
    ) {
        DishStatusMark(mark = status.mark, tone = status.tone)
        DishText(text = status.label, style = DishType.caption, color = DishTheme.colors.muted)
    }
}

private fun hasAnyHardwareControl(ui: ControllerDetailUi): Boolean =
    ui.motionSupported ||
        ui.rumbleSupported ||
        ui.lightBarSupported ||
        ui.trackpadChoices.isNotEmpty() ||
        ui.micSupported ||
        ui.speakerSupported
