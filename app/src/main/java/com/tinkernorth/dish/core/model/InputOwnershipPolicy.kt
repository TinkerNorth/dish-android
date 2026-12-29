// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

/**
 * Coarse form factor governing Android input ownership (D-113):
 * phones, tablets, foldables, and Android handhelds share one touch-first shell where connected
 * gamepads forward exclusively to the PC, while Android TV / Google TV uses 10-foot remote focus.
 */
enum class AndroidFormFactor {
    PHONE_TABLET,
    TELEVISION,
}

/**
 * Flags forwarded to native `SlotTable::setPlayInterceptFlags`.
 */
data class PlayInterceptFlags(
    val active: Boolean,
    val desktopMode: Boolean,
    val overlayOpen: Boolean,
)

/**
 * Pure input-ownership policy for Android (D-113, LH-AND-03, LH-AND-14).
 */
data class InputOwnershipPolicy(
    val formFactor: AndroidFormFactor,
) {
    /** Gamepads NEVER navigate Android UI on phones, tablets, foldables, or handhelds (D-113). */
    val gamepadNavigatesUi: Boolean get() = false

    /** Only Android TV remotes (`!isGamepad`) drive 10-foot D-pad focus and Back navigation. */
    val tvRemoteNavigatesUi: Boolean get() = formFactor == AndroidFormFactor.TELEVISION

    /**
     * Suppresses `PLAY_INTERCEPT_ACTIVE` in Game Mode on non-TV devices so physical `Start`
     * reaches the PC with 0 ms latency (LH-AND-14). Desktop Mode and Android TV keep native chord
     * and virtual-mouse interception active.
     */
    fun nativePlayInterceptFlags(
        surfaceActive: Boolean,
        sessionMode: SessionMode,
        overlayOpen: Boolean,
    ): PlayInterceptFlags {
        val isDesktop = sessionMode == SessionMode.DESKTOP
        val active = surfaceActive && (formFactor == AndroidFormFactor.TELEVISION || isDesktop)
        return PlayInterceptFlags(
            active = active,
            desktopMode = surfaceActive && isDesktop,
            overlayOpen = overlayOpen,
        )
    }

    /** Guard separate Dialog / ModalBottomSheet windows so bound pads never leak to Compose UI. */
    val guardModalWindowsFromGamepad: Boolean get() = formFactor == AndroidFormFactor.PHONE_TABLET
}

fun inputOwnershipPolicyFor(isTelevision: Boolean): InputOwnershipPolicy =
    InputOwnershipPolicy(
        formFactor = if (isTelevision) AndroidFormFactor.TELEVISION else AndroidFormFactor.PHONE_TABLET,
    )
