// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishFallbackPalette
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import java.text.BreakIterator
import java.util.Locale

private const val FNV1A_64_OFFSET_BASIS: ULong = 0xCBF29CE484222325UL
private const val FNV1A_64_PRIME: ULong = 0x00000100000001B3UL
private const val ASCII_UPPER_A = 0x41
private const val ASCII_UPPER_Z = 0x5A
private const val ASCII_LOWER_BIT = 0x20
private const val FALLBACK_PALETTE_MASK: ULong = 7UL
private const val PORTRAIT_ASPECT_THRESHOLD = 0.95f
private const val AMBIENT_BLUR_ALPHA = 0.38f
private const val WATERMARK_ALPHA = 0.10f
private val AMBIENT_BLUR_RADIUS = 16.dp
private val FALLBACK_WATERMARK_SIZE = 64.dp
private val FALLBACK_EMBLEM_SIZE = 56.dp

/**
 * Canonical 64-bit unsigned FNV-1a hash over UTF-8 bytes with locale-independent ASCII-only
 * uppercase folding (`0x41..0x5A |= 0x20`). Identical across all Dish clients and `dish-design`.
 */
fun fnv1a64AppId(appId: String): ULong {
    var hash = FNV1A_64_OFFSET_BASIS
    val bytes = appId.encodeToByteArray()
    for (raw in bytes) {
        val b = raw.toInt() and 0xFF
        val folded = if (b in ASCII_UPPER_A..ASCII_UPPER_Z) (b or ASCII_LOWER_BIT) else b
        hash = (hash xor folded.toULong()) * FNV1A_64_PRIME
    }
    return hash
}

/** Deterministic bucket index in `0..7` into [DishFallbackPalette.stops]. */
fun fallbackPaletteIndex(appId: String): Int = (fnv1a64AppId(appId) and FALLBACK_PALETTE_MASK).toInt()

/**
 * 1-2 character monogram for art-less titles (`"The Witcher 3"` -> `"W3"`, `"Half-Life 2"` -> `"H2"`,
 * `"Cyberpunk"` -> `"CY"`), the same on every Dish client and in every language.
 */
fun fallbackMonogramFor(title: String): String {
    val words = wordsOf(title)
    val startsWithAnArticle = words.size > 1 && words.first().lowercase(Locale.ROOT) in IGNORED_ARTICLES
    val named = words.drop(if (startsWithAnArticle) 1 else 0).map { it.uppercase(Locale.ROOT) }
    return when (named.size) {
        0 -> "?"
        1 -> firstGraphemes(named[0], 2)
        else -> firstGraphemes(named[0], 1) + firstGraphemes(named[1], 1)
    }
}

// Not a Regex: its \s is ASCII alone on the JVM of the unit tests and all of Unicode on Android.
private fun wordsOf(title: String): List<String> =
    generateSequence(title.trimStart()) { rest -> rest.dropWhile { !it.isWhitespace() }.trimStart() }
        .takeWhile(String::isNotEmpty)
        .map { rest -> rest.takeWhile { !it.isWhitespace() } }
        .toList()

private fun firstGraphemes(
    word: String,
    count: Int,
): String {
    val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT)
    boundaries.setText(word)
    val end = boundaries.next(count)
    return if (end == BreakIterator.DONE) word else word.substring(0, end)
}

/**
 * Deterministic dark-cinema fallback art tile (D-104 / D-108):
 * 135-degree gradient from [DishFallbackPalette.stops], 10% watermark glyph, and centered
 * launcher icon or 1-2 character bold monogram.
 */
@Composable
fun DishArtFallbackCard(
    appId: String,
    title: String,
    @DrawableRes iconRes: Int,
    isLauncher: Boolean,
    isRunning: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val stop = remember(appId) { DishFallbackPalette.stops[fallbackPaletteIndex(appId)] }
    val monogram = remember(title) { fallbackMonogramFor(title) }
    val gradient =
        remember(stop) {
            Brush.linearGradient(
                colors = listOf(stop.start, stop.end),
                start = Offset.Zero,
                end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
            )
        }
    Box(modifier = modifier.fillMaxSize().background(gradient)) {
        DishIcon(
            iconRes = iconRes,
            tint = colors.artOnScrim.copy(alpha = WATERMARK_ALPHA),
            size = FALLBACK_WATERMARK_SIZE,
            modifier = Modifier.align(Alignment.TopEnd).padding(DishSpace.s4),
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize().padding(bottom = DishSpace.s12),
        ) {
            if (isLauncher) {
                DishIcon(
                    iconRes = iconRes,
                    tint = if (isRunning) colors.primary else colors.artOnScrim,
                    size = DishSize.glyphLg,
                )
            } else {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier
                            .size(FALLBACK_EMBLEM_SIZE)
                            .clip(DishShape.card)
                            .background(colors.artScrim.copy(alpha = 0.45f)),
                ) {
                    DishText(
                        text = monogram,
                        style = DishType.numeric,
                        color = if (isRunning) colors.primary else colors.artOnScrim,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Aspect-aware artwork layer (RC-7):
 * - When a portrait cover (`width / height < 0.95`) renders inside a wide `16:9` container,
 *   draws a darkened blurred ambient backdrop behind a centered `ContentScale.Fit` full poster so
 *   portrait box art is never decapitated on landscape TV tiles or launcher cards.
 * - Otherwise draws edge-to-edge `ContentScale.Crop` with bottom/top legibility scrims.
 */
@Composable
fun BoxScope.DishAspectFramedArt(
    art: DishArtBitmap,
    containerIsWide: Boolean,
    scrimColor: Color,
    topScrimColor: Color = Color.Transparent,
    stopMidpoint: Float? = null,
) {
    val imageAspect =
        if (art.bitmap.height > 0) {
            art.bitmap.width.toFloat() / art.bitmap.height.toFloat()
        } else {
            1f
        }
    val needsAmbientLetterbox = containerIsWide && imageAspect < PORTRAIT_ASPECT_THRESHOLD
    if (needsAmbientLetterbox) {
        val blurModifier =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Modifier.matchParentSize().alpha(AMBIENT_BLUR_ALPHA).blur(AMBIENT_BLUR_RADIUS)
            } else {
                Modifier.matchParentSize().alpha(AMBIENT_BLUR_ALPHA)
            }
        Image(
            bitmap = art.bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = blurModifier,
        )
        Box(modifier = Modifier.matchParentSize().background(scrimColor.copy(alpha = 0.55f)))
        Image(
            bitmap = art.bitmap,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.matchParentSize(),
        )
    } else {
        Image(
            bitmap = art.bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize(),
        )
    }
    val gradient =
        if (stopMidpoint != null) {
            Brush.verticalGradient(
                0.0f to topScrimColor,
                stopMidpoint to Color.Transparent,
                1.0f to scrimColor,
            )
        } else {
            Brush.verticalGradient(colors = listOf(topScrimColor, scrimColor))
        }
    Box(modifier = Modifier.matchParentSize().background(gradient))
}

private val IGNORED_ARTICLES = setOf("the", "a", "an")
