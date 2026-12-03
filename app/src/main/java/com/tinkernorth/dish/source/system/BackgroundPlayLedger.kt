// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.system

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.composer.StreamingLifecycle
import com.tinkernorth.dish.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

// Every value of ApplicationExitInfo.REASON_*. The platform constants arrive with API 30 and
// later; javac inlines either spelling, and a test holds each to its constant.
internal const val EXIT_UNKNOWN = 0
internal const val EXIT_SELF = 1
internal const val EXIT_SIGNALED = 2
internal const val EXIT_LOW_MEMORY = 3
internal const val EXIT_CRASH = 4
internal const val EXIT_CRASH_NATIVE = 5
internal const val EXIT_ANR = 6
internal const val EXIT_INITIALIZATION_FAILURE = 7
internal const val EXIT_PERMISSION_CHANGE = 8
internal const val EXIT_EXCESSIVE_RESOURCE_USAGE = 9
internal const val EXIT_USER_REQUESTED = 10
internal const val EXIT_USER_STOPPED = 11
internal const val EXIT_DEPENDENCY_DIED = 12
internal const val EXIT_OTHER = 13
internal const val EXIT_FREEZER = 14
internal const val EXIT_PACKAGE_STATE_CHANGE = 15
internal const val EXIT_PACKAGE_UPDATED = 16

// A death of this app's process, as Android recorded it.
internal data class ProcessExit(
    val reason: Int,
    val atMs: Long,
)

// How to tell a person that background play ended with the process, when it is worth telling:
// Android ended it in a way its settings for Dish usually decide, Android needed the memory, or
// nothing on record says why.
enum class StoppedInBackground { BY_ANDROID, FOR_MEMORY, CAUSE_UNKNOWN }

private val DISHS_OWN_FAILURES = setOf(EXIT_CRASH, EXIT_CRASH_NATIVE, EXIT_ANR, EXIT_SELF, EXIT_INITIALIZATION_FAILURE)
private val SOMEONES_CHOICE =
    setOf(EXIT_USER_REQUESTED, EXIT_USER_STOPPED, EXIT_PACKAGE_UPDATED, EXIT_PERMISSION_CHANGE, EXIT_PACKAGE_STATE_CHANGE)
private val ANDROIDS_DOING = setOf(EXIT_SIGNALED, EXIT_EXCESSIVE_RESOURCE_USAGE, EXIT_DEPENDENCY_DIED, EXIT_OTHER, EXIT_FREEZER)

internal val REASONS_DECIDED: Set<Int> = DISHS_OWN_FAILURES + SOMEONES_CHOICE + ANDROIDS_DOING + EXIT_LOW_MEMORY + EXIT_UNKNOWN

// The cause is the latest exit Android recorded since background play began. With no exit on
// record (before API 30, or none kept) the stop is told without a cause.
internal fun stoppedInBackgroundFor(
    cutShortAt: Long?,
    exits: List<ProcessExit>,
): StoppedInBackground? {
    if (cutShortAt == null) return null
    val cause = exits.filter { it.atMs >= cutShortAt }.maxByOrNull { it.atMs } ?: return StoppedInBackground.CAUSE_UNKNOWN
    return verdictOn(cause.reason)
}

// A crash is the crash report's to tell, and a person's own stop, a permission they changed or an
// update needs no telling. A process closed for memory is said as that, since no battery setting
// would have kept it. A reason Android does not know, or one a later Android adds, is told without
// a cause rather than pinned on Android.
private fun verdictOn(reason: Int): StoppedInBackground? =
    when (reason) {
        in DISHS_OWN_FAILURES, in SOMEONES_CHOICE -> null
        EXIT_LOW_MEMORY -> StoppedInBackground.FOR_MEMORY
        in ANDROIDS_DOING -> StoppedInBackground.BY_ANDROID
        else -> StoppedInBackground.CAUSE_UNKNOWN
    }

// A file that exists exactly while background play is under way and holds when it began. A
// process that dies leaves it behind, which is how the next launch knows play was cut short.
internal class BackgroundPlayMarker(
    directory: File,
) {
    private val file = File(directory, FILE_NAME)

    fun markPlaying(startedAtMs: Long) = file.writeText(startedAtMs.toString())

    fun markEnded() {
        file.delete()
    }

    // When the background play a dead process left under way began, and the marker is gone: null
    // for none, TIME_UNKNOWN for a marker whose time could not be read.
    fun takeCutShort(): Long? {
        if (!file.exists()) return null
        val startedAtMs = file.readText().trim().toLongOrNull() ?: TIME_UNKNOWN
        file.delete()
        return startedAtMs
    }

    companion object {
        const val FILE_NAME = "background-play"
        const val TIME_UNKNOWN = 0L
    }
}

/**
 * Notices a process that died while Dish was streaming in the background. Phone makers' battery
 * managers end background apps in ways no API predicts, so this cannot be known ahead of time,
 * only seen afterwards: the marker a dead process left, read against Android's own record of why
 * it exited. The marker lives in the no-backup directory, since it is this install's history and
 * nobody else's.
 */
@Singleton
class BackgroundPlayLedger
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val streaming: StreamingLifecycle,
        private val scope: CoroutineScope,
        @param:IoDispatcher private val io: CoroutineDispatcher,
    ) : AbstractStateSource<StoppedInBackground?>(null) {
        private var job: Job? = null

        // The marker is a file and the exit record a call into Android, so neither is read on
        // the thread that starts the app.
        fun install() {
            if (job != null) return
            job = scope.launch(io) { keep(BackgroundPlayMarker(context.noBackupFilesDir)) }
        }

        fun acknowledge() = setState(null)

        // One coroutine reads what the last process left and only then marks this one's play.
        private suspend fun keep(marker: BackgroundPlayMarker) {
            setState(stoppedInBackgroundFor(marker.takeCutShort(), recordedExits()))
            streaming.run
                .map { run -> run.isAway }
                .distinctUntilChanged()
                .collect { playingAway -> mark(marker, playingAway) }
        }

        private fun mark(
            marker: BackgroundPlayMarker,
            playingAway: Boolean,
        ) {
            if (playingAway) marker.markPlaying(System.currentTimeMillis()) else marker.markEnded()
        }

        private fun recordedExits(): List<ProcessExit> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) exitsOnRecord() else emptyList()

        @RequiresApi(Build.VERSION_CODES.R)
        private fun exitsOnRecord(): List<ProcessExit> {
            val activities = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            return activities.getHistoricalProcessExitReasons(null, ANY_PROCESS, EXITS_READ).map(::processExitOf)
        }

        @RequiresApi(Build.VERSION_CODES.R)
        private fun processExitOf(info: ApplicationExitInfo): ProcessExit = ProcessExit(info.reason, info.timestamp)

        private companion object {
            const val ANY_PROCESS = 0
            const val EXITS_READ = 4
        }
    }
