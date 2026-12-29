// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.foreground
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.MoonlightAction
import com.tinkernorth.dish.ui.main.MoonlightAppUi
import com.tinkernorth.dish.ui.main.MoonlightSessionUi
import com.tinkernorth.dish.ui.main.MoonlightTone
import com.tinkernorth.dish.ui.main.StringLookup
import com.tinkernorth.dish.ui.main.actions
import com.tinkernorth.dish.ui.main.body
import com.tinkernorth.dish.ui.main.label
import com.tinkernorth.dish.ui.main.noteRes
import com.tinkernorth.dish.ui.main.showsSpinner
import com.tinkernorth.dish.ui.main.title
import com.tinkernorth.dish.ui.main.tone
import com.tinkernorth.dish.ui.screens.resolveDarkTheme
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.flow.StateFlow

@Immutable
internal data class SetupMoonlightSessionState(
    val title: String? = null,
    val titleTone: DishTone = DishTone.ON_SURFACE,
    val body: String = "",
    val note: String? = null,
    val showsSpinner: Boolean = false,
    val apps: DishList<SetupMoonlightAppRowUi> = DishList(emptyList()),
    val actions: DishList<SetupMoonlightActionUi> = DishList(emptyList()),
)

@Immutable
internal data class SetupMoonlightAppRowUi(
    val app: MoonlightAppUi,
    val selected: Boolean,
)

@Immutable
internal data class SetupMoonlightActionUi(
    val action: MoonlightAction,
    val label: String,
)

internal fun installSetupMoonlightSession(
    composeView: ComposeView,
    sessionFlow: StateFlow<SetupMoonlightSessionState?>,
    themePreferenceStore: ThemePreferenceStore,
    onPickApp: (MoonlightAppUi) -> Unit,
    onAction: (MoonlightAction) -> Unit,
) {
    composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
    composeView.setContent {
        val session by sessionFlow.collectAsStateWithLifecycle()
        val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
        val active = session ?: return@setContent
        DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
            SetupMoonlightSessionContent(
                session = active,
                onPickApp = onPickApp,
                onAction = onAction,
            )
        }
    }
}

internal fun buildSetupMoonlightSessionState(
    session: MoonlightSessionUi,
    hostLabel: String,
    strings: StringLookup,
): SetupMoonlightSessionState {
    val newSession = session as? MoonlightSessionUi.NewSession
    val apps =
        newSession
            ?.apps
            ?.map { app -> SetupMoonlightAppRowUi(app = app, selected = app.id == newSession.selectedAppId) }
            .orEmpty()
            .toDishList()
    val actions =
        session
            .actions()
            .map { action -> SetupMoonlightActionUi(action = action, label = action.label(hostLabel, strings)) }
            .toDishList()
    val noteRes = session.noteRes()
    val note = if (noteRes != 0) strings.format(noteRes, hostLabel) else null
    val tone =
        when (session.tone()) {
            MoonlightTone.NEUTRAL -> DishTone.ON_SURFACE
            MoonlightTone.PROGRESS -> DishTone.PRIMARY
            MoonlightTone.SUCCESS -> DishTone.SUCCESS
            MoonlightTone.WARN -> DishTone.WARNING
            MoonlightTone.ERROR -> DishTone.ERROR
        }
    return SetupMoonlightSessionState(
        title = session.title(hostLabel, strings),
        titleTone = tone,
        body = session.body(hostLabel, strings),
        note = note,
        showsSpinner = session.showsSpinner,
        apps = apps,
        actions = actions,
    )
}

@Composable
private fun SetupMoonlightSessionContent(
    session: SetupMoonlightSessionState,
    onPickApp: (MoonlightAppUi) -> Unit,
    onAction: (MoonlightAction) -> Unit,
) {
    val colors = DishTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3), modifier = Modifier.fillMaxWidth()) {
        SetupMoonlightHeaderRow(showsSpinner = session.showsSpinner)
        if (session.title != null) {
            DishText(text = session.title, style = DishType.title, color = session.titleTone.foreground())
        }
        if (session.body.isNotBlank()) {
            DishText(text = session.body, style = DishType.detail, color = colors.muted)
        }
        SetupMoonlightAppsSection(apps = session.apps, onPickApp = onPickApp)
        if (session.note != null) {
            DishText(text = session.note, style = DishType.caption, color = colors.muted)
        }
        SetupMoonlightActionsSection(actions = session.actions, onAction = onAction)
    }
}

@Composable
private fun SetupMoonlightHeaderRow(showsSpinner: Boolean) {
    val colors = DishTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier = Modifier.fillMaxWidth(),
    ) {
        DishIcon(iconRes = R.drawable.ic_pc_monitor, tint = colors.muted, size = DishSize.glyphSm)
        DishEyebrow(
            text = stringResource(R.string.ml_session_eyebrow),
            tone = DishTone.MUTED,
            modifier = Modifier.weight(1f),
        )
        if (showsSpinner) {
            DishText(text = stringResource(R.string.connections_searching), style = DishType.caption, color = colors.primary)
        }
    }
}

@Composable
private fun SetupMoonlightAppsSection(
    apps: DishList<SetupMoonlightAppRowUi>,
    onPickApp: (MoonlightAppUi) -> Unit,
) {
    if (apps.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        apps.forEach { row ->
            SetupChoiceItemCard(
                item =
                    SetupListCardUi(
                        id = row.app.id,
                        iconRes = R.drawable.ic_pc_monitor,
                        title = row.app.title,
                        selected = row.selected,
                        showChevron = false,
                    ),
                onClick = { onPickApp(row.app) },
            )
        }
    }
}

@Composable
private fun SetupMoonlightActionsSection(
    actions: DishList<SetupMoonlightActionUi>,
    onAction: (MoonlightAction) -> Unit,
) {
    if (actions.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        actions.forEachIndexed { index, item ->
            if (index == 0) {
                DishPrimaryButton(
                    text = item.label,
                    onClick = { onAction(item.action) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                DishSecondaryButton(
                    text = item.label,
                    onClick = { onAction(item.action) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
