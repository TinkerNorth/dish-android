// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.donate

import com.tinkernorth.dish.R

internal val TIP_OFFER: TipOffer =
    TipOffer.Ask(
        settingsBody = R.string.settings_support_body,
        supporters = SupporterStatus(),
    )
