// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MediumTopAppBar
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Pure D-80 Law 2 top-bar gate: enables collapsing M3 [MediumTopAppBar] only when the screen owns
 * its title and is NOT in `CompactHeight` (`< 480 dp`), preserving the `<= 28%` vertical chrome
 * budget on landscape phones and split-screen viewports.
 */
fun dishUsesMediumTopAppBar(
    metrics: DishWindowMetrics,
    showTitle: Boolean = true,
): Boolean = showTitle && !metrics.isCompactHeight

/**
 * Collapsing Material 3 [MediumTopAppBar] inside a plain [Column] (no `Scaffold`, single-applied
 * insets in `DishNavChrome`, `windowInsets = WindowInsets(0)`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DishMediumTopAppBarContainer(
    title: String,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Column(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
    ) {
        MediumTopAppBar(
            title = {
                Text(
                    text = title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            actions = actions,
            windowInsets = ZeroWindowInsets,
            colors = dishTopAppBarColors(),
            scrollBehavior = scrollBehavior,
        )
        content()
    }
}

/**
 * Detail-screen Material 3 [TopAppBar] with `pinnedScrollBehavior` in regular height and
 * `enterAlwaysScrollBehavior` in `CompactHeight` so detail titles collapse cleanly on short
 * screens while staying pinned on portrait phones and tablets.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberDishDetailTopAppBarScrollBehavior(): TopAppBarScrollBehavior {
    val compactHeight = currentDishWindowMetrics().isCompactHeight
    return if (compactHeight) {
        TopAppBarDefaults.enterAlwaysScrollBehavior()
    } else {
        TopAppBarDefaults.pinnedScrollBehavior()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DishDetailTopAppBar(
    title: String,
    subtitle: String?,
    showBackButton: Boolean,
    backDescription: String,
    onBack: () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
    modifier: Modifier = Modifier,
    subtitleOverflow: TextOverflow = TextOverflow.Ellipsis,
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = title,
                    style = DishType.heading,
                    color = DishTheme.colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = DishType.caption,
                        color = DishTheme.colors.muted,
                        maxLines = 1,
                        overflow = subtitleOverflow,
                    )
                }
            }
        },
        navigationIcon = {
            if (showBackButton) {
                DishTooltip(text = backDescription) {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_chevron_left),
                            contentDescription = backDescription,
                            tint = DishTheme.colors.onSurface,
                        )
                    }
                }
            }
        },
        actions = actions,
        windowInsets = ZeroWindowInsets,
        colors = dishTopAppBarColors(),
        scrollBehavior = scrollBehavior,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun dishTopAppBarColors() =
    TopAppBarDefaults.topAppBarColors(
        containerColor = Color.Transparent,
        scrolledContainerColor = DishTheme.colors.surface,
        navigationIconContentColor = DishTheme.colors.onSurface,
        titleContentColor = DishTheme.colors.onSurface,
        actionIconContentColor = DishTheme.colors.onSurface,
    )

private val ZeroWindowInsets = WindowInsets(0, 0, 0, 0)
