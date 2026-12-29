// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.screens.StreamSettingsEditorPanel
import com.tinkernorth.dish.ui.screens.StreamSettingsEditorUi
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Live mid-stream Quick Settings overlay (D-103) rendered over the live [PlaySurfaceActivity]
 * video surface so changes take effect immediately without leaving or pausing playback.
 * - Android TV: 380 dp trailing focus drawer with full D-pad navigation.
 * - Handheld: 340 dp trailing focus drawer.
 * - Phone / Tablet: trailing drawer in landscape/wide layouts, or bottom sheet in portrait.
 */
@Composable
internal fun PlayQuickSettingsOverlay(
    ui: StreamSettingsEditorUi,
    isTelevision: Boolean,
    hasParent: Boolean = false,
    onOverrideChange: (StreamSettingsOverride) -> Unit,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onResetAll: () -> Unit,
    onSaveForGame: () -> Unit,
    onSaveForPc: () -> Unit,
    onDismiss: () -> Unit,
) {
    val firstFocus = remember { FocusRequester() }
    val backKeyLatch = remember { PlayOverlayBackKeyLatch() }
    LaunchedEffect(isTelevision) {
        if (isTelevision) firstFocus.requestFocusWithRetry()
    }
    CompositionLocalProvider(LocalIsTelevision provides isTelevision) {
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(DishTheme.colors.scrim)
                    .onPreviewKeyEvent { event -> backKeyLatch.handle(event, isTelevision, onDismiss) },
        ) {
            val useTrailingDrawer = isTelevision || maxWidth >= WIDE_OVERLAY_THRESHOLD
            val dismissInteraction = remember { MutableInteractionSource() }
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = dismissInteraction,
                            indication = null,
                            onClick = onDismiss,
                        ),
            )
            val panelWidth = DishLayout.tvDrawerWidth
            val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
            val insetModifier = if (isTelevision) Modifier else Modifier.windowInsetsPadding(safeInsets)
            val panelModifier =
                if (useTrailingDrawer) {
                    Modifier
                        .align(Alignment.CenterEnd)
                        .then(insetModifier)
                        .width(panelWidth)
                        .fillMaxHeight()
                } else {
                    Modifier
                        .align(Alignment.BottomCenter)
                        .then(insetModifier)
                        .fillMaxWidth()
                        .heightIn(max = maxHeight * PORTRAIT_SHEET_MAX_FRACTION)
                }
            PlayQuickSettingsPanelCard(
                ui = ui,
                hasParent = hasParent,
                firstFocus = firstFocus,
                onOverrideChange = onOverrideChange,
                onEffectiveChange = onEffectiveChange,
                onResetAll = onResetAll,
                onSaveForGame = onSaveForGame,
                onSaveForPc = onSaveForPc,
                onDismiss = onDismiss,
                modifier = panelModifier,
            )
        }
    }
}

@Composable
private fun PlayQuickSettingsPanelCard(
    ui: StreamSettingsEditorUi,
    hasParent: Boolean,
    firstFocus: FocusRequester,
    onOverrideChange: (StreamSettingsOverride) -> Unit,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onResetAll: () -> Unit,
    onSaveForGame: () -> Unit,
    onSaveForPc: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val consumeClick = remember { MutableInteractionSource() }
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            modifier
                .padding(DishSpace.s4)
                .clip(DishShape.card)
                .drawDishSurface(
                    shape = DishShape.card,
                    fillColor = colors.surfaceFloating,
                    borderColor = colors.outline,
                ).clickable(interactionSource = consumeClick, indication = null, onClick = ::noopOverlayClick)
                .focusGroup()
                .padding(DishSpace.s6),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishText(
                text = stringResource(id = R.string.dish_video_stream),
                style = DishType.heading,
                color = colors.onSurface,
            )
            DishTextButton(
                text = stringResource(id = if (hasParent) R.string.dish_back else R.string.dish_resume),
                onClick = onDismiss,
                modifier = Modifier.focusRequester(firstFocus),
            )
        }
        StreamSettingsEditorPanel(
            ui = ui,
            onEffectiveChange = onEffectiveChange,
            onOverrideChange = onOverrideChange,
            onResetAll = onResetAll,
            title = "",
            scrollable = true,
            includeAudioSection = false,
            onSaveForGame = onSaveForGame,
            onSaveForPc = onSaveForPc,
            modifier = Modifier.weight(1f),
        )
    }
}

internal class PlayOverlayBackKeyLatch {
    private var downKey: Key? = null

    fun handle(
        event: androidx.compose.ui.input.key.KeyEvent,
        isTelevision: Boolean,
        onDismiss: () -> Unit,
    ): Boolean {
        val isDismissKey =
            event.key == Key.Back ||
                event.key == Key.Escape ||
                (isTelevision && event.key == Key.ButtonB)
        if (!isDismissKey) return false
        return when (event.type) {
            KeyEventType.KeyDown -> {
                downKey = event.key
                true
            }
            KeyEventType.KeyUp -> {
                if (downKey == event.key) {
                    downKey = null
                    onDismiss()
                }
                true
            }
            else -> false
        }
    }
}

private fun noopOverlayClick() = Unit

private val WIDE_OVERLAY_THRESHOLD = 600.dp
private const val PORTRAIT_SHEET_MAX_FRACTION = 0.78f
