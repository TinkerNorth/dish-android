// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.notification

import android.os.Build
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.Leave
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.source.system.DishPresence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LeaveAnnouncementTest {
    private fun leave(
        playingBefore: Set<String>,
        playingAfter: Set<String> = emptySet(),
        keepsStreaming: Boolean = false,
    ) = Leave(
        before = PlayState(DishPresence.ON_SCREEN, playing = playingBefore),
        after = PlayState(DishPresence.OFF_SCREEN, playing = playingAfter, waitingForTheWindow = playingBefore - playingAfter),
        keepsStreaming = keepsStreaming,
    )

    private val everyPadCarriesOn = leave(setOf(DIRECT_SLOT), setOf(DIRECT_SLOT), keepsStreaming = true)
    private val somePadsCarryOn = leave(setOf(DIRECT_SLOT, FRAMEWORK_SLOT), setOf(DIRECT_SLOT), keepsStreaming = true)
    private val everyPadPauses = leave(setOf(DIRECT_SLOT, FRAMEWORK_SLOT))

    @Test
    fun `leaving with nothing streaming says nothing`() {
        assertNull(leaveAnnouncementFor(leave(emptySet()), screenOn = true, sdkInt = ANDROID_17))
    }

    @Test
    fun `a screen that went dark is told nothing, since nobody is looking`() {
        assertNull(leaveAnnouncementFor(everyPadCarriesOn, screenOn = false, sdkInt = ANDROID_17))
        assertNull(leaveAnnouncementFor(everyPadPauses, screenOn = false, sdkInt = ANDROID_17))
    }

    @Test
    fun `pads that stop are said to have paused`() {
        assertEquals(LeaveAnnouncement.PAUSED, leaveAnnouncementFor(everyPadPauses, screenOn = true, sdkInt = ANDROID_17))
    }

    @Test
    fun `pads that all carry on are said to be streaming, and slower where Android drops the fast Wi-Fi`() {
        val announced = leaveAnnouncementFor(everyPadCarriesOn, screenOn = true, sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)

        assertEquals(LeaveAnnouncement.STILL_STREAMING_SLOWER, announced)
    }

    @Test
    fun `below Upside Down Cake the second Wi-Fi lock holds, so nothing is said about speed`() {
        val announced = leaveAnnouncementFor(everyPadCarriesOn, screenOn = true, sdkInt = Build.VERSION_CODES.TIRAMISU)

        assertEquals(LeaveAnnouncement.STILL_STREAMING, announced)
    }

    @Test
    fun `when only some pads carry on the ones that paused are named too`() {
        assertEquals(LeaveAnnouncement.SOME_PAUSED, leaveAnnouncementFor(somePadsCarryOn, screenOn = true, sdkInt = ANDROID_17))
    }

    @Test
    fun `every announcement has words of its own`() {
        assertEquals(
            LeaveAnnouncement.entries.size,
            LeaveAnnouncement.entries
                .map(::leaveAnnouncementTextFor)
                .toSet()
                .size,
        )
        assertEquals(R.string.leave_paused, leaveAnnouncementTextFor(LeaveAnnouncement.PAUSED))
    }

    @Test
    fun `a toast that showed needs no fallback`() {
        assertEquals(ToastFallback.NONE, toastFallbackFor(shown = true, sdkInt = ANDROID_17))
    }

    @Test
    fun `a toast that never showed falls back to a notification where Android says whether it showed`() {
        assertEquals(ToastFallback.NOTIFY, toastFallbackFor(shown = false, sdkInt = Build.VERSION_CODES.R))
    }

    @Test
    fun `before Android 11 a toast cannot be asked whether it showed, so nothing follows it`() {
        assertEquals(ToastFallback.NONE, toastFallbackFor(shown = false, sdkInt = Build.VERSION_CODES.Q))
    }

    private companion object {
        const val ANDROID_17 = 37
        const val DIRECT_SLOT = "-1000"
        const val FRAMEWORK_SLOT = "7"
    }
}
