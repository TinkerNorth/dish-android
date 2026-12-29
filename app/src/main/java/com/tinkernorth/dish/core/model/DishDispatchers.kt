// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import kotlinx.coroutines.CoroutineDispatcher

/**
 * Injected coroutine dispatcher bundle supplied by `di/AppModule.kt` so `composer/`, `source/`,
 * and `ui/` never reference hardcoded `Dispatchers.*` singletons directly.
 */
data class DishDispatchers(
    val io: CoroutineDispatcher,
    val main: CoroutineDispatcher,
    val default: CoroutineDispatcher,
)
