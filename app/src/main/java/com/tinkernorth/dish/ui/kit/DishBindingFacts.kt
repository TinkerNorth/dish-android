// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun BindingTypeAndSlot(ui: DishBindingCardUi) {
    val colors = DishTheme.colors
    val typeColor = if (ui.paused) colors.muted else ui.emulateAs.tone.foreground()
    val slotColor = if (ui.paused) colors.muted else ui.slot.tone.foreground()
    val spacing = DishSpace.s4
    Layout(
        modifier = Modifier.fillMaxWidth().padding(top = DishSpace.s4),
        content = {
            Row(horizontalArrangement = Arrangement.spacedBy(spacing), verticalAlignment = Alignment.CenterVertically) {
                DishText(
                    text = ui.emulateAs.label,
                    style = DishType.caption,
                    color = colors.muted,
                    modifier = Modifier.width(CARD_FACT_LABEL_WIDTH),
                )
                DishText(
                    text = ui.emulateAs.value,
                    style = DishType.detailTabular,
                    color = typeColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DishText(text = "${ui.slot.label} ${ui.slot.value}", style = DishType.detailTabular, color = slotColor)
        },
    ) { children, constraints ->
        val free = constraints.copy(minWidth = 0, minHeight = 0)
        val slot = children.last().measure(free)
        val gap = spacing.roundToPx()
        val typeWidth = constraints.maxWidth - slot.width - gap
        val stack = typeWidth < (CARD_FACT_LABEL_WIDTH + DishSpace.s24).roundToPx() + gap
        val type = children.first().measure(if (stack) free else free.copy(maxWidth = typeWidth))
        val height = if (stack) type.height + gap + slot.height else maxOf(type.height, slot.height)
        layout(constraints.maxWidth, height) {
            type.placeRelative(0, if (stack) 0 else (height - type.height) / 2)
            val x = if (stack) 0 else constraints.maxWidth - slot.width
            slot.placeRelative(x, if (stack) type.height + gap else (height - slot.height) / 2)
        }
    }
}

@Composable
internal fun BindingDirectionRow(direction: DishDirectionUi) {
    val colors = DishTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = DishSpace.rowGap)
                .clearAndSetSemantics { contentDescription = direction.description },
    ) {
        DishText(
            text = direction.label,
            style = DishType.caption,
            color = colors.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(min = CARD_FACT_LABEL_WIDTH),
        )
        if (direction.glyphs.isEmpty()) {
            DishText(text = "–", style = DishType.detail, color = colors.muted)
        } else {
            BindingGlyphLine(direction.glyphs, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun BindingGlyphLine(
    glyphs: DishList<DishCapabilityGlyphUi>,
    modifier: Modifier,
) {
    val colors = DishTheme.colors
    Layout(
        content = {
            glyphs.forEach { glyph ->
                DishIcon(iconRes = glyph.iconRes, tint = colors.onSurface, size = CAPABILITY_GLYPH_SIZE)
            }
            DishText(text = "…", style = DishType.caption, color = colors.muted, maxLines = 1)
        },
        modifier = modifier,
    ) { children, constraints ->
        val free = constraints.copy(minWidth = 0)
        val ellipsis = children.last().measure(free)
        val size = CAPABILITY_GLYPH_SIZE.roundToPx()
        val gap = DishSpace.s3.roundToPx()
        val count = visibleBindingGlyphs(glyphs.size, constraints.maxWidth, size, gap, ellipsis.width)
        val icons = children.take(count).map { it.measure(free) }
        val height = maxOf(size, ellipsis.height)
        layout(constraints.maxWidth, height) {
            icons.forEachIndexed { index, icon ->
                icon.placeRelative(index * (size + gap), (height - icon.height) / 2)
            }
            if (count < glyphs.size) ellipsis.placeRelative(count * (size + gap), (height - ellipsis.height) / 2)
        }
    }
}

internal fun visibleBindingGlyphs(
    count: Int,
    width: Int,
    size: Int,
    gap: Int,
    ellipsis: Int,
): Int {
    val stride = size + gap
    if (count * stride - gap <= width) return count
    return (width - ellipsis).coerceAtLeast(0) / stride
}
