// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.system

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import com.tinkernorth.dish.core.model.DishPlatformPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure TV form-factor detection per D-92: a device is a television when Android reports
 * `UI_MODE_TYPE_TELEVISION` or advertises `FEATURE_LEANBACK`.
 */
fun isTelevisionDevice(
    uiMode: Int,
    hasLeanbackFeature: Boolean,
): Boolean = (uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION || hasLeanbackFeature

/** Reads [isTelevisionDevice] from an Android [Context]. */
fun Context.isTelevision(): Boolean =
    isTelevisionDevice(
        uiMode = resources.configuration.uiMode,
        hasLeanbackFeature = packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK),
    )

/**
 * Process-scoped form-factor provider injected wherever Dish branches between handheld/tablet and
 * Google TV / Android TV / Fire TV behaviour.
 */
@Singleton
class TvFormFactor
    internal constructor(
        val isTelevision: Boolean,
    ) {
        @Inject
        constructor(
            @ApplicationContext context: Context,
        ) : this(isTelevision = context.isTelevision())

        val policy: DishPlatformPolicy =
            if (isTelevision) DishPlatformPolicy.Television else DishPlatformPolicy.Phone
    }
