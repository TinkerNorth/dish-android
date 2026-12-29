// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

const val HYBRID_OWNER_NONE = 0
const val HYBRID_OWNER_GAMEPAD = 1
const val HYBRID_OWNER_CANVAS = 2

/**
 * Zero-allocation per-`pointerId` touch ownership table for `PlayControlMode.HYBRID` (D-106).
 *
 * Allows simultaneous multi-touch left thumbstick / left bumper input on `GamepadTouchView` AND
 * right-side mouse aim / tap / scroll on `PlayMouseTouchCanvasView` in ANY finger landing order.
 */
class HybridTouchRouter {
    private val owners = IntArray(MAX_POINTER_SLOTS)
    var gamepadCount: Int = 0
        private set
    var canvasCount: Int = 0
        private set

    fun onPointerDown(
        pointerId: Int,
        hitGamepad: Boolean,
    ): Int {
        val nextOwner = if (hitGamepad) HYBRID_OWNER_GAMEPAD else HYBRID_OWNER_CANVAS
        if (pointerId !in 0 until MAX_POINTER_SLOTS) return nextOwner
        val prev = owners[pointerId]
        if (prev != HYBRID_OWNER_NONE) decrement(prev)
        owners[pointerId] = nextOwner
        increment(nextOwner)
        return nextOwner
    }

    fun ownerOf(pointerId: Int): Int = if (pointerId in 0 until MAX_POINTER_SLOTS) owners[pointerId] else HYBRID_OWNER_NONE

    fun onPointerUp(pointerId: Int): Int {
        if (pointerId !in 0 until MAX_POINTER_SLOTS) return HYBRID_OWNER_NONE
        val prev = owners[pointerId]
        if (prev != HYBRID_OWNER_NONE) {
            owners[pointerId] = HYBRID_OWNER_NONE
            decrement(prev)
        }
        return prev
    }

    fun hasGamepadPointers(): Boolean = gamepadCount > 0

    fun hasCanvasPointers(): Boolean = canvasCount > 0

    fun reset() {
        var i = 0
        while (i < MAX_POINTER_SLOTS) {
            owners[i] = HYBRID_OWNER_NONE
            i += 1
        }
        gamepadCount = 0
        canvasCount = 0
    }

    private fun increment(owner: Int) {
        if (owner == HYBRID_OWNER_GAMEPAD) {
            gamepadCount += 1
        } else if (owner == HYBRID_OWNER_CANVAS) {
            canvasCount += 1
        }
    }

    private fun decrement(owner: Int) {
        if (owner == HYBRID_OWNER_GAMEPAD && gamepadCount > 0) {
            gamepadCount -= 1
        } else if (owner == HYBRID_OWNER_CANVAS && canvasCount > 0) {
            canvasCount -= 1
        }
    }

    private companion object {
        const val MAX_POINTER_SLOTS = 64
    }
}
