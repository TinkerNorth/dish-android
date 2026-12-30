// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.DEFAULT_HERO_HEIGHT_PX
import com.tinkernorth.dish.core.model.DEFAULT_HERO_WIDTH_PX
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.net.ScreenRoute
import com.tinkernorth.dish.ui.common.rememberAppArtImage
import com.tinkernorth.dish.ui.kit.DishArtBitmap
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishModalBottomSheet
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishResponsiveRow
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.LocalDishModalGuard
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.fallbackPaletteIndex
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.theme.DishFallbackPalette
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import java.text.DateFormat
import java.util.Date

/**
 * Pre-launch Game Detail & Tier 3 Per-Game Stream Settings container (D-103 + D-104):
 * - Android TV: 380 dp trailing D-pad focus drawer (`DishLayout.tvDrawerWidth`).
 * - Phone / Tablet: unified [DishModalBottomSheet].
 */
@Composable
internal fun GameDetailAndSettingsOverlay(
    hostId: String,
    item: AppLibraryItemUi,
    editorUi: StreamSettingsEditorUi,
    onPlay: () -> Unit,
    onCloseApp: (force: Boolean) -> Unit,
    onOverrideChange: (StreamSettingsOverride) -> Unit,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onResetOverride: () -> Unit,
    onDismiss: () -> Unit,
    viewerCount: Int = 1,
) {
    var pendingCloseForce by remember { mutableStateOf<Boolean?>(null) }
    val requestCloseApp: (Boolean) -> Unit = { force -> pendingCloseForce = force }
    if (LocalIsTelevision.current) {
        GameDetailTrailingDrawer(
            hostId = hostId,
            item = item,
            editorUi = editorUi,
            drawerWidth = DishLayout.tvDrawerWidth,
            onPlay = onPlay,
            onCloseApp = requestCloseApp,
            onOverrideChange = onOverrideChange,
            onEffectiveChange = onEffectiveChange,
            onResetOverride = onResetOverride,
            onDismiss = onDismiss,
        )
    } else {
        DishModalBottomSheet(
            onDismissRequest = onDismiss,
            containerColor = DishTheme.colors.surfaceFloating,
        ) {
            GameDetailAndSettingsBody(
                hostId = hostId,
                item = item,
                editorUi = editorUi,
                firstFocus = null,
                scrollable = false,
                onPlay = onPlay,
                onCloseApp = requestCloseApp,
                onOverrideChange = onOverrideChange,
                onEffectiveChange = onEffectiveChange,
                onResetOverride = onResetOverride,
                onDismiss = onDismiss,
                modifier = Modifier.fillMaxWidth().padding(horizontal = DishSpace.s6, vertical = DishSpace.s4),
            )
        }
    }
    val forceClose = pendingCloseForce
    if (forceClose != null) {
        ConfirmCloseAppDialog(
            appName = item.name,
            stopsPictureEverywhere = true,
            viewerCount = viewerCount,
            onDismiss = { pendingCloseForce = null },
            onConfirm = {
                closeAndInvoke(
                    dismiss = { pendingCloseForce = null },
                    action = { onCloseApp(forceClose) },
                )
            },
        )
    }
}

@Composable
private fun GameDetailTrailingDrawer(
    hostId: String,
    item: AppLibraryItemUi,
    editorUi: StreamSettingsEditorUi,
    drawerWidth: androidx.compose.ui.unit.Dp,
    onPlay: () -> Unit,
    onCloseApp: (force: Boolean) -> Unit,
    onOverrideChange: (StreamSettingsOverride) -> Unit,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onResetOverride: () -> Unit,
    onDismiss: () -> Unit,
) {
    LocalDishModalGuard.current()
    BackHandler(enabled = true, onBack = onDismiss)
    val colors = DishTheme.colors
    val firstFocus = remember { FocusRequester() }
    val scrimInteraction = remember { MutableInteractionSource() }
    val panelInteraction = remember { MutableInteractionSource() }
    LaunchedEffect(item.id) {
        firstFocus.requestFocusWithRetry()
    }
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(colors.scrim)
                .onPreviewKeyEvent { handleDrawerDismissKey(it, onDismiss) },
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .clickable(interactionSource = scrimInteraction, indication = null, onClick = onDismiss),
        )
        Box(
            modifier =
                Modifier
                    .align(Alignment.CenterEnd)
                    .width(drawerWidth)
                    .fillMaxHeight()
                    .padding(DishSpace.s4)
                    .clip(DishShape.card)
                    .drawDishSurface(
                        shape = DishShape.card,
                        fillColor = colors.surfaceFloating,
                        borderColor = colors.outline,
                    ).clickable(interactionSource = panelInteraction, indication = null, onClick = ::noopDrawerClick)
                    .focusGroup(),
        ) {
            GameDetailAndSettingsBody(
                hostId = hostId,
                item = item,
                editorUi = editorUi,
                firstFocus = firstFocus,
                scrollable = true,
                onPlay = onPlay,
                onCloseApp = onCloseApp,
                onOverrideChange = onOverrideChange,
                onEffectiveChange = onEffectiveChange,
                onResetOverride = onResetOverride,
                onDismiss = onDismiss,
                modifier = Modifier.fillMaxSize().padding(DishSpace.s6),
            )
        }
    }
}

@Composable
private fun GameDetailAndSettingsBody(
    hostId: String,
    item: AppLibraryItemUi,
    editorUi: StreamSettingsEditorUi,
    firstFocus: FocusRequester?,
    scrollable: Boolean,
    onPlay: () -> Unit,
    onCloseApp: (force: Boolean) -> Unit,
    onOverrideChange: (StreamSettingsOverride) -> Unit,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onResetOverride: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val heroVariant = if (item.hasHeroArt) ScreenRoute.ART_VARIANT_HERO else ScreenRoute.ART_VARIANT_COVER
    val heroEtag = if (item.hasHeroArt) item.heroEtag else item.coverEtag
    val heroImage by rememberAppArtImage(
        hostId = hostId,
        appId = item.id,
        variant = heroVariant,
        expectedEtag = heroEtag,
        enabled = item.hasHeroArt || item.hasCoverArt,
        maxWidthPx = DEFAULT_HERO_WIDTH_PX,
        maxHeightPx = DEFAULT_HERO_HEIGHT_PX,
    )
    val logoImage by rememberAppArtImage(
        hostId = hostId,
        appId = item.id,
        variant = ScreenRoute.ART_VARIANT_LOGO,
        expectedEtag = item.logoEtag,
        enabled = item.hasLogoArt,
    )
    val bodyModifier = if (scrollable) modifier.verticalScroll(rememberScrollState()) else modifier
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
        modifier = bodyModifier,
    ) {
        GameDetailHeroBanner(
            item = item,
            heroImage = heroImage?.let(::DishArtBitmap),
            logoImage = logoImage?.let(::DishArtBitmap),
        )
        GameDetailActionsRow(
            item = item,
            firstFocus = firstFocus,
            onPlay = onPlay,
            onCloseApp = onCloseApp,
            onDismiss = onDismiss,
        )
        GameMetadataFactsBlock(item = item)
        StreamSettingsEditorPanel(
            ui = editorUi,
            onEffectiveChange = onEffectiveChange,
            onOverrideChange = onOverrideChange,
            onResetAll = onResetOverride,
            title = stringResource(id = R.string.dish_game_settings),
            scrollable = false,
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
    }
}

@Composable
private fun GameDetailHeroBanner(
    item: AppLibraryItemUi,
    heroImage: DishArtBitmap?,
    logoImage: DishArtBitmap?,
) {
    val colors = DishTheme.colors
    val fallbackBrush =
        remember(item.id) {
            val stop = DishFallbackPalette.stops[fallbackPaletteIndex(item.id)]
            Brush.linearGradient(colors = listOf(stop.start, stop.end))
        }
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .aspectRatio(HERO_ASPECT_RATIO)
                .clip(DishShape.card)
                .background(fallbackBrush),
    ) {
        if (heroImage != null) {
            GameDetailHeroArtBackdrop(heroImage = heroImage, hasWideHero = item.hasHeroArt)
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(Brush.verticalGradient(colors = listOf(Color.Transparent, colors.artScrim))),
            )
        }
        Column(modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(DishSpace.s5)) {
            if (logoImage != null) {
                Image(
                    bitmap = logoImage.bitmap,
                    contentDescription = item.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.heightIn(max = LOGO_MAX_HEIGHT),
                )
            } else {
                DishText(
                    text = item.name,
                    style = DishType.title,
                    color = colors.artOnScrim,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.GameDetailHeroArtBackdrop(
    heroImage: DishArtBitmap,
    hasWideHero: Boolean,
) {
    if (hasWideHero) {
        Image(
            bitmap = heroImage.bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        // Portrait cover fallback (DRIFT-035): ambient dimmed backdrop + centered Fit cover.
        Image(
            bitmap = heroImage.bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = 0.25f,
            modifier = Modifier.fillMaxSize(),
        )
        Image(
            bitmap = heroImage.bitmap,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxHeight().align(Alignment.Center),
        )
    }
}

@Composable
private fun GameDetailActionsRow(
    item: AppLibraryItemUi,
    firstFocus: FocusRequester?,
    onPlay: () -> Unit,
    onCloseApp: (force: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    DishResponsiveRow(horizontalSpacing = DishSpace.s3, modifier = Modifier.fillMaxWidth()) {
        val playModifier = if (firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier
        DishPrimaryButton(
            text = stringResource(id = R.string.dish_play),
            onClick = onPlay,
            modifier = playModifier,
        )
        if (item.running && item.kind != ScreenAppKind.DESKTOP) {
            DishSecondaryButton(
                text = stringResource(id = if (item.closing) R.string.dish_force_close else R.string.dish_close_app),
                onClick = { onCloseApp(item.closing) },
            )
        }
        DishTextButton(
            text = stringResource(id = R.string.dish_close),
            onClick = onDismiss,
        )
    }
}

@Composable
private fun GameMetadataFactsBlock(item: AppLibraryItemUi) {
    val rows = rememberGameFactRows(item)
    if (rows.isEmpty()) return
    val colors = DishTheme.colors
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(DishShape.control)
                .background(colors.surfaceDim)
                .padding(DishSpace.s4),
    ) {
        for ((label, value) in rows) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                DishEyebrow(text = label)
                DishText(
                    text = value,
                    style = DishType.detail,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun rememberGameFactRows(item: AppLibraryItemUi): List<Pair<String, String>> {
    val context = LocalContext.current
    val sourceLabel = stringResource(id = R.string.dish_source)
    val lastPlayedLabel = stringResource(id = R.string.dish_last_played)
    val playtimeLabel = stringResource(id = R.string.dish_playtime)
    val yearLabel = stringResource(id = R.string.dish_release_year)
    val genresLabel = stringResource(id = R.string.dish_genres)
    val sizeLabel = stringResource(id = R.string.dish_install_size)
    val hdrLabel = stringResource(id = R.string.dish_hdr)
    val hdr10Value = stringResource(id = R.string.dish_hdr10)
    return remember(context, item, sourceLabel, lastPlayedLabel, playtimeLabel, yearLabel, genresLabel, sizeLabel, hdrLabel, hdr10Value) {
        buildList {
            item.sourceLabel?.let { add(sourceLabel to it) }
            item.lastPlayed?.let { ts ->
                val formatted = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ts * 1000L))
                add(lastPlayedLabel to formatted)
            }
            item.playtimeMinutes?.let { formatPlaytimeCompact(context, it) }?.takeIf(String::isNotEmpty)?.let {
                add(playtimeLabel to it)
            }
            item.releaseYear?.let { add(yearLabel to it.toString()) }
            if (item.genres.isNotEmpty()) add(genresLabel to item.genres.take(3).joinToString(", "))
            item.sizeOnDiskBytes?.let { formatInstallSizeBytes(context, it) }?.takeIf(String::isNotEmpty)?.let {
                add(sizeLabel to it)
            }
            if (item.hdrSupported) add(hdrLabel to hdr10Value)
        }
    }
}

private fun handleDrawerDismissKey(
    event: KeyEvent,
    onDismiss: () -> Unit,
): Boolean {
    val dismiss = event.key == Key.Back || event.key == Key.Escape || event.key == Key.ButtonB
    if (!dismiss || event.type != KeyEventType.KeyDown) return false
    onDismiss()
    return true
}

private fun noopDrawerClick() = Unit

private const val HERO_ASPECT_RATIO = 16f / 9f
private val LOGO_MAX_HEIGHT = 48.dp
