// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishRadioIndicator
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSpinner
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishWrapRow
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.dishFocusRing
import com.tinkernorth.dish.ui.kit.dishTvFocusVisual
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun ShowOnPickerDialog(
    ui: PcScreenAndSoundUi,
    onSelectOff: () -> Unit,
    onSelectThisPhone: () -> Unit,
    onSelectCast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DishText(text = stringResource(id = R.string.dish_show_on), style = DishType.heading) },
        text = {
            ShowOnPickerContent(
                ui = ui,
                onSelectOff = { closeAndInvoke(onDismiss, onSelectOff) },
                onSelectThisPhone = { closeAndInvoke(onDismiss, onSelectThisPhone) },
                onSelectCast = onSelectCast,
            )
        },
        confirmButton = {
            DishTextButton(text = stringResource(id = R.string.dish_cancel), onClick = onDismiss)
        },
    )
}

@Composable
private fun ShowOnPickerContent(
    ui: PcScreenAndSoundUi,
    onSelectOff: () -> Unit,
    onSelectThisPhone: () -> Unit,
    onSelectCast: (String) -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier = Modifier.verticalScroll(rememberScrollState()),
    ) {
        ScreenChoiceRadioRow(
            label = stringResource(id = R.string.dish_off),
            selected = ui.showOnChoice == PcDetailShowOnChoice.OFF,
            enabled = true,
            onClick = onSelectOff,
        )
        val thisDeviceRes = if (LocalIsTelevision.current) R.string.dish_this_tv else R.string.dish_this_phone
        ScreenChoiceRadioRow(
            label = stringResource(id = thisDeviceRes),
            selected = ui.showOnChoice == PcDetailShowOnChoice.THIS_PHONE,
            enabled = true,
            onClick = onSelectThisPhone,
        )
        if (ui.showOnChoice == PcDetailShowOnChoice.ANOTHER_DEVICE) {
            ScreenChoiceRadioRow(
                label = stringResource(id = R.string.dish_on_another_device),
                selected = true,
                enabled = false,
                onClick = {},
            )
        }
        ui.castTargets.forEach { target ->
            key(target.id) {
                ScreenChoiceRadioRow(
                    label = target.name,
                    iconRes = R.drawable.ic_tv,
                    selected = ui.showOnChoice == PcDetailShowOnChoice.CAST_TV && ui.showOnCurrentCastId == target.id,
                    enabled = true,
                    onClick = { onSelectCast(target.id) },
                )
            }
        }
        ShowOnSearchFooter(searchingTvs = ui.searchingTvs, hasCastTargets = ui.castTargets.isNotEmpty())
    }
}

@Composable
private fun ShowOnSearchFooter(
    searchingTvs: Boolean,
    hasCastTargets: Boolean,
) {
    val colors = DishTheme.colors
    if (searchingTvs) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = Modifier.padding(top = DishSpace.s3),
        ) {
            DishSpinner(color = colors.primary, size = DishSize.glyphSm)
            DishText(text = stringResource(id = R.string.dish_looking_for_tvs), style = DishType.caption, color = colors.muted)
        }
    } else if (!hasCastTargets) {
        DishText(
            text = stringResource(id = R.string.dish_no_tvs_found),
            style = DishType.caption,
            color = colors.muted,
            modifier = Modifier.padding(top = DishSpace.s3),
        )
    }
}

@Composable
internal fun ScreenChoiceRadioRow(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    @DrawableRes iconRes: Int? = null,
) {
    val colors = DishTheme.colors
    val isTv = LocalIsTelevision.current
    val interactionSource = if (isTv && enabled) remember { MutableInteractionSource() } else null
    val ripple = remember(colors.onSurface) { DishColorRipple(color = colors.onSurface) }
    val fill = if (selected && enabled) colors.primaryFill else colors.controlFill
    val textColor = if (enabled) colors.onSurface else colors.muted
    val focusModifier =
        if (interactionSource != null) {
            Modifier.dishTvFocusVisual(
                interactionSource = interactionSource,
                cornerRadius = SCREEN_CHOICE_CORNER_RADIUS,
                scaleOnFocus = false,
            )
        } else {
            Modifier.dishFocusRing(shape = DishShape.control, color = colors.primary)
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DishSize.target)
                .then(focusModifier)
                .clip(DishShape.control)
                .drawDishSurface(
                    shape = DishShape.control,
                    fillColor = fill,
                    borderColor = if (selected && enabled) colors.primary else colors.outlineSubtle,
                ).clickable(
                    interactionSource = interactionSource,
                    indication = ripple,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).semantics { this.selected = selected }
                .padding(horizontal = DishSpace.s6, vertical = DishSpace.s3),
    ) {
        DishRadioIndicator(
            selected = selected,
            activeColor = if (enabled) colors.primary else colors.muted,
            inactiveColor = colors.outlineStrong,
        )
        if (iconRes != null) {
            DishIcon(iconRes = iconRes, tint = if (enabled) colors.brandGlyph else colors.muted, size = DishSize.glyphMd)
        }
        DishText(
            text = label,
            style = DishType.detail,
            color = textColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun ConfirmCloseAppDialog(
    appName: String,
    stopsPictureEverywhere: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val first = stringResource(id = R.string.dish_the_pc_asks_the_app_to_close_anything_not_saved_in_the_app_may)
    val body =
        if (stopsPictureEverywhere) {
            "$first\n\n${stringResource(id = R.string.dish_the_picture_stops_on_every_device_when_it_has_closed)}"
        } else {
            first
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DishText(text = stringResource(id = R.string.dish_close_s, appName), style = DishType.heading) },
        text = { DishText(text = body, style = DishType.detail) },
        confirmButton = {
            DishTextButton(
                text = stringResource(id = R.string.dish_close_app),
                contentColor = DishTheme.colors.primary,
                onClick = onConfirm,
            )
        },
        dismissButton = {
            DishTextButton(text = stringResource(id = R.string.dish_cancel), onClick = onDismiss)
        },
    )
}

@Composable
internal fun PcManagementCardWithTvNote(
    ui: PcDetailUi,
    disconnectTvStaysNote: String,
    onIntent: (PcDetailIntent) -> Unit,
    onRequestForget: () -> Unit,
) {
    val isTv = LocalIsTelevision.current
    DishCard(modifier = Modifier.tvLeftEdgeOpensDrawer()) {
        DishWrapRow(horizontalSpacing = DishSpace.s4, verticalSpacing = DishSpace.s3) {
            DishSecondaryButton(
                text = stringResource(id = ui.disconnectLabelRes),
                onClick = { onIntent(PcDetailIntent.Disconnect) },
            )
            DishText(text = disconnectTvStaysNote, style = DishType.caption, color = DishTheme.colors.muted)
            if (ui.canEditAddress) {
                DishSecondaryButton(
                    text = stringResource(id = R.string.pc_detail_edit_address),
                    onClick = { onIntent(PcDetailIntent.EditAddress) },
                )
            }
            if (!isTv && !ui.address.isNullOrBlank()) {
                DishSecondaryButton(
                    text = stringResource(id = R.string.pc_detail_copy_address),
                    onClick = { onIntent(PcDetailIntent.CopyAddress) },
                )
            }
            DishSecondaryButton(
                text = stringResource(id = R.string.pc_detail_inspect),
                onClick = { onIntent(PcDetailIntent.InspectHost) },
            )
            if (ui.canPinShortcut) {
                DishSecondaryButton(
                    text = stringResource(id = R.string.pc_detail_pin_shortcut),
                    onClick = { onIntent(PcDetailIntent.PinToHomeScreen) },
                )
            }
            if (ui.canForget) {
                DishTextButton(
                    text = stringResource(id = R.string.dish_forget),
                    contentColor = DishTheme.colors.error,
                    onClick = onRequestForget,
                )
            }
        }
    }
}

internal fun screenAndSoundItemIndexFor(
    ui: PcDetailUi,
    isTelevision: Boolean = false,
): Int? {
    if (ui.screenAndSound == null) return null
    var index = 0
    if (ui.identityChanged) index += 1
    index += 1
    if (ui.showLiveTelemetry) index += 1
    if (!isTelevision) index += 1
    return index
}

internal fun closeAndInvoke(
    dismiss: () -> Unit,
    action: () -> Unit,
) {
    dismiss()
    action()
}

private val SCREEN_CHOICE_CORNER_RADIUS = 10.dp
