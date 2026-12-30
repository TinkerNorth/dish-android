// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.repository

internal class MapAppArtMemoryCache<T : Any>(
    private val map: MutableMap<String, T>,
) : AppArtMemoryCache<T> {
    override fun read(key: String): T? = map[key]

    override fun store(
        key: String,
        value: T,
    ) {
        map[key] = value
    }

    override fun clear() = map.clear()
}
