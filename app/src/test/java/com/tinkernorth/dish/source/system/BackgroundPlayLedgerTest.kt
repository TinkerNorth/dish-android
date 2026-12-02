// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.system

import android.app.ApplicationExitInfo
import android.content.Context
import androidx.lifecycle.LifecycleRegistry
import com.tinkernorth.dish.composer.LifecycleRegistryFactory
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PlayComposerHarness
import com.tinkernorth.dish.composer.StreamingLifecycle
import com.tinkernorth.dish.composer.satelliteLink
import com.tinkernorth.dish.source.store.LeaveBehavior
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BackgroundPlayLedgerTest {
    @get:Rule val folder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val play =
        PlayComposerHarness(
            scope.backgroundScope,
            bindings = mapOf(DIRECT_SLOT to PC),
            connections = listOf(satelliteLink(PC, LinkState.Connected)),
            padIds = setOf(DIRECT_PAD),
        )
    private val streaming =
        StreamingLifecycle(play.composer, scope.backgroundScope, dispatcher, LifecycleRegistryFactory(LifecycleRegistry::createUnsafe))

    private fun marker() = BackgroundPlayMarker(folder.root)

    private fun markerFile() = File(folder.root, BackgroundPlayMarker.FILE_NAME)

    private fun ledger(): BackgroundPlayLedger {
        val context = mockk<Context> { every { noBackupFilesDir } returns folder.root }
        return BackgroundPlayLedger(context, streaming, scope.backgroundScope, dispatcher)
    }

    private fun settle() = scope.testScheduler.runCurrent()

    private fun playAwayInTheBackground() {
        streaming.install()
        play.choose(LeaveBehavior.BACKGROUND)
        play.comeOnScreen()
        settle()
        play.leaveTheScreen()
        settle()
    }

    @Test
    fun `installing reads nothing on the thread that asks`() {
        marker().markPlaying(STARTED_AT)
        val ledger = ledger()

        ledger.install()

        assertNull(ledger.state.value)
        assertTrue(markerFile().exists())
    }

    @Test
    fun `a marker the last process left is told, and taken, once the ledger has read it`() {
        marker().markPlaying(STARTED_AT)
        val ledger = ledger()

        ledger.install()
        settle()

        assertEquals(StoppedInBackground.CAUSE_UNKNOWN, ledger.state.value)
        assertFalse(markerFile().exists())
    }

    @Test
    fun `with no marker left there is nothing to tell`() {
        val ledger = ledger()

        ledger.install()
        settle()

        assertNull(ledger.state.value)
    }

    @Test
    fun `this process's own background play is marked, and never read as one cut short`() {
        playAwayInTheBackground()
        val ledger = ledger()

        ledger.install()
        settle()

        assertNull(ledger.state.value)
        assertTrue(markerFile().exists())
    }

    @Test
    fun `coming back to the screen clears the mark`() {
        playAwayInTheBackground()
        val ledger = ledger()
        ledger.install()
        settle()

        play.comeOnScreen()
        settle()

        assertFalse(markerFile().exists())
        assertNull(ledger.state.value)
    }

    @Test
    fun `acknowledging clears what was told`() {
        marker().markPlaying(STARTED_AT)
        val ledger = ledger()
        ledger.install()
        settle()

        ledger.acknowledge()

        assertNull(ledger.state.value)
    }

    @Test
    fun `installing twice reads the marker once`() {
        marker().markPlaying(STARTED_AT)
        val ledger = ledger()
        ledger.install()
        settle()
        ledger.acknowledge()

        ledger.install()
        settle()

        assertNull(ledger.state.value)
    }

    @Test
    fun `with no marker left nothing was cut short`() {
        assertNull(marker().takeCutShort())
    }

    @Test
    fun `a marker left by a process that died says when background play began`() {
        marker().markPlaying(STARTED_AT)

        assertEquals(STARTED_AT, marker().takeCutShort())
    }

    @Test
    fun `taking the marker clears it, so one death is told once`() {
        marker().markPlaying(STARTED_AT)
        val another = marker()

        assertEquals(STARTED_AT, another.takeCutShort())
        assertNull(another.takeCutShort())
    }

    @Test
    fun `background play that ended on its own leaves no marker`() {
        val marker = marker()
        marker.markPlaying(STARTED_AT)

        marker.markEnded()

        assertNull(marker().takeCutShort())
    }

    @Test
    fun `ending with nothing marked is harmless`() {
        marker().markEnded()

        assertNull(marker().takeCutShort())
    }

    @Test
    fun `a marker that cannot be read still says play was cut short, at a time unknown`() {
        folder.newFile(BackgroundPlayMarker.FILE_NAME).writeText("not a time")

        assertEquals(BackgroundPlayMarker.TIME_UNKNOWN, marker().takeCutShort())
    }

    @Test
    fun `nothing cut short is nothing to say`() {
        assertNull(stoppedInBackgroundFor(cutShortAt = null, exits = listOf(ProcessExit(EXIT_LOW_MEMORY, STARTED_AT + 1))))
    }

    @Test
    fun `Android closing the process for memory or battery is Android's doing`() {
        for (reason in listOf(EXIT_LOW_MEMORY, EXIT_EXCESSIVE_RESOURCE_USAGE, EXIT_SIGNALED, EXIT_OTHER, EXIT_FREEZER)) {
            val told = stoppedInBackgroundFor(STARTED_AT, listOf(ProcessExit(reason, STARTED_AT + 1)))

            assertEquals("reason $reason", StoppedInBackground.BY_ANDROID, told)
        }
    }

    @Test
    fun `the person stopping Dish, or an update replacing it, is nothing to report`() {
        for (reason in listOf(EXIT_USER_REQUESTED, EXIT_USER_STOPPED, EXIT_PACKAGE_UPDATED)) {
            assertNull("reason $reason", stoppedInBackgroundFor(STARTED_AT, listOf(ProcessExit(reason, STARTED_AT + 1))))
        }
    }

    @Test
    fun `Dish's own crash is the crash report's to tell, not Android's fault`() {
        for (reason in listOf(EXIT_CRASH, EXIT_CRASH_NATIVE, EXIT_ANR)) {
            assertNull("reason $reason", stoppedInBackgroundFor(STARTED_AT, listOf(ProcessExit(reason, STARTED_AT + 1))))
        }
    }

    @Test
    fun `with no exit on record, as before Android 11, it is said without a cause`() {
        assertEquals(StoppedInBackground.CAUSE_UNKNOWN, stoppedInBackgroundFor(STARTED_AT, emptyList()))
    }

    @Test
    fun `an exit from before background play began is not this death's cause`() {
        val older = ProcessExit(EXIT_USER_REQUESTED, STARTED_AT - 1)

        assertEquals(StoppedInBackground.CAUSE_UNKNOWN, stoppedInBackgroundFor(STARTED_AT, listOf(older)))
    }

    @Test
    fun `of several exits since, the latest is the one that ended it`() {
        val exits = listOf(ProcessExit(EXIT_USER_REQUESTED, STARTED_AT + 1), ProcessExit(EXIT_LOW_MEMORY, STARTED_AT + 2))

        assertEquals(StoppedInBackground.BY_ANDROID, stoppedInBackgroundFor(STARTED_AT, exits))
    }

    @Test
    fun `with the start time lost the latest exit on record is taken as the cause`() {
        val exits = listOf(ProcessExit(EXIT_LOW_MEMORY, 5L))

        assertEquals(StoppedInBackground.BY_ANDROID, stoppedInBackgroundFor(BackgroundPlayMarker.TIME_UNKNOWN, exits))
    }

    // The reasons are compared as literals, since the platform constants need API 30 and newer;
    // this holds each literal to the constant it stands for.
    @Test
    fun `the exit reasons are the platform's own values`() {
        assertEquals(ApplicationExitInfo.REASON_SIGNALED, EXIT_SIGNALED)
        assertEquals(ApplicationExitInfo.REASON_LOW_MEMORY, EXIT_LOW_MEMORY)
        assertEquals(ApplicationExitInfo.REASON_CRASH, EXIT_CRASH)
        assertEquals(ApplicationExitInfo.REASON_CRASH_NATIVE, EXIT_CRASH_NATIVE)
        assertEquals(ApplicationExitInfo.REASON_ANR, EXIT_ANR)
        assertEquals(ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE, EXIT_EXCESSIVE_RESOURCE_USAGE)
        assertEquals(ApplicationExitInfo.REASON_USER_REQUESTED, EXIT_USER_REQUESTED)
        assertEquals(ApplicationExitInfo.REASON_USER_STOPPED, EXIT_USER_STOPPED)
        assertEquals(ApplicationExitInfo.REASON_OTHER, EXIT_OTHER)
        assertEquals(ApplicationExitInfo.REASON_FREEZER, EXIT_FREEZER)
        assertEquals(ApplicationExitInfo.REASON_PACKAGE_UPDATED, EXIT_PACKAGE_UPDATED)
    }

    @Test
    fun `playing away is marked and anything else is not`() {
        assertTrue(marksBackgroundPlay(running = true, presence = DishPresence.OFF_SCREEN))
        assertFalse(marksBackgroundPlay(running = false, presence = DishPresence.OFF_SCREEN))
        assertFalse(marksBackgroundPlay(running = true, presence = DishPresence.ON_SCREEN))
        assertFalse(marksBackgroundPlay(running = true, presence = DishPresence.TILE))
    }

    private companion object {
        const val STARTED_AT = 1_700_000_000_000L
        const val DIRECT_PAD = -1000
        const val DIRECT_SLOT = "-1000"
        const val PC = "pc"
    }
}
