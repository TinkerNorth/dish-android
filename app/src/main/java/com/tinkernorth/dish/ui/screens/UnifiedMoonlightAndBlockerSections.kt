// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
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
import com.tinkernorth.dish.ui.kit.DishSpinner
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.DishWrapRow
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
        DishText(
            text = stringResource(id = R.string.binding_gone_message),
            style = DishType.detail,
            color = DishTheme.colors.onSurface,
        )
        if (ui.boundHostLabel != null) {
            Spacer(modifier = Modifier.height(DishSpace.s3))
            DishText(
                text = "${stringResource(id = R.string.dish_sends_to)}: ${ui.boundHostLabel}",
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
        }
        if (ui.emulateLabel != null) {
            Spacer(modifier = Modifier.height(DishSpace.s1))
            DishText(
                text = "${stringResource(id = R.string.dish_emulate_as)}: ${ui.emulateLabel}",
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
        }
    }
}

/**
 * Emits the Moonlight session card and virtualizes `NewSession.apps` directly into the host
 * [LazyListScope] so hosts exposing 50–200+ apps never eagerly compose every radio row up front.
 */
internal fun LazyListScope.unifiedMoonlightSessionItems(
    session: MoonlightSessionUi,
    hostLabel: String,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    if (session is MoonlightSessionUi.NewSession) {
        item(key = "moonlight_session_hdr", contentType = "moonlight_session_header") {
            UnifiedMoonlightSessionCard(
                session = session,
                hostLabel = hostLabel,
                includeActions = false,
                onIntent = onIntent,
            )
        }
        items(
            items = session.apps,
            key = { "ml_app:${it.id}" },
            contentType = { "moonlight_app_row" },
        ) { app ->
            MoonlightAppRow(
                app = app,
                selected = app.id == session.selectedAppId,
                onIntent = onIntent,
            )
        }
        if (session.actions().isNotEmpty()) {
            item(key = "moonlight_session_actions", contentType = "moonlight_session_actions") {
                MoonlightSessionStandaloneActions(
                    session = session,
                    hostLabel = hostLabel,
                    onIntent = onIntent,
                )
            }
        }
    } else {
        item(key = "moonlight_session", contentType = "moonlight_session_card") {
            UnifiedMoonlightSessionCard(
                session = session,
                hostLabel = hostLabel,
                includeActions = true,
                onIntent = onIntent,
            )
        }
    }
}

@Composable
private fun MoonlightAppRow(
    app: MoonlightAppUi,
    selected: Boolean,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    DishSelectableRadioRow(
        selected = selected,
        onSelect = { onIntent(ControllerDetailIntent.SelectMoonlightApp(app)) },
    ) {
        DishText(text = app.title, style = DishType.detail, color = DishTheme.colors.onSurface)
    }
}

@Composable
private fun UnifiedMoonlightSessionCard(
    session: MoonlightSessionUi,
    hostLabel: String,
    includeActions: Boolean,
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
        DishText(text = bodyText, style = DishType.detail, color = DishTheme.colors.onSurface)
        if (noteRes != 0) {
            Spacer(modifier = Modifier.height(DishSpace.s2))
            DishText(text = stringResource(id = noteRes, hostLabel), style = DishType.caption, color = DishTheme.colors.muted)
        }
        if (includeActions) {
            MoonlightActionsRow(
                session = session,
                hostLabel = hostLabel,
                strings = strings,
                onAction = { onIntent(ControllerDetailIntent.OnMoonlightAction(it)) },
            )
        }
    }
}

@Composable
private fun MoonlightSessionStandaloneActions(
    session: MoonlightSessionUi,
    hostLabel: String,
    onIntent: (ControllerDetailIntent) -> Unit,
) {
    val context = LocalContext.current
    val strings = remember(context) { ContextStringLookup(context) }
    MoonlightActionsRow(
        session = session,
        hostLabel = hostLabel,
        strings = strings,
        topPadding = false,
        onAction = { onIntent(ControllerDetailIntent.OnMoonlightAction(it)) },
    )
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
            DishSpinner(
                color = toneColor,
                size = DishSize.glyphSm,
                strokeWidth = MOONLIGHT_SPINNER_STROKE,
            )
        }
        if (titleText != null) {
            DishText(text = titleText, style = DishType.heading, color = toneColor)
        }
    }
}

@Composable
private fun MoonlightActionsRow(
    session: MoonlightSessionUi,
    hostLabel: String,
    strings: ContextStringLookup,
    onAction: (MoonlightAction) -> Unit,
    topPadding: Boolean = true,
) {
    val actions = session.actions()
    if (actions.isEmpty()) return
    if (topPadding) Spacer(modifier = Modifier.height(DishSpace.s4))
    DishWrapRow(
        horizontalSpacing = DishSpace.s3,
        verticalSpacing = DishSpace.s2,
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
            DishText(text = blocker.title, style = DishType.heading, color = DishTheme.colors.onSurface)
            Spacer(modifier = Modifier.height(DishSpace.s2))
            DishText(text = blocker.detail, style = DishType.detail, color = DishTheme.colors.muted)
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
