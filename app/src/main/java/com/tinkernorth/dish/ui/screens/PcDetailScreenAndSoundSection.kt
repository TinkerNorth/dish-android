// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishChevronRight
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSpinner
import com.tinkernorth.dish.ui.kit.DishStatusMark
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.dishFocusRing
import com.tinkernorth.dish.ui.kit.dishMinTouchTarget
import com.tinkernorth.dish.ui.kit.dishTvFocusVisual
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.drawSelectedLeadingBar
import com.tinkernorth.dish.ui.kit.foreground
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun PcScreenAndSoundCard(
    ui: PcScreenAndSoundUi,
    onIntent: (PcDetailIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pendingCloseApp by remember { mutableStateOf<PcDetailAppRowUi?>(null) }

    DishCard(modifier = modifier.tvLeftEdgeOpensDrawer()) {
        DishEyebrow(text = stringResource(id = R.string.dish_screen_and_sound))
        Spacer(modifier = Modifier.height(DishSpace.s4))
        ScreenStatusSubsection(ui = ui)

        if ((ui.allowed || ui.showAppsWhenNotAllowed) && ui.apps.isNotEmpty()) {
            Spacer(modifier = Modifier.height(DishSpace.s6))
            AppsSubsection(
                apps = ui.apps,
                onPlay = { appId -> onIntent(PcDetailIntent.PlayApp(appId)) },
                onRequestClose = { app -> pendingCloseApp = app },
            )
        }

        if (ui.allowed) {
            Spacer(modifier = Modifier.height(DishSpace.s6))
            ShowOnSubsection(
                summary = ui.showOnSummary,
                enabled = ui.actionsEnabled,
                onOpenPicker = { onIntent(PcDetailIntent.OpenShowOnPicker) },
            )
            Spacer(modifier = Modifier.height(DishSpace.s6))
            SoundSubsection(ui = ui, onIntent = onIntent)
            if (ui.pictureFigures != null) {
                Spacer(modifier = Modifier.height(DishSpace.s6))
                PictureSubsection(figures = ui.pictureFigures)
            }
        }
    }

    if (ui.showOnPickerOpen) {
        ShowOnPickerDialog(
            ui = ui,
            onSelectOff = { onIntent(PcDetailIntent.SelectShowOnOff) },
            onSelectThisPhone = { onIntent(PcDetailIntent.SelectShowOnThisPhone) },
            onSelectCast = { targetId -> onIntent(PcDetailIntent.SelectShowOnCast(targetId)) },
            onDismiss = { onIntent(PcDetailIntent.CloseShowOnPicker) },
        )
    }

    val closeTarget = pendingCloseApp
    if (closeTarget != null) {
        ConfirmCloseAppDialog(
            appName = closeTarget.name,
            stopsPictureEverywhere = closeTarget.isCurrentPictureApp,
            onDismiss = { pendingCloseApp = null },
            onConfirm = {
                closeAndInvoke(
                    dismiss = { pendingCloseApp = null },
                    action = { onIntent(PcDetailIntent.CloseApp(closeTarget.id)) },
                )
            },
        )
    }
}

@Composable
private fun ScreenStatusSubsection(ui: PcScreenAndSoundUi) {
    val colors = DishTheme.colors
    DishEyebrow(text = stringResource(id = R.string.dish_screen))
    Spacer(modifier = Modifier.height(DishSpace.s2))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
    ) {
        if (ui.screenStarting) {
            DishSpinner(color = colors.primary, size = DishSize.glyphSm)
        }
        DishText(text = ui.screenLabel, style = DishType.detail, color = if (ui.allowed) colors.onSurface else colors.muted)
    }
    if (ui.screenHint != null) {
        Spacer(modifier = Modifier.height(DishSpace.s2))
        DishText(text = ui.screenHint, style = DishType.caption, color = colors.muted)
    }
    val subStatus = ui.allowedSubStatus
    if (ui.allowed && subStatus != null) {
        Spacer(modifier = Modifier.height(DishSpace.s3))
        ScreenAllowedSubStatusRow(status = subStatus, tailMuted = ui.allowedSubStatusTailMuted)
    }
}

@Composable
private fun ScreenAllowedSubStatusRow(
    status: DishStatusUi,
    tailMuted: String?,
) {
    val colors = DishTheme.colors
    val wordsColor = if (status.banded) colors.onSurface else status.tone.foreground(colors)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth(),
    ) {
        DishStatusMark(mark = status.mark, tone = status.tone)
        val combined = if (tailMuted != null) "${status.label} · $tailMuted" else status.label
        DishText(text = combined, style = DishType.detail, color = wordsColor)
    }
}

@Composable
private fun AppsSubsection(
    apps: DishList<PcDetailAppRowUi>,
    onPlay: (String) -> Unit,
    onRequestClose: (PcDetailAppRowUi) -> Unit,
) {
    DishEyebrow(text = stringResource(id = R.string.dish_apps))
    Spacer(modifier = Modifier.height(DishSpace.s3))
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
        apps.forEach { app ->
            key(app.id) {
                PcDetailAppRow(app = app, onPlay = { onPlay(app.id) }, onClose = { onRequestClose(app) })
            }
        }
    }
}

@Composable
private fun PcDetailAppRow(
    app: PcDetailAppRowUi,
    onPlay: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = DishTheme.colors
    val isTv = LocalIsTelevision.current
    val fill = if (app.selected) colors.primaryFill.compositeOver(colors.surfaceDim) else colors.surfaceDim
    val textColor = if (app.selected) colors.onPrimaryFill else colors.onSurface
    val glyphColor = if (app.selected) colors.onPrimaryFill else colors.brandGlyph
    val selectedBar =
        when {
            !app.selected -> Modifier
            isTv -> Modifier.drawSelectedLeadingBar(colors.primary, thickness = 4.dp, length = 40.dp)
            else -> Modifier.drawSelectedLeadingBar(colors.primary)
        }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DishSize.target)
                .clip(DishShape.control)
                .drawDishSurface(shape = DishShape.control, fillColor = fill)
                .then(selectedBar)
                .semantics { selected = app.selected }
                .padding(start = DishSpace.s6, top = DishSpace.s3, end = DishSpace.s4, bottom = DishSpace.s3),
    ) {
        DishIcon(iconRes = app.iconRes, tint = glyphColor, size = DishSize.glyphMd)
        PcDetailAppLabelColumn(app = app, textColor = textColor, modifier = Modifier.weight(1f))
        if (app.canClose && !app.closing) {
            DishTextButton(
                text = stringResource(id = R.string.dish_close),
                contentColor = if (app.selected) colors.onPrimaryFill else colors.mutedStrong,
                enabled = app.enabled,
                onClick = onClose,
            )
        }
        if (app.selected) {
            SurfacePlayRowButton(label = stringResource(id = R.string.dish_play), enabled = app.enabled, onClick = onPlay)
        } else {
            DishTonalButton(text = stringResource(id = R.string.dish_play), enabled = app.enabled, onClick = onPlay)
        }
    }
}

@Composable
private fun PcDetailAppLabelColumn(
    app: PcDetailAppRowUi,
    textColor: Color,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val stateWord =
        when {
            app.closing -> stringResource(id = R.string.dish_closing)
            app.running -> stringResource(id = R.string.dish_running)
            else -> null
        }
    Column(modifier = modifier) {
        DishText(text = app.name, style = DishType.detail, color = textColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (stateWord != null) {
            DishText(
                text = stateWord,
                style = DishType.caption,
                color = if (app.selected) colors.onPrimaryFill else colors.muted,
            )
        }
    }
}

@Composable
private fun SurfacePlayRowButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = DishTheme.colors
    val isTv = LocalIsTelevision.current
    val container = if (enabled) colors.surface else colors.disabledFill
    val content = if (enabled) colors.onPrimaryFill else colors.disabled
    val interactionSource = remember { MutableInteractionSource() }
    val ripple = remember(content) { DishColorRipple(color = content) }
    val focusModifier =
        if (isTv) {
            Modifier.dishTvFocusVisual(
                interactionSource = interactionSource,
                cornerRadius = TV_PLAY_BUTTON_CORNER_RADIUS,
                scaleOnFocus = true,
            )
        } else {
            Modifier.dishFocusRing(shape = DishShape.control, color = colors.primary)
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier =
            Modifier
                .dishMinTouchTarget()
                .defaultMinSize(minWidth = DishSize.target, minHeight = DishSpace.s20)
                .then(focusModifier)
                .clip(DishShape.control)
                .drawDishSurface(shape = DishShape.control, fillColor = container)
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                ).padding(horizontal = DishSpace.s6, vertical = DishSpace.s4),
    ) {
        DishText(text = label, style = DishType.buttonLabel, color = content, maxLines = 1)
    }
}

@Composable
private fun ShowOnSubsection(
    summary: String,
    enabled: Boolean,
    onOpenPicker: () -> Unit,
) {
    val colors = DishTheme.colors
    val isTv = LocalIsTelevision.current
    val interactionSource = if (isTv) remember { MutableInteractionSource() } else null
    val ripple = remember(colors.onSurface) { DishColorRipple(color = colors.onSurface) }
    val focusModifier =
        if (interactionSource != null) {
            Modifier.dishTvFocusVisual(
                interactionSource = interactionSource,
                cornerRadius = TV_PLAY_BUTTON_CORNER_RADIUS,
                scaleOnFocus = false,
            )
        } else {
            Modifier.dishFocusRing(shape = DishShape.control, color = colors.primary)
        }
    DishEyebrow(text = stringResource(id = R.string.dish_show_on))
    Spacer(modifier = Modifier.height(DishSpace.s3))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DishSize.target)
                .then(focusModifier)
                .clip(DishShape.control)
                .drawDishSurface(shape = DishShape.control, fillColor = colors.controlFill, borderColor = colors.outlineSubtle)
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onOpenPicker,
                ).padding(horizontal = DishSpace.s6, vertical = DishSpace.s3),
    ) {
        DishText(
            text = summary,
            style = DishType.detail,
            color = if (enabled) colors.onSurface else colors.disabled,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        DishChevronRight(color = if (enabled) colors.muted else colors.disabled)
    }
}

@Composable
private fun SoundSubsection(
    ui: PcScreenAndSoundUi,
    onIntent: (PcDetailIntent) -> Unit,
) {
    val colors = DishTheme.colors
    DishEyebrow(text = stringResource(id = R.string.dish_sound))
    Spacer(modifier = Modifier.height(DishSpace.s3))
    if (!ui.soundSupported) {
        DishText(text = stringResource(id = R.string.dish_sound_not_supported), style = DishType.detail, color = colors.muted)
        Spacer(modifier = Modifier.height(DishSpace.s2))
        DishText(
            text = stringResource(id = R.string.dish_open_settings_in_satellite_on_the_pc_to_see_why),
            style = DishType.caption,
            color = colors.muted,
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2)) {
        ScreenChoiceRadioRow(
            label = stringResource(id = R.string.dish_with_the_screen),
            selected = ui.soundChoice == PcDetailSoundChoice.WITH_THE_SCREEN,
            enabled = ui.actionsEnabled,
            onClick = { onIntent(PcDetailIntent.SelectSoundWithScreen) },
        )
        if (ui.offerSoundThisPhone) {
            ScreenChoiceRadioRow(
                label = stringResource(id = R.string.dish_this_phone),
                selected = ui.soundChoice == PcDetailSoundChoice.THIS_PHONE,
                enabled = ui.actionsEnabled,
                onClick = { onIntent(PcDetailIntent.SelectSoundThisPhone) },
            )
        }
        if (ui.offerSoundOff) {
            ScreenChoiceRadioRow(
                label = stringResource(id = R.string.dish_off),
                selected = ui.soundChoice == PcDetailSoundChoice.OFF,
                enabled = ui.actionsEnabled,
                onClick = { onIntent(PcDetailIntent.SelectSoundOff) },
            )
        }
        if (ui.soundChoice == PcDetailSoundChoice.ANOTHER_DEVICE) {
            ScreenChoiceRadioRow(
                label = stringResource(id = R.string.dish_on_another_device),
                selected = true,
                enabled = false,
                onClick = {},
            )
        }
    }
}

@Composable
private fun PictureSubsection(figures: String) {
    DishEyebrow(text = stringResource(id = R.string.dish_picture))
    Spacer(modifier = Modifier.height(DishSpace.s2))
    DishText(text = figures, style = DishType.mono, color = DishTheme.colors.onSurface)
}

private val TV_PLAY_BUTTON_CORNER_RADIUS = 10.dp
