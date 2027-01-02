// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.donate

import androidx.annotation.StringRes

/**
 * What a build asks of its users for tips. Each flavor declares its own `TIP_OFFER`, and every
 * donation surface in src/main renders it: an [Ask] in the flavor's own words, or nothing at all
 * for [None].
 */
sealed interface TipOffer {
    /** A channel that takes no tips. */
    data object None : TipOffer

    class Ask(
        @StringRes val settingsBody: Int,
    ) : TipOffer
}
