// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

/** Monotonic elapsed-time clock injected into `composer/` so Layer-2 never imports `android.os.SystemClock`. */
interface ElapsedClock {
    fun elapsedRealtimeMs(): Long
}

/** Deterministic zero clock default for pure JVM tests that supply their own clock lambda. */
class ZeroElapsedClock : ElapsedClock {
    override fun elapsedRealtimeMs(): Long = 0L
}
