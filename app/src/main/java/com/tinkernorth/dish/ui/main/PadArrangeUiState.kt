// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.MAX_SIZE_PERCENT
import com.tinkernorth.dish.core.model.MIN_SIZE_PERCENT
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadControl
import com.tinkernorth.dish.core.model.largerSize
import com.tinkernorth.dish.ui.common.GamepadLayout
import com.tinkernorth.dish.ui.common.PadFrame
import com.tinkernorth.dish.ui.common.boundsOf
import com.tinkernorth.dish.ui.common.computeGamepadLayout
import kotlin.math.roundToInt

data class PadArrangeUiState(
    val skin: GamepadSkin,
    val arrangement: PadArrangement,
    val selection: PadSelection? = null,
) {
    val subtitle: PadArrangeSubtitle
        get() =
            when {
                selection == null -> PadArrangeSubtitle.Pick(skin)
                selection.hidden -> PadArrangeSubtitle.Hidden(selection.control)
                else -> PadArrangeSubtitle.Sized(selection.control, selection.sizePercent)
            }

    val actions: PadArrangeActions
        get() =
            PadArrangeActions(
                shown = selection != null,
                canShrink = selection?.canShrink == true,
                canGrow = selection?.canGrow == true,
                showsAgain = selection?.hidden == true,
            )
}

// What the arranger's title bar says: the style and how to start, or the picked control.
sealed interface PadArrangeSubtitle {
    data class Pick(
        val skin: GamepadSkin,
    ) : PadArrangeSubtitle

    data class Sized(
        val control: PadControl,
        val sizePercent: Int,
    ) : PadArrangeSubtitle

    data class Hidden(
        val control: PadControl,
    ) : PadArrangeSubtitle
}

// The title bar's actions on the picked control.
data class PadArrangeActions(
    val shown: Boolean,
    val canShrink: Boolean,
    val canGrow: Boolean,
    val showsAgain: Boolean,
)

// The picked control as the arranger's title bar and actions speak of it: its size is the one drawn,
// next to the skin's own, which a pad too small for the size asked for holds below it.
data class PadSelection(
    val control: PadControl,
    val sizePercent: Int,
    val hidden: Boolean,
    val canGrow: Boolean,
    val canShrink: Boolean,
)

private const val PERCENT = 100f

// Less than a pixel of growth is none a person could see.
private const val VISIBLE_GROWTH_PX = 0.5f

// The arranger shows the trackpad of every skin that has one, so it can be placed too.
internal fun arrangedLayout(
    frame: PadFrame,
    skin: GamepadSkin,
    arrangement: PadArrangement,
): GamepadLayout = computeGamepadLayout(frame.width, frame.height, frame.density, frame.insets, skin, trackpad = true, arrangement)

internal fun padSelection(
    control: PadControl,
    skin: GamepadSkin,
    arrangement: PadArrangement,
    frame: PadFrame?,
): PadSelection {
    val placement = arrangement.placementOf(control)
    val sizePercent = frame?.let { drawnSizePercent(it, skin, arrangement, control) } ?: placement.sizePercent
    val canGrow = frame?.let { growsOnScreen(it, skin, arrangement, control) } ?: (placement.sizePercent < MAX_SIZE_PERCENT)
    return PadSelection(
        control = control,
        sizePercent = sizePercent,
        hidden = placement.hidden,
        canGrow = canGrow,
        canShrink = sizePercent > MIN_SIZE_PERCENT,
    )
}

private fun drawnSizePercent(
    frame: PadFrame,
    skin: GamepadSkin,
    arrangement: PadArrangement,
    control: PadControl,
): Int? {
    val skinsOwn = arrangedLayout(frame, skin, PadArrangement()).boundsOf(control) ?: return null
    val drawn = arrangedLayout(frame, skin, arrangement).boundsOf(control) ?: return null
    val hasASize = skinsOwn.width > 0f
    return if (hasASize) (drawn.width / skinsOwn.width * PERCENT).roundToInt() else null
}

private fun growsOnScreen(
    frame: PadFrame,
    skin: GamepadSkin,
    arrangement: PadArrangement,
    control: PadControl,
): Boolean {
    val asked = arrangement.placementOf(control).sizePercent
    val grown = arrangement.withSize(control, largerSize(asked))
    val drawnNow = arrangedLayout(frame, skin, arrangement).boundsOf(control)?.width ?: return false
    val drawnGrown = arrangedLayout(frame, skin, grown).boundsOf(control)?.width ?: return false
    return drawnGrown > drawnNow + VISIBLE_GROWTH_PX
}
