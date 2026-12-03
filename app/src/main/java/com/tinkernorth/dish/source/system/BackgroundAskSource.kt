// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.system

import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import javax.inject.Inject
import javax.inject.Singleton

// Taps on the streaming pill's Background button, counted, so each tap is taken once. A tap asks
// the departure it starts to keep playing, whatever was chosen for leaving; how long that holds is
// PlayComposer's to decide (departureAfter).
@Singleton
class BackgroundAskSource
    @Inject
    constructor() : AbstractStateSource<Int>(0) {
        fun ask() = setState { taps -> taps + 1 }
    }
