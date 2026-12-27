// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import javax.inject.Inject

/** What each session was told about its PC's screen, plus the unified 3-tier stream settings repository. */
class SatelliteScreenFacts
    @Inject
    constructor(
        val grants: ScreenGrantStore,
        val notices: ScreenNoticeStore,
        val streamSettings: StreamSettingsRepository?,
    ) {
        constructor(
            grants: ScreenGrantStore,
            notices: ScreenNoticeStore,
        ) : this(grants, notices, null)
    }
