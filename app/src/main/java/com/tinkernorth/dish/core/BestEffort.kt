// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core

import kotlinx.coroutines.CancellationException

/**
 * Runs a best-effort cleanup or platform call whose failure cannot be acted on, while rethrowing
 * [CancellationException] so structured concurrency cancellation is never swallowed.
 */
inline fun bestEffort(block: () -> Unit) {
    val failure = runCatching(block).exceptionOrNull()
    if (failure is CancellationException) throw failure
}
