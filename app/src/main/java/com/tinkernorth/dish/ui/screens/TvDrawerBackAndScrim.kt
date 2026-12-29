// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import com.tinkernorth.dish.ui.theme.DishTheme

internal fun tvDrawerBackActionFor(
    drawerExpanded: Boolean,
    hasOpenDetail: Boolean,
    hasOpenModal: Boolean,
    activePlace: DishPlace = DishPlace.HOME,
): TvDrawerBackAction =
    when {
        drawerExpanded && hasOpenDetail -> TvDrawerBackAction.CLOSE_DRAWER
        drawerExpanded && activePlace != DishPlace.HOME -> TvDrawerBackAction.RETURN_TO_HOME
        !drawerExpanded && !hasOpenDetail && !hasOpenModal -> TvDrawerBackAction.OPEN_DRAWER
        else -> TvDrawerBackAction.PASS_THROUGH
    }

@Composable
internal fun TvDrawerExpandedScrimAndBack(
    activePlace: DishPlace,
    hasOpenDetail: Boolean,
    onCloseDrawerToContent: () -> Unit,
    onSelectPlace: (DishPlace) -> Unit,
) {
    // Higher-priority LIFO BackHandler (registered AFTER content()): while the TV drawer
    // is expanded, Back closes ONLY the drawer over any open detail screen (NAV-AND-20),
    // returns to HOME from non-Home tabs (NAV-AND-22), and passes through to exit only
    // when expanded on HOME root!
    val openAction =
        tvDrawerBackActionFor(
            drawerExpanded = true,
            hasOpenDetail = hasOpenDetail,
            hasOpenModal = false,
            activePlace = activePlace,
        )
    BackHandler(enabled = openAction != TvDrawerBackAction.PASS_THROUGH) {
        handleTvExpandedDrawerBack(openAction, onCloseDrawerToContent, onSelectPlace)
    }
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .focusProperties { canFocus = false }
                .background(DishTheme.colors.scrim)
                .clickable(interactionSource = null, indication = null, onClick = onCloseDrawerToContent),
    )
}

private fun handleTvExpandedDrawerBack(
    action: TvDrawerBackAction,
    onCloseDrawerToContent: () -> Unit,
    onSelectPlace: (DishPlace) -> Unit,
) {
    when (action) {
        TvDrawerBackAction.CLOSE_DRAWER -> onCloseDrawerToContent()
        TvDrawerBackAction.RETURN_TO_HOME -> onSelectPlace(DishPlace.HOME)
        TvDrawerBackAction.OPEN_DRAWER, TvDrawerBackAction.PASS_THROUGH -> Unit
    }
}
