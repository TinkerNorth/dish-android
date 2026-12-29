// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import com.tinkernorth.dish.repository.DEFAULT_HERO_HEIGHT_PX
import com.tinkernorth.dish.repository.DEFAULT_HERO_WIDTH_PX
import com.tinkernorth.dish.ui.common.rememberAppArtImage
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.theme.DishTheme

@Immutable
internal data class TvAmbientBackdropTarget(
    val hostId: String,
    val appId: String,
    val variant: String,
    val etag: String?,
)

@Stable
internal class TvAmbientBackdropState {
    var target by mutableStateOf<TvAmbientBackdropTarget?>(null)
}

internal val LocalTvAmbientBackdropState = compositionLocalOf<TvAmbientBackdropState?> { null }

@Composable
internal fun TvShellAmbientBackdropLayer(target: TvAmbientBackdropTarget?) {
    if (target == null) return
    val colors = DishTheme.colors
    Box(modifier = Modifier.fillMaxSize().background(colors.background)) {
        Crossfade(targetState = target, label = "tv_shell_ambient_hero") { active ->
            val hero by rememberAppArtImage(
                hostId = active.hostId,
                appId = active.appId,
                variant = active.variant,
                expectedEtag = active.etag,
                maxWidthPx = DEFAULT_HERO_WIDTH_PX,
                maxHeightPx = DEFAULT_HERO_HEIGHT_PX,
            )
            val heroBitmap = hero
            if (heroBitmap != null) {
                Image(
                    bitmap = heroBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to colors.artScrim.copy(alpha = 0.55f),
                            0.45f to colors.artScrim.copy(alpha = 0.80f),
                            1.0f to colors.background,
                        ),
                    ),
        )
    }
}

/** Whether a `dish://` deep link opens a place or surface that exists on a TV (`D-97` amending `D-92`). */
internal fun isDeepLinkAllowedOnTv(deepLink: DishDeepLink): Boolean =
    when (deepLink) {
        DishDeepLink.Home,
        DishDeepLink.Controllers,
        is DishDeepLink.ControllerDetail,
        is DishDeepLink.BindingDetail,
        DishDeepLink.Connections,
        is DishDeepLink.PcDetail,
        DishDeepLink.Settings,
        DishDeepLink.Diagnostics,
        DishDeepLink.Scan,
        is DishDeepLink.CustomConnection,
        -> true
        DishDeepLink.Setup,
        is DishDeepLink.PairRelay,
        is DishDeepLink.PlayGamepad,
        is DishDeepLink.PlayTouchpad,
        is DishDeepLink.PlayMouse,
        DishDeepLink.Dim,
        -> false
    }
