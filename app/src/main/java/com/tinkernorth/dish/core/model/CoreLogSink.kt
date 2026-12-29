// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

/**
 * Pure JVM logging sink injected into `core/` and `composer/` collaborators so Layer-1 and
 * Layer-2 code never imports `android.util.Log`.
 */
interface CoreLogSink {
    fun info(
        tag: String,
        message: String,
    )

    fun warn(
        tag: String,
        message: String,
    )

    fun error(
        tag: String,
        message: String,
    )
}

/** Silent [CoreLogSink] default for JVM unit tests and non-Android hosts. */
class NoOpCoreLogSink : CoreLogSink {
    override fun info(
        tag: String,
        message: String,
    ) = Unit

    override fun warn(
        tag: String,
        message: String,
    ) = Unit

    override fun error(
        tag: String,
        message: String,
    ) = Unit
}
