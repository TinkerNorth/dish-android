// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.web

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.qr.QrCodeMatrix
import com.tinkernorth.dish.core.qr.displayWebAddress
import com.tinkernorth.dish.core.qr.encodeQrCode
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.theme.DishDarkColors
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.floor

/**
 * TV web address screen (D-92): renders a scannable QR code on a white plate with a 4-module
 * quiet zone alongside the scheme-stripped address in 20/28 sp monospace, without ever launching a
 * browser on the television.
 */
@Composable
fun WebAddressScreen(
    title: String,
    url: String,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val scrollState = rememberScrollState()
    val coroutineScope = rememberCoroutineScope()
    val titleFocusRequester = remember { FocusRequester() }
    val scrollStepPx = with(LocalDensity.current) { TV_SCROLL_STEP.toPx() }
    val qrMatrix = remember(url) { runCatching { encodeQrCode(url) }.getOrNull() }
    val displayUrl = remember(url) { displayWebAddress(url) }
    val formattedUrl = remember(displayUrl) { wrappableWebAddress(displayUrl) }
    val isWide = currentDishWindowMetrics().width >= WIDE_LAYOUT_MIN_WIDTH

    LaunchedEffect(titleFocusRequester) {
        titleFocusRequester.requestFocus()
    }

    val scrollHandler =
        remember(scrollState, coroutineScope, scrollStepPx) {
            WebAddressScrollKeyHandler(scrollState, coroutineScope, scrollStepPx)
        }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(colors.background)
                .onPreviewKeyEvent(scrollHandler::handle)
                .padding(horizontal = TV_SAFE_HORIZONTAL, vertical = TV_SAFE_VERTICAL),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(TITLE_TO_BODY_GAP),
        ) {
            DishText(
                text = title,
                style = DishType.display,
                color = colors.onSurface,
                modifier =
                    Modifier
                        .focusRequester(titleFocusRequester)
                        .focusable()
                        .semantics { heading() },
            )
            WebAddressBody(
                isWide = isWide,
                qrMatrix = qrMatrix,
                displayUrl = displayUrl,
                formattedUrl = formattedUrl,
            )
        }
    }
}

@Composable
private fun WebAddressBody(
    isWide: Boolean,
    qrMatrix: QrCodeMatrix?,
    displayUrl: String,
    formattedUrl: String,
) {
    if (isWide) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(QR_TO_TEXT_GAP),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (qrMatrix != null) {
                WebAddressQrPlate(matrix = qrMatrix)
            }
            WebAddressDetails(
                displayUrl = displayUrl,
                formattedUrl = formattedUrl,
                modifier = Modifier.weight(1f),
            )
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(QR_TO_TEXT_GAP),
        ) {
            if (qrMatrix != null) {
                WebAddressQrPlate(matrix = qrMatrix)
            }
            WebAddressDetails(
                displayUrl = displayUrl,
                formattedUrl = formattedUrl,
            )
        }
    }
}

@Composable
private fun WebAddressQrPlate(
    matrix: QrCodeMatrix,
    modifier: Modifier = Modifier,
) {
    val qrDescription = stringResource(id = R.string.dish_qr_code_of_the_address)
    Box(
        modifier =
            modifier
                .size(QR_PLATE_SIZE)
                .clip(RoundedCornerShape(QR_PLATE_RADIUS))
                .background(Color.White)
                .semantics { contentDescription = qrDescription },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val totalModules = matrix.size + QUIET_ZONE_MODULES * 2
            val modulePx = floor(minOf(size.width, size.height) / totalModules).coerceAtLeast(1f)
            val drawnSide = modulePx * totalModules
            val originX = floor((size.width - drawnSide) / 2f)
            val originY = floor((size.height - drawnSide) / 2f)
            val cellSize = Size(modulePx, modulePx)
            for (y in 0 until matrix.size) {
                for (x in 0 until matrix.size) {
                    if (matrix.isDark(x, y)) {
                        drawRect(
                            color = QR_DARK_MODULE_COLOR,
                            topLeft =
                                Offset(
                                    x = originX + (x + QUIET_ZONE_MODULES) * modulePx,
                                    y = originY + (y + QUIET_ZONE_MODULES) * modulePx,
                                ),
                            size = cellSize,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WebAddressDetails(
    displayUrl: String,
    formattedUrl: String,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val monoUrlStyle =
        remember {
            DishType.mono.copy(
                fontSize = URL_FONT_SIZE,
                lineHeight = URL_LINE_HEIGHT,
            )
        }
    Column(modifier = modifier) {
        DishText(
            text = stringResource(id = R.string.dish_scan_this_code_or_open_the_address_on_another_device),
            style = DishType.body,
            color = colors.onSurface,
        )
        Spacer(modifier = Modifier.height(LINE_TO_URL_GAP))
        DishText(
            text = formattedUrl,
            style = monoUrlStyle,
            color = colors.onSurface,
            modifier = Modifier.semantics { contentDescription = displayUrl },
        )
    }
}

private class WebAddressScrollKeyHandler(
    private val scrollState: ScrollState,
    private val scope: CoroutineScope,
    private val stepPx: Float,
) {
    fun handle(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        val delta =
            when (event.key) {
                Key.DirectionDown -> stepPx
                Key.DirectionUp -> -stepPx
                else -> return false
            }
        val target = (scrollState.value + delta).toInt().coerceIn(0, scrollState.maxValue)
        if (target == scrollState.value) return false
        scope.launch { scrollState.animateScrollTo(target) }
        return true
    }
}

/** Inserts zero-width break opportunities after path/host separators so URLs wrap between parts. */
internal fun wrappableWebAddress(address: String): String =
    buildString(address.length + EXTRA_WRAP_CAPACITY) {
        for (i in address.indices) {
            val ch = address[i]
            append(ch)
            if (ch in URL_BREAK_CHARS && i < address.lastIndex) {
                append('\u200B')
            }
        }
    }

private val TV_SAFE_HORIZONTAL = 48.dp
private val TV_SAFE_VERTICAL = 27.dp
private val TITLE_TO_BODY_GAP = 32.dp
private val QR_TO_TEXT_GAP = 36.dp
private val LINE_TO_URL_GAP = 16.dp
private val QR_PLATE_SIZE = 240.dp
private val QR_PLATE_RADIUS = 12.dp
private val WIDE_LAYOUT_MIN_WIDTH = 600.dp
private val TV_SCROLL_STEP = 96.dp
private val URL_FONT_SIZE = 20.sp
private val URL_LINE_HEIGHT = 28.sp
private const val QUIET_ZONE_MODULES = 4
private const val EXTRA_WRAP_CAPACITY = 16
private val QR_DARK_MODULE_COLOR = DishDarkColors.background
private val URL_BREAK_CHARS = setOf('/', '.', '-', '?', '&', '_')
