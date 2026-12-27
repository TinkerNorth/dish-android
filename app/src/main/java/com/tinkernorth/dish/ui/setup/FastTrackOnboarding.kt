// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.setup

/**
 * D-102 PC-First Fast-Track Onboarding planner (`<= 2 taps` from Welcome to playing):
 * 1. Welcome -> `Find my PC` (starts unified mDNS/broadcast scan across Satellite, Sunshine/Apollo, Punktfunk).
 * 2. Pick PC & pair (or enter address).
 * 3. Smart completion branch:
 *    - Screen streaming ready + physical controller detected -> `Bind <Pad> and start playing`
 *    - Screen streaming ready, no physical pad -> `Start playing` (touch/on-screen or pair later)
 *    - Controller-only host + physical pad -> `Bind <Pad> and finish`
 *    - Otherwise -> `Add a controller`
 */
enum class FastTrackCompletionAction {
    BIND_PAD_AND_START_PLAYING,
    START_PLAYING,
    BIND_PAD_AND_FINISH,
    ADD_A_CONTROLLER,
}

data class FastTrackPlan(
    val primaryAction: FastTrackCompletionAction,
    val detectedPadName: String? = null,
    val estimatedTapsToPlay: Int,
)

fun resolveFastTrackPlan(
    pcSupportsPlay: Boolean,
    detectedPadName: String?,
): FastTrackPlan =
    when {
        pcSupportsPlay && !detectedPadName.isNullOrBlank() ->
            FastTrackPlan(
                primaryAction = FastTrackCompletionAction.BIND_PAD_AND_START_PLAYING,
                detectedPadName = detectedPadName,
                estimatedTapsToPlay = 2,
            )
        pcSupportsPlay ->
            FastTrackPlan(
                primaryAction = FastTrackCompletionAction.START_PLAYING,
                detectedPadName = null,
                estimatedTapsToPlay = 2,
            )
        !detectedPadName.isNullOrBlank() ->
            FastTrackPlan(
                primaryAction = FastTrackCompletionAction.BIND_PAD_AND_FINISH,
                detectedPadName = detectedPadName,
                estimatedTapsToPlay = 2,
            )
        else ->
            FastTrackPlan(
                primaryAction = FastTrackCompletionAction.ADD_A_CONTROLLER,
                detectedPadName = null,
                estimatedTapsToPlay = 3,
            )
    }
