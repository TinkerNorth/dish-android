// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishTheme

/**
 * Unified Dish Material 3 modal bottom sheet (D-84.1, D-113):
 * - Caps width to [DishLayout.sheetMaxWidth] (`560 dp`).
 * - Applies `statusBars(Horizontal) ∪ navigationBars ∪ displayCutout ∪ ime` exactly once.
 * - Caps body height via [Modifier.dishBoundedSheetHeight] and optionally isolates vertical scroll
 *   from sheet swipe-to-dismiss via [Modifier.dishIsolateSheetScroll].
 * - Invokes [LocalDishModalGuard] inside the sheet's `DialogWindow` so connected gamepads keep
 *   forwarding to the PC and never leak focus navigation into the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DishModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = DishTheme.colors.surface,
    shouldDismissOnBackPress: Boolean = true,
    scrollable: Boolean = true,
    forceDarkCinema: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = DISH_MODAL_SHEET_ENABLED_VALUES,
        )
    val properties =
        remember(shouldDismissOnBackPress) {
            ModalBottomSheetProperties(shouldDismissOnBackPress = shouldDismissOnBackPress)
        }
    if (forceDarkCinema) {
        DishTheme(darkTheme = true) {
            DishModalBottomSheetHost(
                onDismissRequest = onDismissRequest,
                sheetState = sheetState,
                properties = properties,
                containerColor = DishTheme.colors.surfaceFloating,
                scrollable = scrollable,
                modifier = modifier,
                content = content,
            )
        }
    } else {
        DishModalBottomSheetHost(
            onDismissRequest = onDismissRequest,
            sheetState = sheetState,
            properties = properties,
            containerColor = containerColor,
            scrollable = scrollable,
            modifier = modifier,
            content = content,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DishModalBottomSheetHost(
    onDismissRequest: () -> Unit,
    sheetState: androidx.compose.material3.SheetState,
    properties: ModalBottomSheetProperties,
    containerColor: Color,
    scrollable: Boolean,
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        sheetMaxWidth = DishLayout.sheetMaxWidth,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        containerColor = containerColor,
        properties = properties,
        modifier = modifier,
    ) {
        LocalDishModalGuard.current()
        val sheetInsets =
            WindowInsets.statusBars
                .only(WindowInsetsSides.Horizontal)
                .union(WindowInsets.navigationBars)
                .union(WindowInsets.displayCutout)
                .union(WindowInsets.ime)
        if (scrollable) {
            val scrollState = rememberScrollState()
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(sheetInsets)
                        .dishBoundedSheetHeight()
                        .dishIsolateSheetScroll(
                            enabled = { scrollState.canScrollForward || scrollState.canScrollBackward },
                        ).verticalScroll(scrollState),
                content = content,
            )
        } else {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(sheetInsets)
                        .dishBoundedSheetHeight(),
                content = content,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private val DISH_MODAL_SHEET_ENABLED_VALUES = setOf(SheetValue.Hidden, SheetValue.Expanded)
