// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishApplyOverlay
import com.tinkernorth.dish.ui.kit.DishCapabilityChip
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishErrorBanner
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSelectableRadioRow
import com.tinkernorth.dish.ui.kit.DishStatusDot
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Binding Editor surface (D-70, D-5, N-14):
 * Drafts ONLY Destination + Emulate as (with per-PC "Last used on <PC>" hint), live 12-feature
 * preview matrix, [DishApplyOverlay], and N-14 dirty-draft leave guard.
 */
@Composable
fun BindingEditorScreen(
    ui: BindingEditorUi,
    onSelectHost: (String) -> Unit,
    onSelectType: (Int) -> Unit,
    onApply: () -> Unit,
    onCancelApply: () -> Unit,
    onManageConnections: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val requestLeave = { handleLeaveRequest(ui.isDirty, onConfirmPrompt = { confirmDiscard = true }, onLeave = onNavigateBack) }
    BackHandler(enabled = ui.applyingMessage != null, onBack = onCancelApply)
    BackHandler(enabled = ui.isDirty && ui.applyingMessage == null) {
        confirmDiscard = true
    }

    Box(
        contentAlignment = Alignment.TopCenter,
        modifier =
            modifier
                .fillMaxSize()
                .background(DishTheme.colors.background),
    ) {
        BindingEditorScaffold(
            ui = ui,
            onSelectHost = onSelectHost,
            onSelectType = onSelectType,
            onApply = onApply,
            onManageConnections = onManageConnections,
            onRequestLeave = requestLeave,
        )
        if (ui.applyingMessage != null) {
            DishApplyOverlay(
                message = ui.applyingMessage,
                cancelLabel = stringResource(id = R.string.dish_cancel),
                onCancel = onCancelApply,
            )
        }
    }

    if (confirmDiscard) {
        DiscardDraftDialog(
            onStay = { confirmDiscard = false },
            onDiscard = { discardAndLeave(dismiss = { confirmDiscard = false }, onLeave = onNavigateBack) },
        )
    }
}

@Composable
private fun BindingEditorScaffold(
    ui: BindingEditorUi,
    onSelectHost: (String) -> Unit,
    onSelectType: (Int) -> Unit,
    onApply: () -> Unit,
    onManageConnections: () -> Unit,
    onRequestLeave: () -> Unit,
) {
    val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.ime)
    Column(
        modifier =
            Modifier
                .windowInsetsPadding(safeInsets)
                .widthIn(max = DishLayout.contentMaxReading)
                .fillMaxSize(),
    ) {
        BindingEditorTopBar(
            title = stringResource(id = if (ui.isBound) R.string.dish_configure_binding else R.string.dish_bind),
            subtitle = ui.controllerName,
            onBack = onRequestLeave,
        )
        LazyColumn(
            contentPadding = PaddingValues(horizontal = DishSpace.s8, vertical = DishSpace.s6),
            verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
            modifier = Modifier.weight(1f),
        ) {
            if (ui.errorMessage != null) {
                item(key = "error", contentType = "error_banner") { DishErrorBanner(message = ui.errorMessage) }
            }
            item(key = "dest", contentType = "destination_section") {
                DestinationPickerCard(
                    hosts = ui.hosts,
                    selectedHostId = ui.selectedHostId,
                    onSelectHost = onSelectHost,
                    onManageConnections = onManageConnections,
                )
            }
            if (ui.selectedHostId != null) {
                item(key = "type", contentType = "emulate_as_section") {
                    EmulateTypePickerCard(
                        types = ui.types,
                        selectedTypeId = ui.selectedTypeId,
                        lastUsedHint = ui.lastUsedHint,
                        onSelectType = onSelectType,
                    )
                }
            }
            if (ui.featurePreview.isNotEmpty()) {
                item(key = "features", contentType = "feature_preview_section") { FeaturePreviewCard(features = ui.featurePreview) }
            }
        }
        BindingEditorFooter(
            isBound = ui.isBound,
            canApply = ui.canApply,
            onCancel = onRequestLeave,
            onApply = onApply,
        )
    }
}

@Composable
private fun BindingEditorTopBar(
    title: String,
    subtitle: String,
    onBack: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = DishSpace.s4, vertical = DishSpace.s4),
    ) {
        IconButton(onClick = onBack) {
            Icon(
                painter = painterResource(id = R.drawable.ic_chevron_left),
                contentDescription = stringResource(id = R.string.action_back),
                tint = DishTheme.colors.onSurface,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = DishType.heading, color = DishTheme.colors.onSurface)
            Text(text = subtitle, style = DishType.caption, color = DishTheme.colors.muted)
        }
    }
}

@Composable
private fun DestinationPickerCard(
    hosts: List<BindingHostOptionUi>,
    selectedHostId: String?,
    onSelectHost: (String) -> Unit,
    onManageConnections: () -> Unit,
) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.dish_sends_to))
        Spacer(modifier = Modifier.height(DishSpace.s4))
        if (hosts.isEmpty()) {
            Text(
                text = stringResource(id = R.string.dish_no_connections_yet),
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
            Spacer(modifier = Modifier.height(DishSpace.s4))
            DishPrimaryButton(
                text = stringResource(id = R.string.dish_manage_connections),
                onClick = onManageConnections,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
                for (host in hosts) {
                    DishSelectableRadioRow(
                        selected = host.id == selectedHostId,
                        onSelect = { onSelectHost(host.id) },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
                        ) {
                            DishStatusDot(tone = host.statusTone)
                            Text(text = host.label, style = DishType.detail, color = DishTheme.colors.onSurface)
                        }
                        Text(text = host.kindLabel, style = DishType.caption, color = DishTheme.colors.muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun EmulateTypePickerCard(
    types: List<BindingTypeOptionUi>,
    selectedTypeId: Int?,
    lastUsedHint: String?,
    onSelectType: (Int) -> Unit,
) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.dish_emulate_as))
        if (lastUsedHint != null) {
            Spacer(modifier = Modifier.height(DishSpace.s2))
            Text(text = lastUsedHint, style = DishType.caption, color = DishTheme.colors.primary)
        }
        Spacer(modifier = Modifier.height(DishSpace.s4))
        Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
            for (option in types) {
                DishSelectableRadioRow(
                    selected = option.id == selectedTypeId,
                    onSelect = { onSelectType(option.id) },
                    trailing = {
                        if (option.lastUsedHere) {
                            DishCapabilityChip(
                                label = stringResource(id = R.string.binding_last_used_badge),
                                tone = DishTone.PRIMARY,
                            )
                        }
                    },
                ) {
                    Text(text = option.label, style = DishType.detail, color = DishTheme.colors.onSurface)
                }
            }
        }
    }
}

@Composable
internal fun FeaturePreviewCard(features: List<FeaturePreviewChipUi>) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.binding_what_reaches_game))
        Spacer(modifier = Modifier.height(DishSpace.s4))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        ) {
            for (item in features) {
                DishCapabilityChip(
                    label = item.label,
                    tone = if (item.active) DishTone.PRIMARY else DishTone.MUTED,
                )
            }
        }
    }
}

@Composable
private fun BindingEditorFooter(
    isBound: Boolean,
    canApply: Boolean,
    onCancel: () -> Unit,
    onApply: () -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = DishSpace.s8, vertical = DishSpace.s6),
    ) {
        DishSecondaryButton(
            text = stringResource(id = R.string.dish_cancel),
            onClick = onCancel,
            modifier = Modifier.weight(1f),
        )
        DishPrimaryButton(
            text = stringResource(id = if (isBound) R.string.binding_activity_apply else R.string.dish_bind),
            onClick = onApply,
            enabled = canApply,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun DiscardDraftDialog(
    onStay: () -> Unit,
    onDiscard: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onStay,
        title = { Text(text = stringResource(id = R.string.binding_discard_title)) },
        text = { Text(text = stringResource(id = R.string.binding_discard_body)) },
        confirmButton = {
            TextButton(onClick = onDiscard) {
                Text(text = stringResource(id = R.string.action_discard), color = DishTheme.colors.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onStay) {
                Text(text = stringResource(id = R.string.action_keep_editing))
            }
        },
    )
}

private fun handleLeaveRequest(
    isDirty: Boolean,
    onConfirmPrompt: () -> Unit,
    onLeave: () -> Unit,
) {
    if (isDirty) onConfirmPrompt() else onLeave()
}

private fun discardAndLeave(
    dismiss: () -> Unit,
    onLeave: () -> Unit,
) {
    dismiss()
    onLeave()
}
