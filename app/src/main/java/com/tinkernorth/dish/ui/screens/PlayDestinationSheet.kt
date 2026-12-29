// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.CastCapabilityTier
import com.tinkernorth.dish.core.model.NativeDishTvMatch
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishModalBottomSheet
import com.tinkernorth.dish.ui.kit.DishSpinner
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.LocalDishModalGuard
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.TV_HALO_GUTTER
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Immutable
internal data class PlayDestinationCastUi(
    val id: String,
    val name: String,
    val model: String,
    val capabilityTier: CastCapabilityTier = CastCapabilityTier.UNKNOWN,
    val nativeDish: NativeDishTvMatch? = null,
    val isSelected: Boolean = false,
)

@Immutable
internal data class PlayDestinationSheetUi(
    val pcName: String,
    val currentChoice: PcDetailShowOnChoice,
    val searchingTvs: Boolean,
    val castBlocked: Boolean = false,
    val targets: DishList<PlayDestinationCastUi> = emptyDishList(),
)

/**
 * Unified destination picker (D-109): 3 clean groups (This Device, Dish on TV recommended with
 * automatic native/Cast deduplication, and Chromecast) rendered as a bottom sheet on Phone/Tablet
 * or a 380 dp trailing D-pad drawer on Android TV.
 */
@Composable
internal fun PlayDestinationSheet(
    ui: PlayDestinationSheetUi,
    onSelectOff: () -> Unit,
    onSelectThisDevice: () -> Unit,
    onSelectCast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (LocalIsTelevision.current) {
        TvPlayDestinationDrawer(
            ui = ui,
            onSelectOff = onSelectOff,
            onSelectThisDevice = onSelectThisDevice,
            onSelectCast = onSelectCast,
            onDismiss = onDismiss,
        )
        return
    }
    DishModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = DishTheme.colors.surfaceFloating,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DishSpace.s8, vertical = DishSpace.s4),
        ) {
            PlayDestinationHeader(pcName = ui.pcName, closeFocus = null, onDismiss = onDismiss)
            PlayDestinationGroups(
                ui = ui,
                onSelectOff = { closeAndInvoke(onDismiss, onSelectOff) },
                onSelectThisDevice = { closeAndInvoke(onDismiss, onSelectThisDevice) },
                onSelectCast = onSelectCast,
            )
            Spacer(modifier = Modifier.height(DishSpace.s4))
        }
    }
}

@Composable
private fun TvPlayDestinationDrawer(
    ui: PlayDestinationSheetUi,
    onSelectOff: () -> Unit,
    onSelectThisDevice: () -> Unit,
    onSelectCast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    LocalDishModalGuard.current()
    BackHandler(onBack = onDismiss)
    val colors = DishTheme.colors
    val closeFocus = remember { FocusRequester() }
    val scrimInteraction = remember { MutableInteractionSource() }
    val panelInteraction = remember { MutableInteractionSource() }
    LaunchedEffect(ui.pcName) { closeFocus.requestFocusWithRetry() }
    Box(modifier = Modifier.fillMaxSize().background(colors.scrim)) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .clickable(interactionSource = scrimInteraction, indication = null, onClick = onDismiss),
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier =
                Modifier
                    .align(Alignment.CenterEnd)
                    .width(DishLayout.tvDrawerWidth)
                    .fillMaxHeight()
                    .padding(TV_HALO_GUTTER)
                    .clip(DishShape.card)
                    .drawDishSurface(DishShape.card, colors.surfaceFloating, colors.outline)
                    .clickable(interactionSource = panelInteraction, indication = null, onClick = ::noopDestinationClick)
                    .focusGroup()
                    .verticalScroll(rememberScrollState())
                    .padding(DishSpace.s6),
        ) {
            PlayDestinationHeader(pcName = ui.pcName, closeFocus = closeFocus, onDismiss = onDismiss)
            PlayDestinationGroups(
                ui = ui,
                onSelectOff = { closeAndInvoke(onDismiss, onSelectOff) },
                onSelectThisDevice = { closeAndInvoke(onDismiss, onSelectThisDevice) },
                onSelectCast = onSelectCast,
            )
        }
    }
}

@Composable
private fun PlayDestinationHeader(
    pcName: String,
    closeFocus: FocusRequester?,
    onDismiss: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            DishEyebrow(text = pcName)
            DishText(
                text = stringResource(id = R.string.cast_play_on),
                style = DishType.title,
                color = DishTheme.colors.onSurface,
            )
        }
        val cancelMod = if (closeFocus != null) Modifier.focusRequester(closeFocus) else Modifier
        DishTextButton(text = stringResource(id = R.string.dish_cancel), onClick = onDismiss, modifier = cancelMod)
    }
}

@Composable
private fun PlayDestinationGroups(
    ui: PlayDestinationSheetUi,
    onSelectOff: () -> Unit,
    onSelectThisDevice: () -> Unit,
    onSelectCast: (String) -> Unit,
) {
    val nativeMatched = remember(ui.targets) { ui.targets.filter { it.nativeDish != null }.toDishList() }
    val castOnly =
        remember(ui.targets) {
            ui.targets.filter { it.nativeDish == null && it.capabilityTier != CastCapabilityTier.AUDIO_ONLY }.toDishList()
        }
    var revealWebCastForNative by remember { mutableStateOf(false) }

    PlayDestinationLocalChoices(
        currentChoice = ui.currentChoice,
        onSelectOff = onSelectOff,
        onSelectThisDevice = onSelectThisDevice,
    )
    if (nativeMatched.isNotEmpty()) {
        PlayDestinationNativeTvGroup(
            nativeMatched = nativeMatched,
            onSelectCast = onSelectCast,
            onToggleRevealWebCast = { revealWebCastForNative = !revealWebCastForNative },
        )
    }
    val visibleCast =
        remember(revealWebCastForNative, castOnly, nativeMatched) {
            if (revealWebCastForNative) (castOnly + nativeMatched).toDishList() else castOnly
        }
    if (visibleCast.isNotEmpty()) {
        PlayDestinationWebCastGroup(visibleCast = visibleCast, onSelectCast = onSelectCast)
    }
    if (ui.castBlocked) {
        DishText(
            text = stringResource(id = R.string.dish_cast_blocked_guidance),
            style = DishType.caption,
            color = DishTheme.colors.muted,
            modifier = Modifier.padding(top = DishSpace.s2),
        )
    } else {
        PlayDestinationSearchFooter(
            searchingTvs = ui.searchingTvs,
            hasAnyTv = nativeMatched.isNotEmpty() || castOnly.isNotEmpty(),
        )
    }
}

@Composable
private fun PlayDestinationLocalChoices(
    currentChoice: PcDetailShowOnChoice,
    onSelectOff: () -> Unit,
    onSelectThisDevice: () -> Unit,
) {
    val isTv = LocalIsTelevision.current
    val selfLabel = stringResource(id = if (isTv) R.string.dish_this_tv else R.string.dish_this_phone)
    DishEyebrow(text = selfLabel)
    ScreenChoiceRadioRow(
        label = selfLabel,
        selected = currentChoice == PcDetailShowOnChoice.THIS_PHONE,
        enabled = true,
        onClick = onSelectThisDevice,
    )
    if (currentChoice != PcDetailShowOnChoice.OFF) {
        ScreenChoiceRadioRow(
            label = stringResource(id = R.string.dish_off),
            selected = false,
            enabled = true,
            onClick = onSelectOff,
        )
    }
    if (currentChoice == PcDetailShowOnChoice.ANOTHER_DEVICE) {
        ScreenChoiceRadioRow(
            label = stringResource(id = R.string.dish_on_another_device),
            selected = true,
            enabled = false,
            onClick = {},
        )
    }
}

@Composable
private fun PlayDestinationNativeTvGroup(
    nativeMatched: DishList<PlayDestinationCastUi>,
    onSelectCast: (String) -> Unit,
    onToggleRevealWebCast: () -> Unit,
) {
    DishEyebrow(text = stringResource(id = R.string.cast_badge_native_tv))
    nativeMatched.forEach { target ->
        key("native_${target.id}") {
            val nativeName = target.nativeDish?.name?.takeIf(String::isNotBlank) ?: target.name
            ScreenChoiceRadioRow(
                label = "$nativeName · ${stringResource(id = R.string.cast_badge_native_tv)}",
                iconRes = R.drawable.ic_tv,
                selected = target.isSelected,
                enabled = true,
                onClick = { onSelectCast(target.id) },
            )
        }
    }
    DishTextButton(
        text = stringResource(id = R.string.cast_show_web_cast_advanced),
        onClick = onToggleRevealWebCast,
    )
}

@Composable
private fun PlayDestinationWebCastGroup(
    visibleCast: DishList<PlayDestinationCastUi>,
    onSelectCast: (String) -> Unit,
) {
    DishEyebrow(text = stringResource(id = R.string.cast_badge_web_cast))
    visibleCast.forEach { target ->
        key("cast_${target.id}") {
            Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2)) {
                ScreenChoiceRadioRow(
                    label = target.name,
                    iconRes = R.drawable.ic_tv,
                    selected = target.isSelected,
                    enabled = true,
                    onClick = { onSelectCast(target.id) },
                )
                if (target.capabilityTier == CastCapabilityTier.ANDROID_TV && target.nativeDish == null) {
                    DishText(
                        text = stringResource(id = R.string.cast_tip_install_dish_tv),
                        style = DishType.caption,
                        color = DishTheme.colors.muted,
                        modifier = Modifier.padding(start = DishSpace.s6),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayDestinationSearchFooter(
    searchingTvs: Boolean,
    hasAnyTv: Boolean,
) {
    val colors = DishTheme.colors
    if (searchingTvs) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = Modifier.padding(top = DishSpace.s2),
        ) {
            DishSpinner(color = colors.primary, size = DishSize.glyphSm)
            DishText(text = stringResource(id = R.string.dish_looking_for_tvs), style = DishType.caption, color = colors.muted)
        }
    } else if (!hasAnyTv) {
        DishText(
            text = stringResource(id = R.string.dish_no_tvs_found),
            style = DishType.caption,
            color = colors.muted,
            modifier = Modifier.padding(top = DishSpace.s2),
        )
    }
}

private fun noopDestinationClick() = Unit
