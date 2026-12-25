// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SCREEN

// What one session's PUT asked of the PC and what the PC said. A denial is settled: nothing in Dish
// asks again for the same session, and the PC's own switch reaches it through the reconcile read.
data class ScreenGrant(
    val asked: Boolean = false,
    val granted: Boolean = false,
    // disabledByHost, notSupported or backendUnavailable, while asked and not granted.
    val denyReason: String? = null,
) {
    companion object {
        val NotAsked = ScreenGrant()

        const val DENY_DISABLED_BY_HOST = "disabledByHost"
        const val DENY_NOT_SUPPORTED = "notSupported"
        const val DENY_BACKEND_UNAVAILABLE = "backendUnavailable"
    }
}

// Asked only of a PC that said it can (an unread PC has not), and only by a session at the version
// that carries it.
internal fun asksForTheScreen(
    features: HostFeatureSet?,
    protocolVersion: Int,
): Boolean {
    val hostCan = features?.screen == true
    return hostCan && protocolVersion >= DISH_PROTOCOL_SCREEN
}

// A PC that answers nothing about a grant it was asked for has not given it.
internal fun screenGrantOf(
    asked: Boolean,
    answer: HostFeatureGrantDto?,
): ScreenGrant {
    if (!asked) return ScreenGrant.NotAsked
    val isGranted = answer?.granted == true
    return ScreenGrant(asked = true, granted = isGranted, denyReason = if (isGranted) null else answer?.reason)
}
