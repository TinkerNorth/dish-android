// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishBlockerCard
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSelectableRadioRow
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.main.ContextStringLookup
import com.tinkernorth.dish.ui.main.MoonlightAction
import com.tinkernorth.dish.ui.main.MoonlightAppUi
import com.tinkernorth.dish.ui.main.MoonlightSessionUi
import com.tinkernorth.dish.ui.main.MoonlightTone
import com.tinkernorth.dish.ui.main.actions
import com.tinkernorth.dish.ui.main.body
import com.tinkernorth.dish.ui.main.label
import com.tinkernorth.dish.ui.main.noteRes
import com.tinkernorth.dish.ui.main.showsSpinner
import com.tinkernorth.dish.ui.main.title
import com.tinkernorth.dish.ui.main.tone
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun ControllerGoneBannerCard(ui: ControllerDetailUi) {
    DishCard {
        Text(
            text = stringResource(id = R.string.binding_gone_message),
            style = DishType.detail,
            color = DishTheme.colors.onSurface,
        )
        if (ui.boundHostLabel != null) {
            Spacer(modifier = Modifier.height(DishSpace.s3))
            Text(
                text = "${stringResource(id = R.string.dish_sends_to)}: ${ui.boundHostLabel}",
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
        }
        if (ui.emulateLabel != null) {
            Spacer(modifier = Modifier.height(DishSpace.s1))
            Text(
                text = "${stringResource(id = R.string.dish_emulate_as)}: ${ui.emulateLabel}",
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
        }
    }
}

@Composable
internal fun UnifiedMoonlightSessionSection(
    session: MoonlightSessionUi,
    hostLabel: String,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    val context = LocalContext.current
    val strings = remember(context) { ContextStringLookup(context) }
    val titleText = session.title(hostLabel, strings)
    val bodyText = session.body(hostLabel, strings)
    val noteRes = session.noteRes()
    val tone = session.tone()
    DishCard(bandTone = moonlightBandTone(tone)) {
        DishEyebrow(text = stringResource(id = R.string.ml_session_eyebrow))
        Spacer(modifier = Modifier.height(DishSpace.s3))
        if (titleText != null || session.showsSpinner) {
            MoonlightHeaderRow(titleText = titleText, showsSpinner = session.showsSpinner, toneColor = moonlightToneColor(tone))
            Spacer(modifier = Modifier.height(DishSpace.s2))
        }
        Text(text = bodyText, style = DishType.detail, color = DishTheme.colors.onSurface)
        if (noteRes != 0) {
            Spacer(modifier = Modifier.height(DishSpace.s2))
            Text(text = stringResource(id = noteRes, hostLabel), style = DishType.caption, color = DishTheme.colors.muted)
        }
        if (session is MoonlightSessionUi.NewSession) {
            MoonlightAppPicker(
                apps = session.apps,
                selectedAppId = session.selectedAppId,
                onSelectApp = { onIntent(ControllerDetailIntent.SelectMoonlightApp(it)) },
            )
        }
        MoonlightActionsRow(
            session = session,
            hostLabel = hostLabel,
            strings = strings,
            onAction = { onIntent(ControllerDetailIntent.OnMoonlightAction(it)) },
        )
    }
}

@Composable
private fun MoonlightHeaderRow(
    titleText: String?,
    showsSpinner: Boolean,
    toneColor: Color,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
    ) {
        if (showsSpinner) {
            CircularProgressIndicator(
                modifier = Modifier.size(DishSize.glyphSm),
                color = toneColor,
                strokeWidth = MOONLIGHT_SPINNER_STROKE,
            )
        }
        if (titleText != null) {
            Text(text = titleText, style = DishType.heading, color = toneColor)
        }
    }
}

@Composable
private fun MoonlightAppPicker(
    apps: List<MoonlightAppUi>,
    selectedAppId: String?,
    onSelectApp: (MoonlightAppUi) -> Unit,
) {
    Spacer(modifier = Modifier.height(DishSpace.s4))
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
        apps.forEach { app ->
            key(app.id) {
                DishSelectableRadioRow(
                    selected = app.id == selectedAppId,
                    onSelect = { onSelectApp(app) },
                ) {
                    Text(text = app.title, style = DishType.detail, color = DishTheme.colors.onSurface)
                }
            }
        }
    }
}

@Composable
private fun MoonlightActionsRow(
    session: MoonlightSessionUi,
    hostLabel: String,
    strings: ContextStringLookup,
    onAction: (MoonlightAction) -> Unit,
) {
    val actions = session.actions()
    if (actions.isEmpty()) return
    Spacer(modifier = Modifier.height(DishSpace.s4))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
    ) {
        actions.forEachIndexed { index, action ->
            val labelText = action.label(hostLabel, strings)
            if (index == 0) {
                DishPrimaryButton(text = labelText, onClick = { onAction(action) })
            } else {
                DishSecondaryButton(text = labelText, onClick = { onAction(action) })
            }
        }
    }
}

@Composable
internal fun UnifiedBlockerBanner(
    blocker: UnifiedBlockerUi,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    val action = blocker.actionLabel
    val targetIntent =
        if (blocker.isUnsteady) ControllerDetailIntent.DismissUnsteadyHost else ControllerDetailIntent.ReconnectLostHost
    if (action != null) {
        DishBlockerCard(
            title = blocker.title,
            body = blocker.detail,
            actionLabel = action,
            tone = if (blocker.isUnsteady) DishTone.WARNING else DishTone.ERROR,
            onAction = { onIntent(targetIntent) },
        )
    } else {
        DishCard(bandTone = DishTone.WARNING) {
            Text(text = blocker.title, style = DishType.heading, color = DishTheme.colors.onSurface)
            Spacer(modifier = Modifier.height(DishSpace.s2))
            Text(text = blocker.detail, style = DishType.detail, color = DishTheme.colors.muted)
        }
    }
}

@Composable
private fun moonlightToneColor(tone: MoonlightTone): Color =
    when (tone) {
        MoonlightTone.NEUTRAL -> DishTheme.colors.muted
        MoonlightTone.PROGRESS -> DishTheme.colors.primary
        MoonlightTone.WARN -> DishTheme.colors.warning
        MoonlightTone.ERROR -> DishTheme.colors.error
        MoonlightTone.SUCCESS -> DishTheme.colors.success
    }

private fun moonlightBandTone(tone: MoonlightTone): DishTone? =
    when (tone) {
        MoonlightTone.WARN -> DishTone.WARNING
        MoonlightTone.ERROR -> DishTone.ERROR
        MoonlightTone.SUCCESS -> DishTone.SUCCESS
        MoonlightTone.NEUTRAL, MoonlightTone.PROGRESS -> null
    }

private val MOONLIGHT_SPINNER_STROKE = 2.dp
