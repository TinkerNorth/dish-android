// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Architectural gate ensuring every source file under `hotpath/` is either covered by a
 * deterministic `ThreadAllocation` zero-allocation unit test (`allocatedBytesDuring` /
 * `fewestAllocatedBytesDuring`) or explicitly catalogued as a non-per-event file (cold data
 * type, JNI static upcall bridge, attach-time probe, cold observer, or Android View/Activity
 * wiring host whose per-event helpers are covered separately).
 *
 * Adding a new file under `hotpath/` fails this test until it either gains an allocation test
 * or an explicit, justified allowlist entry. Removing an allowlisted file also fails until the
 * stale entry is removed.
 */
class HotPathAllocationCoverageTest {
    private val layout = discoverRepoLayout()
    private val hotPathMainDir = layout.appDir.resolve("src/main/java/com/tinkernorth/dish/hotpath")
    private val hotPathTestDir = layout.appDir.resolve("src/test/java/com/tinkernorth/dish/hotpath")

    @Test
    fun `every hotpath source file has a ThreadAllocation test or is explicitly allowlisted`() {
        val mainFiles =
            hotPathMainDir
                .walkTopDown()
                .filter { file -> file.isFile && file.extension == "kt" }
                .map(::relativeToHotPath)
                .sorted()
                .toList()
        assertTrue("expected to discover hotpath files", mainFiles.size >= MIN_HOTPATH_FILES)

        val missing =
            mainFiles.filterNot { rel ->
                rel in NON_PER_EVENT_ALLOWLIST || hasAllocationTest(rel)
            }
        assertEquals(
            "hotpath files missing a ThreadAllocation test (add `<Name>Test.kt` using " +
                "`allocatedBytesDuring`/`fewestAllocatedBytesDuring`, or justify in NON_PER_EVENT_ALLOWLIST)",
            emptyList<String>(),
            missing,
        )
    }

    @Test
    fun `allowlist contains no stale entries and no files that already have allocation tests`() {
        val existing =
            hotPathMainDir
                .walkTopDown()
                .filter { file -> file.isFile && file.extension == "kt" }
                .map(::relativeToHotPath)
                .toSet()

        val stale = NON_PER_EVENT_ALLOWLIST.keys.filterNot { it in existing }.sorted()
        assertEquals("stale entries in NON_PER_EVENT_ALLOWLIST", emptyList<String>(), stale)

        val alreadyTested = NON_PER_EVENT_ALLOWLIST.keys.filter(::hasAllocationTest).sorted()
        assertEquals(
            "files already covered by a ThreadAllocation test should be removed from NON_PER_EVENT_ALLOWLIST",
            emptyList<String>(),
            alreadyTested,
        )
    }

    private fun relativeToHotPath(file: File): String =
        file
            .relativeTo(hotPathMainDir)
            .path
            .replace(File.separatorChar, '/')

    private fun hasAllocationTest(mainRelativePath: String): Boolean {
        val testRelativePath = mainRelativePath.removeSuffix(".kt") + "Test.kt"
        val testFile = hotPathTestDir.resolve(testRelativePath)
        if (!testFile.isFile) return false
        val text = testFile.readText()
        return text.contains("allocatedBytesDuring") || text.contains("fewestAllocatedBytesDuring")
    }

    private companion object {
        const val MIN_HOTPATH_FILES = 25

        val NON_PER_EVENT_ALLOWLIST: Map<String, String> =
            mapOf(
                // Static JNI upcall bridges: init loads libsatellite.so (unrunnable on host JVM);
                // each is a thin pass-through to routers/buffers tested individually.
                "audio/SpeakerAudioBridge.kt" to "JNI static upcall bridge (loads libsatellite.so)",
                "input/BluetoothGamepadBridge.kt" to "JNI static upcall bridge (loads libsatellite.so)",
                "input/FeedbackBridge.kt" to "JNI static upcall bridge (loads libsatellite.so)",
                "input/MicMuteBridge.kt" to "JNI static upcall bridge (loads libsatellite.so)",
                "input/MoonlightGamepadBridge.kt" to
                    "JNI static upcall bridge delegating to allocation-tested TouchpadReportBuffer",
                "input/RumbleBridge.kt" to "JNI static upcall bridge (loads libsatellite.so)",
                "input/SteamBleBridge.kt" to "JNI static upcall bridge (loads libsatellite.so)",
                // Cold data types, attach-time probes, and lifecycle/binding observers (not per-event).
                "input/FrameworkPadProbe.kt" to "attach-time InputDevice probe (not per-event)",
                "input/InputDeviceVibrators.kt" to "API < 31 legacy vibrator accessor (not per-event)",
                "input/PhysicalSlotBindingObserver.kt" to "cold coroutine observer syncing slot bindings",
                "input/Transport.kt" to "enum declaration only",
                "input/WindowFedPads.kt" to "window focus-loss helper (not per-event)",
                "overlay/DisplayModeInfo.kt" to "setup-only display mode value class",
                "overlay/ScreenPlan.kt" to "lifecycle screen-hold state projection (not per-event)",
                // Android View/Activity wiring hosts: per-event logic lives in LowPowerTouchGate,
                // KnownPadIds, OverlayPerformanceHints, PadTouchpadCapturePolicy, CapturedTouchFrames,
                // and PadTouchpadFrames, all covered by ThreadAllocation tests.
                "overlay/GamepadActivityHost.kt" to "Activity wiring host delegating per-event work to allocation-tested helpers",
                "overlay/PadTouchpadCapture.kt" to "View pointer-capture host delegating per-event work to allocation-tested helpers",
            )
    }
}
