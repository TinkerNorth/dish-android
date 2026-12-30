// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.ui.common.rememberAppArtImage
import com.tinkernorth.dish.ui.kit.DishArtBitmap
import com.tinkernorth.dish.ui.kit.DishArtFallbackCard
import com.tinkernorth.dish.ui.kit.DishAspectFramedArt
import com.tinkernorth.dish.ui.kit.DishStatusDot
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.dishFocusRing
import com.tinkernorth.dish.ui.kit.dishTvFocusVisual
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Wide `16:9` pinned launcher card for `Desktop`, `Steam Big Picture`, and `Playnite` (D-104).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PinnedLauncherCard(
    hostId: String,
    item: AppLibraryItemUi,
    onLaunch: () -> Unit,
    onOpenSettings: () -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val artImage by rememberAppArtImage(
        hostId = hostId,
        appId = item.id,
        variant = item.preferredHeroVariant,
        expectedEtag = item.preferredHeroEtag,
        enabled = item.hasAnyPosterArt,
    )
    Box(
        modifier =
            modifier.libraryCardContainer(
                aspectRatio = LAUNCHER_ASPECT_RATIO,
                running = item.running,
                interaction = interaction,
                onLaunch = onLaunch,
                onOpenSettings = onOpenSettings,
                onFocused = onFocused,
            ),
    ) {
        LibraryCardArtwork(
            item = item,
            art = artImage?.let(::DishArtBitmap),
            containerIsWide = true,
            isLauncher = true,
            stopMidpoint = 0.5f,
        )
        CardTopCornerPills(
            item = item,
            onArt = true,
            modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().padding(DishSpace.s3),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(DishSpace.s4),
        ) {
            DishText(
                text = item.name,
                style = DishType.buttonLabel,
                color = colors.artOnScrim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (item.running) DishStatusDot(tone = DishTone.SUCCESS)
        }
    }
}

/**
 * `2:3` portrait game poster card (D-104) with cached local artwork behind `artScrim`/`artOnScrim`
 * or a deterministic typographic fallback tile when no local cover exists. Max 2 corner pills.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GamePosterCard(
    hostId: String,
    item: AppLibraryItemUi,
    onLaunch: () -> Unit,
    onOpenSettings: () -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val coverImage by rememberAppArtImage(
        hostId = hostId,
        appId = item.id,
        variant = item.preferredPosterVariant,
        expectedEtag = item.preferredPosterEtag,
        enabled = item.hasAnyPosterArt,
    )
    Box(
        modifier =
            modifier
                .libraryCardContainer(
                    aspectRatio = POSTER_ASPECT_RATIO,
                    running = item.running,
                    interaction = interaction,
                    onLaunch = onLaunch,
                    onOpenSettings = onOpenSettings,
                    onFocused = onFocused,
                ),
    ) {
        LibraryCardArtwork(
            item = item,
            art = coverImage?.let(::DishArtBitmap),
            containerIsWide = false,
            isLauncher = false,
            stopMidpoint = 0.55f,
        )
        CardTopCornerPills(
            item = item,
            onArt = true,
            modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().padding(DishSpace.s3),
        )
        Column(
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(DishSpace.s4),
        ) {
            DishText(
                text = item.name,
                style = DishType.buttonLabel,
                color = colors.artOnScrim,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val context = LocalContext.current
            val playtime = item.playtimeMinutes?.let { formatPlaytimeCompact(context, it) }.orEmpty()
            if (playtime.isNotEmpty()) {
                Spacer(modifier = Modifier.height(DishSpace.s1))
                DishText(
                    text = playtime,
                    style = DishType.caption,
                    color = colors.artOnScrim.copy(alpha = 0.8f),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.LibraryCardArtwork(
    item: AppLibraryItemUi,
    art: DishArtBitmap?,
    containerIsWide: Boolean,
    isLauncher: Boolean,
    stopMidpoint: Float,
) {
    val colors = DishTheme.colors
    if (art != null) {
        DishAspectFramedArt(
            art = art,
            containerIsWide = containerIsWide,
            scrimColor = colors.artScrim,
            topScrimColor = colors.artTopScrim,
            stopMidpoint = stopMidpoint,
        )
    } else {
        DishArtFallbackCard(
            appId = item.id,
            title = item.name,
            iconRes = launcherIconResFor(item.kind),
            isLauncher = isLauncher,
            isRunning = item.running,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.libraryCardContainer(
    aspectRatio: Float,
    running: Boolean,
    interaction: MutableInteractionSource,
    onLaunch: () -> Unit,
    onOpenSettings: () -> Unit,
    onFocused: () -> Unit,
): Modifier {
    val colors = DishTheme.colors
    val focusModifier =
        if (LocalIsTelevision.current) {
            Modifier.dishTvFocusVisual(
                interactionSource = interaction,
                cornerRadius = POSTER_CORNER_RADIUS,
                scaleOnFocus = true,
            )
        } else {
            Modifier.dishFocusRing(shape = DishShape.card, color = colors.primary)
        }
    return this
        .aspectRatio(aspectRatio)
        .onFocusChanged { notifyCardFocus(it, onFocused) }
        .onPreviewKeyEvent { handleCardSettingsKey(it, onOpenSettings) }
        .then(focusModifier)
        .clip(DishShape.card)
        .drawDishSurface(
            shape = DishShape.card,
            fillColor = colors.surfaceDim,
            borderColor = if (running) colors.primary else colors.outlineSubtle,
            borderWidth = if (running) 2.dp else 1.dp,
        ).combinedClickable(
            interactionSource = interaction,
            indication = null,
            onClick = onLaunch,
            onLongClick = onOpenSettings,
        )
}

/** At most 2 compact corner pills per card (D-104): optional source badge + top-priority status badge. */
@Composable
private fun CardTopCornerPills(
    item: AppLibraryItemUi,
    onArt: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val runningLabel = stringResource(id = R.string.dish_running)
    val customLabel = stringResource(id = R.string.dish_custom)
    val hdrLabel = stringResource(id = R.string.dish_hdr)
    val statusBadge =
        when {
            item.running -> runningLabel to colors.success
            item.customOverrideCount > 0 -> customLabel to colors.primary
            item.hdrSupported -> hdrLabel to colors.onSurface
            else -> null
        }
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier,
    ) {
        val source = item.sourceLabel
        if (!source.isNullOrBlank()) {
            LibraryMiniPill(
                text = source,
                bg = if (onArt) colors.artScrim else colors.surface,
                fg = if (onArt) colors.artOnScrim else colors.mutedStrong,
            )
        } else {
            Spacer(modifier = Modifier.size(1.dp))
        }
        if (statusBadge != null) {
            val (label, accent) = statusBadge
            LibraryMiniPill(
                text = label,
                bg = if (onArt) colors.artScrim else colors.surface,
                fg = if (onArt) colors.artOnScrim else accent,
            )
        }
    }
}

@Composable
internal fun LibraryMiniPill(
    text: String,
    bg: Color,
    fg: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .clip(DishShape.chip)
                .background(bg)
                .padding(horizontal = DishSpace.s3, vertical = DishSpace.s1),
    ) {
        DishText(
            text = text,
            style = DishType.eyebrow,
            color = fg,
            maxLines = 1,
        )
    }
}

private fun launcherIconResFor(kind: ScreenAppKind): Int =
    when (kind) {
        ScreenAppKind.DESKTOP -> R.drawable.ic_app_desktop
        ScreenAppKind.STEAM_BIG_PICTURE, ScreenAppKind.PLAYNITE, ScreenAppKind.OTHER -> R.drawable.ic_gamepad
    }

private fun notifyCardFocus(
    state: FocusState,
    onFocused: () -> Unit,
) {
    if (state.isFocused) onFocused()
}

private fun handleCardSettingsKey(
    event: KeyEvent,
    onOpenSettings: () -> Unit,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val opensDrawer = event.key == Key.Menu || event.key == Key.ButtonX
    if (!opensDrawer) return false
    onOpenSettings()
    return true
}

private const val POSTER_ASPECT_RATIO = 2f / 3f
private const val LAUNCHER_ASPECT_RATIO = 16f / 9f
private val POSTER_CORNER_RADIUS = 12.dp
