// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.donate

import android.content.Context
import com.tinkernorth.dish.source.billing.TipJarSource
import com.tinkernorth.dish.source.store.storedSupporterActive
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface TipJarEntryPoint {
    fun tipJar(): TipJarSource
}

internal class SupporterStatus : SupporterCheck {
    override fun isSupporter(context: Context): Boolean {
        if (!storedSupporterActive(context)) return false
        val entryPoint = EntryPointAccessors.fromApplication(context.applicationContext, TipJarEntryPoint::class.java)
        entryPoint.tipJar().verifySupporter()
        return true
    }
}
