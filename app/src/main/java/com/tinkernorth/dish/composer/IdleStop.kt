// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

// How long background play carries on with no input going out before it stops by itself: long
// enough for a cutscene or a break, short enough that a pad left plugged in does not hold the
// phone awake all night.
internal const val IDLE_STOP_MINUTES = 15
internal const val IDLE_STOP_MS = IDLE_STOP_MINUTES * 60_000L
