// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishApplyOverlay
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishCardFactRow
import com.tinkernorth.dish.ui.kit.DishChevronRight
import com.tinkernorth.dish.ui.kit.DishErrorBanner
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishOverlayDetailTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishPredictiveBackContainer
import com.tinkernorth.dish.ui.kit.DishStatusMark
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishWrapRow
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.TV_HALO_GUTTER
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.dishFocusRing
import com.tinkernorth.dish.ui.kit.dishReject
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.rememberTvBringIntoViewSpec
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Dedicated Draft Edit Binding screen (D-88): strictly Draft + `Bind` / `Apply` / `Unbind` with
 * `N-14` dirty-draft leave guard — ZERO immediate-apply hardware toggles jammed at the bottom.
 */
@Composable
fun EditBindingScreen(
    ui: EditBindingUi,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onIntent: (EditBindingIntent) -> Unit,
    modifier: Modifier = Modifier,
    batteryBadge: (@Composable () -> Unit)? = null,
    telemetryFooter: (@Composable () -> Unit)? = null,
) {
    var confirmStreamingUnbind by rememberSaveable { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val isTv = LocalIsTelevision.current
    val listState = remember(ui.slotId) { LazyListState() }
    val requestLeave = { handleLeaveEditBinding(isDirty = ui.isDirty, onPromptDiscard = { confirmDiscard = true }, onLeave = onBack) }
    LaunchedEffect(ui.applyErrorMessage) {
        if (ui.applyErrorMessage != null) haptics.dishReject()
    }
    BackHandler(enabled = ui.applyingMessage != null) { onIntent(EditBindingIntent.CancelApply) }

    DishPredictiveBackContainer(
        enabled = (showBackButton || isTv || ui.isDirty) && ui.applyingMessage == null,
        resist = ui.isDirty,
        onBack = requestLeave,
        modifier = modifier.fillMaxSize(),
    ) {
        EditBindingScaffoldBody(
            ui = ui,
            listState = listState,
            showBackButton = showBackButton,
            batteryBadge = batteryBadge,
            telemetryFooter = telemetryFooter,
            onRequestLeave = requestLeave,
            onIntent = onIntent,
            onRequestStreamingUnbind = { confirmStreamingUnbind = true },
        )
    }

    EditBindingDialogs(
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
private fun EditBindingScaffoldBody(
    ui: EditBindingUi,
    listState: LazyListState,
    showBackButton: Boolean,
    batteryBadge: (@Composable () -> Unit)?,
    telemetryFooter: (@Composable () -> Unit)?,
    onRequestLeave: () -> Unit,
    onIntent: (EditBindingIntent) -> Unit,
    onRequestStreamingUnbind: () -> Unit,
) {
    val isTv = LocalIsTelevision.current
    val titleRes = if (ui.isBound) R.string.edit_binding_title else R.string.edit_binding_new_title
    val subtitle =
        if (ui.isBound && !ui.boundHostLabel.isNullOrBlank()) {
            "${ui.name} → ${ui.boundHostLabel}"
        } else {
            ui.name
        }
    Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                EditBindingContentPane(
                    ui = ui,
                    listState = listState,
                    isTv = isTv,
                    title = stringResource(id = titleRes),
                    subtitle = subtitle,
                    showBackButton = showBackButton,
                    batteryBadge = batteryBadge,
                    telemetryFooter = telemetryFooter,
                    onRequestLeave = onRequestLeave,
                    onIntent = onIntent,
                )
            }
            EditBindingFooter(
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
                onCancel = { onIntent(EditBindingIntent.CancelApply) },
            )
        }
    }
}

@Composable
private fun EditBindingContentPane(
    ui: EditBindingUi,
    listState: LazyListState,
    isTv: Boolean,
    title: String,
    subtitle: String,
    showBackButton: Boolean,
    batteryBadge: (@Composable () -> Unit)?,
    telemetryFooter: (@Composable () -> Unit)?,
    onRequestLeave: () -> Unit,
    onIntent: (EditBindingIntent) -> Unit,
) {
    if (isTv) {
        EditBindingBody(
            ui = ui,
            listState = listState,
            topBarPadding = 0.dp,
            tvHeaderTitle = title,
            tvHeaderSubtitle = subtitle,
            batteryBadge = batteryBadge,
            telemetryFooter = telemetryFooter,
            onIntent = onIntent,
        )
    } else {
        DishOverlayDetailTopAppBarContainer(
            title = title,
            subtitle = subtitle,
            showBackButton = showBackButton,
            backDescription = stringResource(id = R.string.action_back),
            onBack = onRequestLeave,
            resetKey = ui.slotId,
            actions = { EditBindingStatusAction(ui = ui) },
        ) { topBarPadding ->
            EditBindingBody(
                ui = ui,
                listState = listState,
                topBarPadding = topBarPadding,
                tvHeaderTitle = null,
                tvHeaderSubtitle = null,
                batteryBadge = batteryBadge,
                telemetryFooter = telemetryFooter,
                onIntent = onIntent,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
private fun EditBindingBody(
    ui: EditBindingUi,
    listState: LazyListState,
    topBarPadding: Dp,
    tvHeaderTitle: String?,
    tvHeaderSubtitle: String?,
    batteryBadge: (@Composable () -> Unit)?,
    telemetryFooter: (@Composable () -> Unit)?,
    onIntent: (EditBindingIntent) -> Unit,
) {
    val isTv = LocalIsTelevision.current
    val contentPadding =
        if (isTv) {
            PaddingValues(
                start = TV_HALO_GUTTER,
                top = TV_SAFE_VERTICAL,
                end = TV_SAFE_HORIZONTAL,
                bottom = DishSpace.s6,
            )
        } else {
            PaddingValues(
                start = DishSpace.s8,
                top = topBarPadding + DishSpace.s6,
                end = DishSpace.s8,
                bottom = DishSpace.s6,
            )
        }
    val listModifier = if (isTv) Modifier.fillMaxSize().focusRestorer() else Modifier.fillMaxSize()
    val listContent: @Composable () -> Unit = {
        LazyColumn(
            state = listState,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
            modifier = listModifier,
        ) {
            if (isTv && tvHeaderTitle != null) {
                item(key = "tv_binding_header", contentType = "tv_header") {
                    EditBindingTvHeader(ui = ui, title = tvHeaderTitle, subtitle = tvHeaderSubtitle)
                }
            }
            if (ui.applyErrorMessage != null) {
                item(key = "apply_error", contentType = "error_banner") {
                    DishErrorBanner(
                        message = ui.applyErrorMessage,
                        actionLabel = stringResource(id = R.string.dish_try_again),
                        onAction = { onIntent(EditBindingIntent.ApplyBinding) },
                    )
                }
            }
            item(key = "controller_header", contentType = "edit_binding_header") {
                EditBindingControllerHeaderCard(ui = ui, batteryBadge = batteryBadge, onIntent = onIntent)
            }
            if (!ui.controllerPresent) {
                item(key = "gone_banner", contentType = "gone_banner") { EditBindingGoneBannerCard(ui = ui) }
            } else {
                editBindingDraftItems(ui = ui, isTv = isTv, telemetryFooter = telemetryFooter, onIntent = onIntent)
            }
        }
    }
    if (isTv) {
        val bringIntoViewSpec = rememberTvBringIntoViewSpec()
        CompositionLocalProvider(LocalBringIntoViewSpec provides bringIntoViewSpec) { listContent() }
    } else {
        listContent()
    }
}

@Composable
private fun EditBindingTvHeader(
    ui: EditBindingUi,
    title: String,
    subtitle: String?,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            DishText(text = title, style = DishType.title, color = DishTheme.colors.onSurface)
            if (!subtitle.isNullOrBlank()) {
                DishText(text = subtitle, style = DishType.detail, color = DishTheme.colors.muted)
            }
        }
        EditBindingStatusAction(ui = ui)
    }
}

private fun LazyListScope.editBindingDraftItems(
    ui: EditBindingUi,
    isTv: Boolean,
    telemetryFooter: (@Composable () -> Unit)?,
    onIntent: (EditBindingIntent) -> Unit,
) {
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
        UnifiedFeaturePreviewSection(ui = ui, onIntent = onIntent)
    }
    val hasPlayAction = !isTv && (ui.canOpenGamepad || ui.canOpenTouchpad)
    val hasTelemetry = ui.liveSlotFact != null || telemetryFooter != null
    if (ui.isBound && (hasPlayAction || hasTelemetry)) {
        item(key = "live_play_and_telemetry", contentType = "live_binding_card") {
            EditBindingLiveCard(ui = ui, isTv = isTv, telemetryFooter = telemetryFooter, onIntent = onIntent)
        }
    }
}

@Composable
private fun EditBindingControllerHeaderCard(
    ui: EditBindingUi,
    batteryBadge: (@Composable () -> Unit)?,
    onIntent: (EditBindingIntent) -> Unit,
) {
    val colors = DishTheme.colors
    val ripple = remember(colors.onSurface) { DishColorRipple(color = colors.onSurface) }
    DishCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                DishText(text = ui.name, style = DishType.heading, color = colors.onSurface)
                DishText(text = ui.transportLabel, style = DishType.caption, color = colors.muted)
            }
            batteryBadge?.invoke()
        }
        Spacer(modifier = Modifier.height(DishSpace.s3))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = DishSize.target)
                    .dishFocusRing(shape = DishShape.control, color = colors.primary)
                    .clip(DishShape.control)
                    .drawDishSurface(
                        shape = DishShape.control,
                        fillColor = colors.controlFill,
                        borderColor = colors.outlineSubtle,
                    ).clickable(
                        interactionSource = null,
                        indication = ripple,
                        role = Role.Button,
                        onClick = { onIntent(EditBindingIntent.OpenControllerSettings) },
                    ).padding(horizontal = DishSpace.s6, vertical = DishSpace.s3),
        ) {
            DishText(
                text = stringResource(id = R.string.edit_binding_controller_settings),
                style = DishType.detail,
                color = colors.primary,
                modifier = Modifier.weight(1f),
            )
            DishChevronRight(color = colors.primary)
        }
    }
}

@Composable
private fun EditBindingLiveCard(
    ui: EditBindingUi,
    isTv: Boolean,
    telemetryFooter: (@Composable () -> Unit)?,
    onIntent: (EditBindingIntent) -> Unit,
) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.edit_binding_live_telemetry))
        Spacer(modifier = Modifier.height(DishSpace.s3))
        ui.liveSlotFact?.let { slotFact ->
            DishCardFactRow(fact = slotFact)
        }
        ui.liveDirections.forEach { description ->
            DishText(text = description, style = DishType.detail, color = DishTheme.colors.onSurface)
        }
        telemetryFooter?.invoke()
        if (!isTv && (ui.canOpenGamepad || ui.canOpenTouchpad)) {
            Spacer(modifier = Modifier.height(DishSpace.s4))
            DishWrapRow(horizontalSpacing = DishSpace.s3, verticalSpacing = DishSpace.s3) {
                if (ui.canOpenGamepad) {
                    DishTonalButton(
                        text = stringResource(id = R.string.dish_open_gamepad),
                        iconRes = R.drawable.ic_open_gamepad,
                        onClick = { onIntent(EditBindingIntent.OpenGamepad) },
                    )
                }
                if (ui.canOpenTouchpad) {
                    DishTonalButton(
                        text = stringResource(id = R.string.dish_open_touchpad),
                        iconRes = R.drawable.ic_open_touchpad,
                        onClick = { onIntent(EditBindingIntent.OpenTouchpad) },
                    )
                }
            }
        }
    }
}

@Composable
private fun EditBindingStatusAction(ui: EditBindingUi) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier = Modifier.padding(end = DishSpace.s2),
    ) {
        DishStatusMark(mark = ui.status.mark, tone = ui.status.tone)
        DishText(text = ui.status.label, style = DishType.caption, color = DishTheme.colors.muted)
    }
}

private fun handleLeaveEditBinding(
    isDirty: Boolean,
    onPromptDiscard: () -> Unit,
    onLeave: () -> Unit,
) {
    if (isDirty) onPromptDiscard() else onLeave()
}
