// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.jni

/**
 * Opt-in instrumentation gates. Each costs one relaxed atomic load per report while off.
 */
object InstrumentationNative {
    init {
        System.loadLibrary("satellite")
    }

    // Opt-in latency benchmark: stage-1 USB-direct hot path (URB reap -> sendto) and
    // stage-2 heartbeat RTT. Off by default; one relaxed atomic load when disabled.
    external fun setHotPathBench(on: Boolean)

    // Fills summaryOut22 = [enabled(0/1), stage1[0..6], urbGap[0..6], rtt[0..6]] (us) and copies
    // up to 32 recent RTT samples (us, oldest first) into recentOut32. Returns recent count (or -1).
    external fun readHotPathBench(
        reset: Boolean,
        summaryOut22: DoubleArray,
        recentOut32: DoubleArray?,
    ): Int

    // Heartbeat probe mode: densifies pings for RTT sampling while the diagnostics
    // latency panel is open; steady-state cadence resumes when off.
    external fun setLatencyProbe(on: Boolean)

    // Inspector mirror gate: while on, USB-direct reports also copy motion/touch into the
    // snapshot state. Off costs one relaxed atomic load per report, like the bench markers.
    external fun setInputInspection(on: Boolean)

    // Every pad's state into the mirror readDeviceState reads, once, without opening the inspector.
    external fun refreshDeviceStates()
}
