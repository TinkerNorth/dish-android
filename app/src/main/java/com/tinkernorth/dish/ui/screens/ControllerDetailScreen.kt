// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishApplyOverlay
import com.tinkernorth.dish.ui.kit.DishDivider
import com.tinkernorth.dish.ui.kit.DishErrorBanner
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishOverlayDetailTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishPredictiveBackContainer
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishStatusMark
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.dishReject
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Unified single-page Controller & Binding screen (D-82): merges inline USB Input path
 * (`Standard` | `Direct`), interactive radio cards for Destination (`Sends to`) and
 * `Emulate as`, inline Moonlight / blocker handling, live `What reaches your game` 12-feature
 * preview, visually separated `THIS CONTROLLER` immediate toggles & tuning, and pinned footer
 * with `Discard`/`Unbind`/`Bind`/`Apply` and `N-14` dirty-draft leave guard.
 */
@Composable
fun ControllerDetailScreen(
    ui: ControllerDetailUi,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onIntent: (ControllerDetailIntent) -> Unit,
    modifier: Modifier = Modifier,
    directPollBadge: (@Composable () -> Unit)? = null,
) {
    var confirmStreamingUnbind by rememberSaveable { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val listState = remember(ui.slotId) { LazyListState() }
    val requestLeave = { handleLeaveDetail(isDirty = ui.isDirty, onPromptDiscard = { confirmDiscard = true }, onLeave = onBack) }
    LaunchedEffect(ui.applyErrorMessage) {
        if (ui.applyErrorMessage != null) haptics.dishReject()
    }
    BackHandler(enabled = ui.applyingMessage != null) { onIntent(ControllerDetailIntent.CancelApply) }

    DishPredictiveBackContainer(
        enabled = (showBackButton || ui.isDirty) && ui.applyingMessage == null,
        resist = ui.isDirty,
        onBack = requestLeave,
        modifier = modifier.fillMaxSize(),
    ) {
        ControllerDetailScaffoldBody(
            ui = ui,
            listState = listState,
            showBackButton = showBackButton,
            directPollBadge = directPollBadge,
            onRequestLeave = requestLeave,
            onIntent = onIntent,
            onRequestStreamingUnbind = { confirmStreamingUnbind = true },
        )
    }

    ControllerDetailDialogs(
        ui = ui,
        confirmStreamingUnbind = confirmStreamingUnbind,
        confirmDiscard = confirmDiscard,
        onDismissStreamingUnbind = { confirmStreamingUnbind = false },
        onDismissDiscard = { confirmDiscard = false },
        onIntent = onIntent,
        onBack = onBack,
    )
}

@Composable
private fun ControllerDetailScaffoldBody(
    ui: ControllerDetailUi,
    listState: LazyListState,
    showBackButton: Boolean,
    directPollBadge: (@Composable () -> Unit)?,
    onRequestLeave: () -> Unit,
    onIntent: (ControllerDetailIntent) -> Unit,
    onRequestStreamingUnbind: () -> Unit,
) {
    Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                DishOverlayDetailTopAppBarContainer(
                    title = ui.name,
                    subtitle = ui.transportLabel,
                    showBackButton = showBackButton,
                    backDescription = stringResource(id = R.string.action_back),
                    onBack = onRequestLeave,
                    resetKey = ui.slotId,
                    actions = { ControllerDetailStatusAction(status = ui.status) },
                ) { topBarPadding ->
                    ControllerDetailBody(
                        ui = ui,
                        listState = listState,
                        topBarPadding = topBarPadding,
                        directPollBadge = directPollBadge,
                        onIntent = onIntent,
                    )
                }
            }
            ControllerBindingFooter(
                ui = ui,
                showBackButton = showBackButton,
                onBack = onRequestLeave,
                onIntent = onIntent,
                onRequestStreamingUnbind = onRequestStreamingUnbind,
            )
        }
        if (ui.applyingMessage != null) {
            DishApplyOverlay(
                message = ui.applyingMessage,
                cancelLabel = stringResource(id = R.string.dish_cancel),
                onCancel = { onIntent(ControllerDetailIntent.CancelApply) },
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
    onIntent: (ControllerDetailIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val features = remember(ui.features) { ui.features.toDishList() }
    LazyColumn(
        state = listState,
        contentPadding =
            PaddingValues(
                start = DishSpace.s8,
                top = topBarPadding + DishSpace.s6,
                end = DishSpace.s8,
                bottom = DishSpace.s6,
            ),
        verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = modifier.fillMaxSize(),
    ) {
        if (ui.applyErrorMessage != null) {
            item(key = "apply_error", contentType = "error_banner") {
                ApplyErrorBannerItem(message = ui.applyErrorMessage, onIntent = onIntent)
            }
        }
        if (!ui.controllerPresent) {
            item(key = "gone_banner", contentType = "gone_banner") {
                ControllerGoneBannerCard(ui = ui)
            }
        } else {
            connectedBindingItems(
                ui = ui,
                features = features,
                directPollBadge = directPollBadge,
                onIntent = onIntent,
            )
            thisControllerItems(ui = ui, onIntent = onIntent)
        }
    }
}

private fun LazyListScope.connectedBindingItems(
    ui: ControllerDetailUi,
    features: DishList<FeaturePreviewChipUi>,
    directPollBadge: (@Composable () -> Unit)?,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    if (ui.usbDirectCapable) {
        item(key = "input_path", contentType = "input_path_section") {
            UnifiedInputPathSection(ui = ui, directPollBadge = directPollBadge, onIntent = onIntent)
        }
    }
    item(key = "destination", contentType = "destination_section") {
        UnifiedDestinationSection(ui = ui, onIntent = onIntent)
    }
    val session = ui.moonlightSession
    if (ui.isMoonlightHost && session != null && ui.selectedHostLabel != null) {
        unifiedMoonlightSessionItems(session = session, hostLabel = ui.selectedHostLabel, onIntent = onIntent)
    }
    val blocker = ui.blocker
    if (blocker != null) {
        item(key = "binding_blocker", contentType = "blocker_card") {
            UnifiedBlockerBanner(blocker = blocker, onIntent = onIntent)
        }
    }
    if (ui.selectedHostId != null) {
        item(key = "emulate_as", contentType = "emulate_as_section") {
            UnifiedEmulateAsSection(ui = ui, onIntent = onIntent)
        }
    }
    item(key = "feature_preview", contentType = "feature_preview_section") {
        UnifiedFeaturePreviewSection(hasSelectedHost = ui.selectedHostId != null, features = features)
    }
}

private fun LazyListScope.thisControllerItems(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    item(key = "this_controller_hdr", contentType = "section_divider") {
        Column(modifier = Modifier.fillMaxWidth()) {
            Spacer(modifier = Modifier.height(DishSpace.s6))
            DishDivider()
            Spacer(modifier = Modifier.height(DishSpace.s6))
            DishEyebrow(text = stringResource(id = R.string.controller_section_this_controller))
        }
    }
    if (hasAnyImmediateControl(ui)) {
        item(key = "toggles", contentType = "controller_toggles_card") {
            ControllerTogglesCard(ui = ui, onIntent = onIntent)
        }
    }
    if (ui.showDeadzonesAndRemap) {
        item(key = "tuning", contentType = "controller_tuning_card") {
            ControllerTuningCard(ui = ui, onIntent = onIntent)
        }
    }
    item(key = "inspect", contentType = "check_buttons") {
        CheckButtonsInspectButton(onIntent = onIntent)
    }
}

@Composable
private fun ApplyErrorBannerItem(
    message: String,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    DishErrorBanner(
        message = message,
        actionLabel = stringResource(id = R.string.dish_try_again),
        onAction = { onIntent(ControllerDetailIntent.ApplyBinding) },
    )
}

@Composable
private fun CheckButtonsInspectButton(onIntent: (ControllerDetailIntent) -> Unit) {
    DishSecondaryButton(
        text = stringResource(id = R.string.dish_check_buttons),
        onClick = { onIntent(ControllerDetailIntent.CheckButtons) },
        modifier = Modifier.fillMaxWidth(),
    )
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

private fun hasAnyImmediateControl(ui: ControllerDetailUi): Boolean =
    ui.motionAvailable || ui.rumbleAvailable || ui.trackpadChoices.isNotEmpty() || ui.micAvailable || ui.speakerAvailable

private fun handleLeaveDetail(
    isDirty: Boolean,
    onPromptDiscard: () -> Unit,
    onLeave: () -> Unit,
) {
    if (isDirty) onPromptDiscard() else onLeave()
}
