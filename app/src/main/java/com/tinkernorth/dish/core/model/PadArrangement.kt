// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

const val DEFAULT_SIZE_PERCENT = 100
const val MIN_SIZE_PERCENT = 50
const val MAX_SIZE_PERCENT = 200
const val SIZE_STEP_PERCENT = 10
const val UPRIGHT_MAX_WIDTH_DP = 560f

private const val NEAR_EDGE = 0f
private const val FAR_EDGE = 1f

// Orientation bucket used to keep upright/narrow custom arrangements separate from landscape ones.
enum class PadOrientation {
    LANDSCAPE,
    UPRIGHT,
}

data class PadArrangementKey(
    val skin: GamepadSkin,
    val orientation: PadOrientation = PadOrientation.LANDSCAPE,
)

fun padOrientationFor(
    widthPx: Int,
    heightPx: Int,
    density: Float,
): PadOrientation {
    val narrowWidth = density > 0f && widthPx / density < UPRIGHT_MAX_WIDTH_DP
    return if (widthPx < heightPx || narrowWidth) PadOrientation.UPRIGHT else PadOrientation.LANDSCAPE
}

// Every control the on-screen pad draws, each placed, sized and shown on its own.
enum class PadControl {
    LEFT_STICK,
    RIGHT_STICK,
    L3,
    R3,
    DPAD,
    FACE_BUTTONS,
    LB,
    RB,
    LT,
    RT,
    SELECT,
    START,
    HOME,
    TRACKPAD,
    MIC_MUTE,
}

// A point on the pad as shares of its safe area: (0, 0) is its top left, (1, 1) its bottom right.
data class PadPoint(
    val x: Float,
    val y: Float,
)

// What a person changed about one control. A control never moved keeps the skin's own centre.
data class ControlPlacement(
    val centre: PadPoint? = null,
    val sizePercent: Int = DEFAULT_SIZE_PERCENT,
    val hidden: Boolean = false,
)

// How a person arranged the on-screen pad for one skin.
data class PadArrangement(
    val placements: Map<PadControl, ControlPlacement> = emptyMap(),
) {
    val hidden: Set<PadControl> get() = placements.filterValues(ControlPlacement::hidden).keys

    fun placementOf(control: PadControl): ControlPlacement = placements[control] ?: ControlPlacement()

    // A centre that is no point at all (NaN or infinite) is refused, so nothing can lose a control.
    fun withCentre(
        control: PadControl,
        centre: PadPoint,
    ): PadArrangement {
        val isAPoint = centre.x.isFinite() && centre.y.isFinite()
        if (!isAPoint) return this
        val x = centre.x.coerceIn(NEAR_EDGE, FAR_EDGE)
        val y = centre.y.coerceIn(NEAR_EDGE, FAR_EDGE)
        return placing(control, placementOf(control).copy(centre = PadPoint(x, y)))
    }

    fun withSize(
        control: PadControl,
        percent: Int,
    ): PadArrangement {
        val held = percent.coerceIn(MIN_SIZE_PERCENT, MAX_SIZE_PERCENT)
        return placing(control, placementOf(control).copy(sizePercent = held))
    }

    fun withHidden(
        control: PadControl,
        hidden: Boolean,
    ): PadArrangement = placing(control, placementOf(control).copy(hidden = hidden))

    private fun placing(
        control: PadControl,
        placement: ControlPlacement,
    ): PadArrangement {
        val isTheSkinsOwn = placement == ControlPlacement()
        val kept = if (isTheSkinsOwn) placements - control else placements + (control to placement)
        return copy(placements = kept)
    }
}

fun largerSize(percent: Int): Int {
    val nextStep = (percent / SIZE_STEP_PERCENT + 1) * SIZE_STEP_PERCENT
    return nextStep.coerceAtMost(MAX_SIZE_PERCENT)
}

fun smallerSize(percent: Int): Int {
    val stepsBelow = percent / SIZE_STEP_PERCENT
    val isOnAStep = percent % SIZE_STEP_PERCENT == 0
    val previousStep = if (isOnAStep) stepsBelow - 1 else stepsBelow
    return (previousStep * SIZE_STEP_PERCENT).coerceAtLeast(MIN_SIZE_PERCENT)
}
