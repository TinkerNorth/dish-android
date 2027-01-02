// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishRadioIndicator
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.DishWrapRow
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.dishFocusRing
import com.tinkernorth.dish.ui.kit.dishTvFocusVisual
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.toDishList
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
    val sheetUi =
        remember(ui) {
            PlayDestinationSheetUi(
                pcName = ui.pcName,
                currentChoice = ui.showOnChoice,
                searchingTvs = ui.searchingTvs,
                targets =
                    ui.castTargets
                        .map { t ->
                            PlayDestinationCastUi(
                                id = t.id,
                                name = t.name,
                                model = t.model,
                                capabilityTier = t.capabilityTier,
                                nativeDish = t.nativeDish,
                                isSelected = ui.showOnChoice == PcDetailShowOnChoice.CAST_TV && ui.showOnCurrentCastId == t.id,
                            )
                        }.toDishList(),
            )
        }
    PlayDestinationSheet(
        ui = sheetUi,
        onSelectOff = onSelectOff,
        onSelectThisDevice = onSelectThisPhone,
        onSelectCast = onSelectCast,
        onDismiss = onDismiss,
    )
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
    viewerCount: Int = 1,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val count = viewerCount.coerceAtLeast(1)
    val body =
        if (stopsPictureEverywhere || count > 1) {
            pluralStringResource(
                id = R.plurals.dish_close_app_confirm_viewers,
                count = count,
                appName,
                count,
            )
        } else {
            stringResource(id = R.string.dish_the_pc_asks_the_app_to_close_anything_not_saved_in_the_app_may)
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DishText(text = stringResource(id = R.string.dish_close_s, appName), style = DishType.heading) },
        text = { DishText(text = body, style = DishType.detail) },
        confirmButton = {
            DishTextButton(
                text = stringResource(id = R.string.dish_close_app),
                contentColor = DishTheme.colors.error,
                onClick = onConfirm,
            )
        },
        dismissButton = {
            DishTextButton(text = stringResource(id = R.string.dish_cancel), onClick = onDismiss)
        },
    )
}

@Composable
internal fun ConfirmSleepPcDialog(
    pcName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DishText(text = stringResource(id = R.string.dish_sleep_pc), style = DishType.heading) },
        text = { DishText(text = stringResource(id = R.string.dish_sleep_pc_confirm, pcName), style = DishType.detail) },
        confirmButton = {
            DishTextButton(
                text = stringResource(id = R.string.dish_sleep_pc),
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
    onRequestSleep: () -> Unit = {},
) {
    val isTv = LocalIsTelevision.current
    DishCard(modifier = Modifier.tvLeftEdgeOpensDrawer()) {
        DishWrapRow(horizontalSpacing = DishSpace.s4, verticalSpacing = DishSpace.s3) {
            if (ui.isWakingPc) {
                DishSecondaryButton(
                    text = stringResource(id = R.string.dish_cancel),
                    onClick = { onIntent(PcDetailIntent.CancelWakePc) },
                )
            } else if (ui.canWakePc) {
                DishSecondaryButton(
                    text = stringResource(id = R.string.dish_wake_pc),
                    onClick = { onIntent(PcDetailIntent.WakePc) },
                )
            }
            DishSecondaryButton(
                text = stringResource(id = ui.disconnectLabelRes),
                onClick = { onIntent(PcDetailIntent.Disconnect) },
            )
            DishText(text = disconnectTvStaysNote, style = DishType.caption, color = DishTheme.colors.muted)
            if (ui.canSleepPc) {
                DishSecondaryButton(
                    text = stringResource(id = R.string.dish_sleep_pc),
                    onClick = onRequestSleep,
                )
            }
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
    if (ui.activePairingPin != null) index += 1
    if (ui.identityChanged) index += 1
    index += 1
    if (ui.showLiveTelemetry) index += 1
    if (!isTelevision) index += 1
    return index
}

internal fun PcDetailUi.withWakeState(
    wakingLabel: String,
    isWaking: Boolean,
): PcDetailUi =
    if (!isWaking) {
        this
    } else {
        copy(
            status =
                DishStatusUi(
                    mark = DishMarkKind.SPINNER,
                    tone = DishTone.PRIMARY,
                    label = wakingLabel,
                ),
            isWakingPc = true,
        )
    }

internal fun closeAndInvoke(
    dismiss: () -> Unit,
    action: () -> Unit,
) {
    dismiss()
    action()
}

private val SCREEN_CHOICE_CORNER_RADIUS = 10.dp
