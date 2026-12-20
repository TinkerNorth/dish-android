// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCapabilityChip
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishErrorBanner
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSelectableRadioRow
import com.tinkernorth.dish.ui.kit.DishSpinner
import com.tinkernorth.dish.ui.kit.DishStatusDot
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.DishWrapRow
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.TypeLoad
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import java.util.Locale

@Composable
internal fun UnifiedInputPathSection(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
    directPollBadge: (@Composable () -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
        DishEyebrow(text = stringResource(id = R.string.binding_input_path_label))
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = Modifier.fillMaxWidth().selectableGroup(),
        ) {
            DishSelectableRadioRow(
                selected = ui.usbDirectEnabled,
                onSelect = { onIntent(ControllerDetailIntent.SelectDirectPath(true)) },
                trailing = {
                    if (directPollBadge != null) {
                        directPollBadge()
                    } else {
                        InputPathDirectBadge(ui = ui)
                    }
                },
            ) {
                DishText(
                    text = stringResource(id = R.string.binding_mode_direct),
                    style = DishType.detail,
                    color = DishTheme.colors.onSurface,
                )
                DishText(
                    text = stringResource(id = R.string.binding_direct_description),
                    style = DishType.caption,
                    color = DishTheme.colors.muted,
                )
            }
            DishSelectableRadioRow(
                selected = !ui.usbDirectEnabled,
                onSelect = { onIntent(ControllerDetailIntent.SelectDirectPath(false)) },
            ) {
                DishText(
                    text = stringResource(id = R.string.binding_mode_standard),
                    style = DishType.detail,
                    color = DishTheme.colors.onSurface,
                )
                DishText(
                    text = stringResource(id = R.string.binding_standard_description),
                    style = DishType.caption,
                    color = DishTheme.colors.muted,
                )
            }
        }
        if (ui.directNeedsReplug) {
            DishText(
                text = "${stringResource(id = R.string.binding_not_responding)} ${stringResource(id = R.string.path_needs_replug)}",
                style = DishType.caption,
                color = DishTheme.colors.warning,
            )
        }
    }
}

@Composable
private fun InputPathDirectBadge(ui: ControllerDetailUi) {
    val badge =
        when {
            ui.usbDirectEnabled && ui.directPollHz > 0 -> String.format(Locale.ROOT, "~%d Hz", ui.directPollHz)
            ui.directVerified -> stringResource(id = R.string.ml_type_auto_badge)
            else -> null
        }
    if (badge != null) {
        DishCapabilityChip(label = badge, tone = DishTone.PRIMARY)
    }
}

@Composable
internal fun UnifiedDestinationSection(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
        DishEyebrow(text = stringResource(id = R.string.dish_sends_to))
        if (ui.hosts.isEmpty()) {
            DishCard {
                DishText(
                    text = stringResource(id = R.string.binding_destination_empty),
                    style = DishType.detail,
                    color = DishTheme.colors.muted,
                )
                Spacer(modifier = Modifier.height(DishSpace.s4))
                DishWrapRow(
                    horizontalSpacing = DishSpace.s3,
                    verticalSpacing = DishSpace.s3,
                ) {
                    ManageConnectionsButton(
                        onManageConnections = { onIntent(ControllerDetailIntent.ManageConnections) },
                    )
                    DishSecondaryButton(
                        text = stringResource(id = R.string.dish_custom_connection),
                        onClick = { onIntent(ControllerDetailIntent.CustomConnection) },
                        iconRes = R.drawable.ic_add,
                    )
                }
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
                modifier = Modifier.fillMaxWidth().selectableGroup(),
            ) {
                ui.hosts.forEach { host ->
                    key(host.id) {
                        DestinationHostRadioRow(
                            host = host,
                            selected = host.id == ui.selectedHostId,
                            onSelect = { onIntent(ControllerDetailIntent.SelectHost(host.id)) },
                        )
                    }
                }
            }
            ManageConnectionsButton(onManageConnections = { onIntent(ControllerDetailIntent.ManageConnections) })
        }
    }
}

@Composable
private fun DestinationHostRadioRow(
    host: BindingHostOptionUi,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    DishSelectableRadioRow(
        selected = selected,
        onSelect = onSelect,
        trailing = {
            if (host.slotSummary.isNotBlank()) {
                DishText(
                    text = host.slotSummary,
                    style = DishType.monoDetail,
                    color = if (selected) DishTheme.colors.primary else DishTheme.colors.muted,
                )
            }
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
        ) {
            DishStatusDot(tone = host.statusTone)
            DishText(text = host.label, style = DishType.detail, color = DishTheme.colors.onSurface)
        }
        DishText(
            text = "${host.kindLabel} · ${host.statusLabel}",
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
    }
}

@Composable
private fun ManageConnectionsButton(onManageConnections: () -> Unit) {
    DishTonalButton(
        text = stringResource(id = R.string.dish_manage_connections),
        onClick = onManageConnections,
    )
}

@Composable
internal fun UnifiedEmulateAsSection(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
        DishEyebrow(text = stringResource(id = R.string.dish_emulate_as))
        if (ui.lastUsedHint != null) {
            DishText(text = ui.lastUsedHint, style = DishType.caption, color = DishTheme.colors.primary)
        }
        when {
            ui.isBluetoothHost ->
                DishSelectableRadioRow(selected = true, enabled = false, onSelect = {}) {
                    DishText(
                        text = ui.emulateLabel ?: stringResource(id = R.string.picker_type_xbox),
                        style = DishType.detail,
                        color = DishTheme.colors.onSurface,
                    )
                    DishText(
                        text = stringResource(id = R.string.binding_bluetooth_locked_note),
                        style = DishType.caption,
                        color = DishTheme.colors.muted,
                    )
                }
            ui.typeLoad == TypeLoad.Loading -> EmulateTypesLoadingCard()
            ui.typeLoad == TypeLoad.Error ->
                DishErrorBanner(
                    message = stringResource(id = R.string.dish_couldn_t_bind),
                    actionLabel = stringResource(id = R.string.dish_try_again),
                    onAction = { onIntent(ControllerDetailIntent.RetryTypeLoad) },
                )
            else -> {
                val types = remember(ui.types) { ui.types.toDishList() }
                EmulateTypesRadioList(
                    types = types,
                    selectedTypeId = ui.selectedTypeId,
                    onSelectType = { onIntent(ControllerDetailIntent.SelectType(it)) },
                )
            }
        }
    }
}

@Composable
private fun EmulateTypesLoadingCard() {
    DishCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        ) {
            DishSpinner(
                color = DishTheme.colors.primary,
                size = DishSize.glyphSm,
                strokeWidth = TYPE_SPINNER_STROKE,
            )
            DishText(
                text = stringResource(id = R.string.dish_checking_the_pc),
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
        }
    }
}

@Composable
private fun EmulateTypesRadioList(
    types: DishList<BindingTypeOptionUi>,
    selectedTypeId: Int?,
    onSelectType: (Int) -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth().selectableGroup(),
    ) {
        types.forEach { option ->
            key(option.id) {
                DishSelectableRadioRow(
                    selected = option.id == selectedTypeId,
                    onSelect = { onSelectType(option.id) },
                    trailing = { LastUsedTypeTrailing(lastUsedHere = option.lastUsedHere) },
                ) {
                    DishText(text = option.label, style = DishType.detail, color = DishTheme.colors.onSurface)
                }
            }
        }
    }
}

@Composable
private fun LastUsedTypeTrailing(lastUsedHere: Boolean) {
    if (lastUsedHere) {
        DishCapabilityChip(
            label = stringResource(id = R.string.binding_last_used_badge),
            tone = DishTone.PRIMARY,
        )
    }
}

@Composable
internal fun UnifiedFeaturePreviewSection(
    hasSelectedHost: Boolean,
    features: DishList<FeaturePreviewChipUi>,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
        DishEyebrow(text = stringResource(id = R.string.binding_what_reaches_game))
        DishCard {
            if (!hasSelectedHost || features.isEmpty()) {
                DishText(
                    text = stringResource(id = R.string.binding_select_destination_hint),
                    style = DishType.detail,
                    color = DishTheme.colors.muted,
                )
            } else {
                DishWrapRow(
                    horizontalSpacing = DishSpace.s3,
                    verticalSpacing = DishSpace.s3,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    features.forEach { item ->
                        key(item.label) {
                            DishCapabilityChip(
                                label = item.label,
                                tone = if (item.active) DishTone.PRIMARY else DishTone.MUTED,
                            )
                        }
                    }
                }
            }
        }
    }
}

private val TYPE_SPINNER_STROKE = 2.dp
