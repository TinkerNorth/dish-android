// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishSessionBar
import com.tinkernorth.dish.ui.kit.DishSessionBarUi
import com.tinkernorth.dish.ui.kit.DishToastHost
import com.tinkernorth.dish.ui.kit.DishUpdateChip
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme

/**
 * Top-level 4-place adaptive shell (D-62, D-63, D-75):
 * Bottom navigation bar on compact widths (< 600 dp), navigation rail on medium/expanded widths,
 * docked live session bar (S0-S9), and GitHub-only update chip. Zero floating donate pills or
 * toolbar hearts anywhere in app chrome.
 */
@Composable
fun DishAppChrome(
    selectedPlace: DishPlace,
    sessionBar: DishSessionBarUi,
    updateChip: DishUpdateChipUi?,
    snackbarHostState: SnackbarHostState,
    onSelectPlace: (DishPlace) -> Unit,
    onOpenMouse: (String?) -> Unit,
    onDimNow: () -> Unit,
    onToggleMicMute: () -> Unit,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
    content: @Composable () -> Unit,
) {
    NavigationSuiteScaffold(
        navigationSuiteItems = {
            for (place in DishPlace.entries) {
                item(
                    selected = selectedPlace == place,
                    onClick = { onSelectPlace(place) },
                    icon = {
                        Icon(
                            painter = painterResource(id = place.iconRes),
                            contentDescription = stringResource(id = place.labelRes),
                            modifier = Modifier.size(DishSize.glyphMd),
                        )
                    },
                    label = { Text(text = stringResource(id = place.labelRes)) },
                )
            }
        },
        containerColor = DishTheme.colors.background,
        contentColor = DishTheme.colors.onSurface,
    ) {
        DishChromeScaffoldBody(
            sessionBar = sessionBar,
            updateChip = updateChip,
            snackbarHostState = snackbarHostState,
            onOpenMouse = onOpenMouse,
            onDimNow = onDimNow,
            onToggleMicMute = onToggleMicMute,
            onOpenUpdate = onOpenUpdate,
            onDismissUpdate = onDismissUpdate,
            content = content,
        )
    }
}

@Composable
private fun DishChromeScaffoldBody(
    sessionBar: DishSessionBarUi,
    updateChip: DishUpdateChipUi?,
    snackbarHostState: SnackbarHostState,
    onOpenMouse: (String?) -> Unit,
    onDimNow: () -> Unit,
    onToggleMicMute: () -> Unit,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
    content: @Composable () -> Unit,
) {
    Scaffold(
        containerColor = DishTheme.colors.background,
        contentColor = DishTheme.colors.onSurface,
        snackbarHost = { DishToastHost(hostState = snackbarHostState) },
        bottomBar = {
            ChromeBottomDock(
                sessionBar = sessionBar,
                updateChip = updateChip,
                onOpenMouse = onOpenMouse,
                onDimNow = onDimNow,
                onToggleMicMute = onToggleMicMute,
                onOpenUpdate = onOpenUpdate,
                onDismissUpdate = onDismissUpdate,
            )
        },
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(DishTheme.colors.background)
                    .padding(innerPadding),
        ) {
            content()
        }
    }
}

@Composable
private fun ChromeBottomDock(
    sessionBar: DishSessionBarUi,
    updateChip: DishUpdateChipUi?,
    onOpenMouse: (String?) -> Unit,
    onDimNow: () -> Unit,
    onToggleMicMute: () -> Unit,
    onOpenUpdate: () -> Unit,
    onDismissUpdate: () -> Unit,
) {
    val showUpdate = updateChip != null && updateChip.visible
    if (!sessionBar.visible && !showUpdate) return
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = DishSpace.s8, vertical = DishSpace.s4),
    ) {
        if (showUpdate) {
            DishUpdateChip(
                ui = updateChip,
                dismissDescription = stringResource(id = R.string.update_pill_dismiss),
                onOpenUpdate = onOpenUpdate,
                onDismiss = onDismissUpdate,
                modifier = Modifier.padding(bottom = if (sessionBar.visible) DishSpace.s4 else DishSpace.s1),
            )
        }
        if (sessionBar.visible) {
            DishSessionBar(
                ui = sessionBar,
                micLiveLabel = stringResource(id = R.string.session_bar_mic_live),
                openMouseLabel = stringResource(id = R.string.dish_open_mouse),
                dimLabel = stringResource(id = R.string.session_bar_dim),
                onOpenMouse = onOpenMouse,
                onDimNow = onDimNow,
                onToggleMicMute = onToggleMicMute,
            )
        }
    }
}
