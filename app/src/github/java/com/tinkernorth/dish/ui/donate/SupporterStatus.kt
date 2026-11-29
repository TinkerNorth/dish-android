// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.donate

import android.content.Context

// Tips to a GitHub build are paid on pages outside the app, so the app never learns of one.
internal class SupporterStatus : SupporterCheck {
    override fun isSupporter(context: Context): Boolean = false
}
