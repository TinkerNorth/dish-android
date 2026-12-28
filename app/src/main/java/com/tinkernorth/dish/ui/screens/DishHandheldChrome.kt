// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.system.GamepadGlyphBrand
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishToastHost
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Immutable
data class HandheldPromptItem(
    val glyph: String,
    val label: String,
)

/** Returns the dynamic bottom Button Prompt Bar glyphs for [brand] (D-100). */
fun handheldPromptGlyphs(
    brand: GamepadGlyphBrand,
    selectLabel: String,
    backLabel: String,
    detailsLabel: String,
    scanLabel: String,
): DishList<HandheldPromptItem> =
    when (brand) {
        GamepadGlyphBrand.PLAYSTATION ->
            DishList(
                listOf(
                    HandheldPromptItem("\u00D7", selectLabel),
                    HandheldPromptItem("\u25CB", backLabel),
                    HandheldPromptItem("\u25A1", detailsLabel),
                    HandheldPromptItem("\u25B3", scanLabel),
                ),
            )
        GamepadGlyphBrand.NINTENDO ->
            DishList(
                listOf(
                    HandheldPromptItem("A", selectLabel),
                    HandheldPromptItem("B", backLabel),
                    HandheldPromptItem("Y", detailsLabel),
                    HandheldPromptItem("X", scanLabel),
                ),
            )
        GamepadGlyphBrand.XBOX ->
            DishList(
                listOf(
                    HandheldPromptItem("A", selectLabel),
                    HandheldPromptItem("B", backLabel),
                    HandheldPromptItem("X", detailsLabel),
                    HandheldPromptItem("Y", scanLabel),
                ),
            )
    }

/** Advances or rewinds the 4 places on `LB` / `RB` press in Android Handheld Mode (D-100). */
fun stepHandheldPlace(
    current: DishPlace,
    direction: Int,
): DishPlace {
    val places = TV_NAV_PLACES
    val idx = places.indexOf(current).coerceAtLeast(0)
    val nextIdx = (idx + direction).coerceIn(0, places.lastIndex)
    return places[nextIdx]
}

internal val LocalIsHandheld = compositionLocalOf { false }
internal val LocalHandheldGlyphBrand = compositionLocalOf { GamepadGlyphBrand.XBOX }
internal val LocalHandheldLibraryContext = compositionLocalOf { false }

/**
 * Android Gaming Handheld shell chrome (D-100, D-103, D-104):
 * - Top `48 dp` `LB` / `RB` tab bar across all 4 places (`Home · Controllers · Connections · Settings`).
 * - Full gamepad focus navigation inside [content].
 * - Bottom `36 dp` dynamic Button Prompt Bar adapting glyphs to the active controller brand and
 *   active screen context (`Game settings` / `Filter` in Library, `Details` / `Scan again` elsewhere).
 */
@Composable
internal fun DishHandheldChrome(
    selectedPlace: DishPlace,
    glyphBrand: GamepadGlyphBrand,
    snackbarHostState: SnackbarHostState,
    onSelectPlace: (DishPlace) -> Unit,
    content: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    inAppLibrary: Boolean = false,
) {
    val selectLabel = stringResource(id = R.string.dish_handheld_prompt_select)
    val backLabel = stringResource(id = R.string.dish_back)
    val detailsLabel =
        stringResource(
            id = if (inAppLibrary) R.string.dish_game_settings else R.string.dish_handheld_prompt_details,
        )
    val scanLabel =
        stringResource(
            id = if (inAppLibrary) R.string.dish_handheld_prompt_filter else R.string.dish_scan_again,
        )
    val prompts =
        remember(glyphBrand, selectLabel, backLabel, detailsLabel, scanLabel) {
            handheldPromptGlyphs(glyphBrand, selectLabel, backLabel, detailsLabel, scanLabel)
        }

    val bumperHandler = remember(selectedPlace, onSelectPlace) { HandheldBumperHandler(selectedPlace, onSelectPlace) }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .background(DishTheme.colors.background)
                .onPreviewKeyEvent(bumperHandler::handle),
    ) {
        HandheldTopNavBar(selectedPlace = selectedPlace, onSelectPlace = onSelectPlace)
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            content()
            DishToastHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter).padding(DishSpace.s4),
            )
        }
        HandheldPromptBar(prompts = prompts)
    }
}

@Composable
private fun HandheldTopNavBar(
    selectedPlace: DishPlace,
    onSelectPlace: (DishPlace) -> Unit,
) {
    val colors = DishTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier =
            Modifier
                .fillMaxWidth()
                .height(DishSize.handheldNavBar)
                .background(colors.surface)
                .padding(horizontal = DishSpace.s6),
    ) {
        HandheldBumperBadge(text = "LB")
        Row(
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            for (place in TV_NAV_PLACES) {
                val active = place == selectedPlace
                val fill = if (active) colors.primaryFill else Color.Transparent
                val fg = if (active) colors.onPrimaryFill else colors.muted
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
                    modifier =
                        Modifier
                            .clip(DishShape.pill)
                            .background(fill)
                            .clickable { onSelectPlace(place) }
                            .padding(horizontal = DishSpace.s4, vertical = DishSpace.s2),
                ) {
                    DishIcon(iconRes = place.iconRes, tint = fg, size = HANDHELD_NAV_ICON_SIZE)
                    DishText(
                        text = stringResource(id = place.labelRes),
                        style = DishType.buttonLabel,
                        color = fg,
                        maxLines = 1,
                    )
                }
            }
        }
        HandheldBumperBadge(text = "RB")
    }
}

@Composable
private fun HandheldBumperBadge(text: String) {
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(DishTheme.colors.controlFill)
                .padding(horizontal = DishSpace.s3, vertical = DishSpace.s1),
    ) {
        DishText(text = text, style = DishType.monoDetail, color = DishTheme.colors.mutedStrong)
    }
}

@Composable
private fun HandheldPromptBar(prompts: DishList<HandheldPromptItem>) {
    val colors = DishTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier =
            Modifier
                .fillMaxWidth()
                .height(DishSize.handheldPromptBar)
                .background(colors.surface)
                .padding(horizontal = DishSpace.s6),
    ) {
        for (item in prompts) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier
                            .clip(DishShape.pill)
                            .background(colors.controlFill)
                            .padding(horizontal = DishSpace.s2, vertical = 2.dp),
                ) {
                    DishText(text = item.glyph, style = DishType.monoDetail, color = colors.onSurface)
                }
                DishText(text = item.label, style = DishType.caption, color = colors.muted)
            }
        }
    }
}

internal class HandheldBumperHandler(
    private val selectedPlace: DishPlace,
    private val onSelectPlace: (DishPlace) -> Unit,
) {
    fun handle(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        return when (event.key) {
            Key.ButtonL1 -> {
                onSelectPlace(stepHandheldPlace(selectedPlace, -1))
                true
            }
            Key.ButtonR1 -> {
                onSelectPlace(stepHandheldPlace(selectedPlace, 1))
                true
            }
            else -> false
        }
    }
}

private val HANDHELD_NAV_ICON_SIZE = 18.dp
