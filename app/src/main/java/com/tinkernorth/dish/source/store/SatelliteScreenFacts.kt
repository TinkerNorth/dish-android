// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.core.model.ScreenGate
import javax.inject.Inject

/** What decides whether a PC is asked for its screen, and what each session was told about it. */
class SatelliteScreenFacts
    @Inject
    constructor(
        val gate: ScreenGate,
        val grants: ScreenGrantStore,
        val notices: ScreenNoticeStore,
    )
