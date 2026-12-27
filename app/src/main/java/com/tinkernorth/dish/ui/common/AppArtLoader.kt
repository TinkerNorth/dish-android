// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.tinkernorth.dish.core.net.ScreenRoute
import com.tinkernorth.dish.repository.AppArtRepository
import com.tinkernorth.dish.repository.DEFAULT_COVER_HEIGHT_PX
import com.tinkernorth.dish.repository.DEFAULT_COVER_WIDTH_PX

/**
 * Stable Compose bridge over [AppArtRepository] keeping all artwork caching, ETag validation, and
 * BitmapFactory downsampling off the UI thread with zero Compose dependencies in `repository/`.
 */
@Stable
class AppArtLoader(
    private val repository: AppArtRepository,
) {
    fun peekImage(
        hostId: String,
        appId: String,
        variant: String = ScreenRoute.ART_VARIANT_COVER,
        expectedEtag: String? = null,
        maxWidthPx: Int = DEFAULT_COVER_WIDTH_PX,
        maxHeightPx: Int = DEFAULT_COVER_HEIGHT_PX,
    ): ImageBitmap? =
        repository
            .peekBitmap(hostId, appId, variant, expectedEtag, maxWidthPx, maxHeightPx)
            ?.asImageBitmap()

    suspend fun loadImage(
        hostId: String,
        appId: String,
        variant: String = ScreenRoute.ART_VARIANT_COVER,
        expectedEtag: String? = null,
        maxWidthPx: Int = DEFAULT_COVER_WIDTH_PX,
        maxHeightPx: Int = DEFAULT_COVER_HEIGHT_PX,
    ): ImageBitmap? =
        repository
            .loadBitmap(hostId, appId, variant, expectedEtag, maxWidthPx, maxHeightPx)
            ?.asImageBitmap()
}

val LocalAppArtLoader = compositionLocalOf<AppArtLoader?> { null }

@Composable
fun rememberAppArtImage(
    hostId: String?,
    appId: String?,
    variant: String = ScreenRoute.ART_VARIANT_COVER,
    expectedEtag: String? = null,
    enabled: Boolean = true,
    maxWidthPx: Int = DEFAULT_COVER_WIDTH_PX,
    maxHeightPx: Int = DEFAULT_COVER_HEIGHT_PX,
): State<ImageBitmap?> {
    val activeLoader = if (enabled) LocalAppArtLoader.current else null
    val cleanHostId = hostId?.takeIf(String::isNotBlank)
    val cleanAppId = appId?.takeIf(String::isNotBlank)
    val initial =
        if (activeLoader != null && cleanHostId != null && cleanAppId != null) {
            activeLoader.peekImage(cleanHostId, cleanAppId, variant, expectedEtag, maxWidthPx, maxHeightPx)
        } else {
            null
        }
    return produceState(initialValue = initial, activeLoader, cleanHostId, cleanAppId, variant, expectedEtag, maxWidthPx, maxHeightPx) {
        if (activeLoader == null || cleanHostId == null || cleanAppId == null) {
            value = null
            return@produceState
        }
        val loaded = activeLoader.loadImage(cleanHostId, cleanAppId, variant, expectedEtag, maxWidthPx, maxHeightPx)
        if (loaded != null) value = loaded
    }
}
