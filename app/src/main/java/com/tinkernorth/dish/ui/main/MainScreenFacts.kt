// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.AwayNumbers
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.source.system.StoppedInBackground

// The one line under the connections heading. Unstable links are still streaming, so they
// count as online here just as on the connections screen; the plural selects on the total.
internal sealed interface ConnectionsSummary {
    data object TapToManage : ConnectionsSummary

    data class Remembered(
        val totalCount: Int,
    ) : ConnectionsSummary

    data class ConnectedOf(
        val liveCount: Int,
        val totalCount: Int,
    ) : ConnectionsSummary
}

internal fun connectionsSummary(connections: List<ConnectionSummary>): ConnectionsSummary {
    val liveCount = connections.count { it.live.isLiveLink() }
    val totalCount = connections.size
    return when {
        totalCount == 0 -> ConnectionsSummary.TapToManage
        liveCount == 0 -> ConnectionsSummary.Remembered(totalCount)
        else -> ConnectionsSummary.ConnectedOf(liveCount, totalCount)
    }
}

internal enum class DashboardRedirect { NATIVE_UNAVAILABLE, SETUP }

// Where the dashboard hands off instead of drawing itself; null means it stays. A failed
// native load outranks the welcome gate, since GameActivity loads native code on touch and
// the fallback has to be chosen before the JNI surface is hit. On a TV there is no Setup
// flow, so Dish opens straight on Home (D-92).
internal fun dashboardRedirect(
    nativeLoadFailed: Boolean,
    welcomeCompleted: Boolean,
): DashboardRedirect? = dashboardRedirect(nativeLoadFailed, welcomeCompleted, isTelevision = false)

internal fun dashboardRedirect(
    nativeLoadFailed: Boolean,
    welcomeCompleted: Boolean,
    isTelevision: Boolean,
): DashboardRedirect? =
    when {
        nativeLoadFailed -> DashboardRedirect.NATIVE_UNAVAILABLE
        !isTelevision && !welcomeCompleted -> DashboardRedirect.SETUP
        else -> null
    }

// One line of what the main screen says of a trip away, under how long it lasted.
internal sealed interface AwayLine {
    data class Checks(
        val answered: Long,
        val sent: Long,
    ) : AwayLine

    data class Drops(
        val count: Int,
    ) : AwayLine
}

// Only what was counted is said: a host with no checks of Dish's own is not said to have answered
// none, and a connection that was not seen to drop is not said to have held.
internal fun awayLinesFor(numbers: AwayNumbers): List<AwayLine> {
    val checks = AwayLine.Checks(numbers.checksAnswered, numbers.checksSent).takeIf { numbers.checksSent > 0 }
    val drops = AwayLine.Drops(numbers.drops).takeIf { numbers.drops > 0 }
    return listOfNotNull(checks, drops)
}

// What the main screen says after a process that died while Dish was streaming in the background.
@StringRes
internal fun stoppedInBackgroundBodyFor(stopped: StoppedInBackground): Int =
    when (stopped) {
        StoppedInBackground.BY_ANDROID -> R.string.stopped_in_background_body_android
        StoppedInBackground.FOR_MEMORY -> R.string.stopped_in_background_body_memory
        StoppedInBackground.CAUSE_UNKNOWN -> R.string.stopped_in_background_body_unknown
    }

// The way to Dish's page in Android's settings is offered only where a setting there is the usual
// cause: nothing on that page would have kept a process Android closed for memory.
internal fun offersAppSettingsFor(stopped: StoppedInBackground): Boolean = stopped == StoppedInBackground.BY_ANDROID
