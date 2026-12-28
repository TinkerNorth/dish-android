// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect

/**
 * Compose-immutable inline wrapper around an immutable [List] so composable parameters carrying
 * lists are proven stable by the Compose compiler without extra runtime allocations.
 */
@Immutable
@JvmInline
value class DishList<out T>(
    val items: List<T>,
) : List<T> by items

fun <T> emptyDishList(): DishList<T> = DishList(emptyList())

fun <T> dishListOf(vararg elements: T): DishList<T> = DishList(elements.asList())

fun <T> Iterable<T>.toDishList(): DishList<T> =
    when (this) {
        is DishList<T> -> this
        is List<T> -> DishList(this)
        else -> DishList(toList())
    }

/**
 * Compose-immutable inline wrapper around an immutable [Map].
 */
@Immutable
@JvmInline
value class DishMap<K, out V>(
    val entriesMap: Map<K, V>,
) : Map<K, V> by entriesMap

fun <K, V> emptyDishMap(): DishMap<K, V> = DishMap(emptyMap())

fun <K, V> dishMapOf(vararg pairs: Pair<K, V>): DishMap<K, V> = DishMap(pairs.toMap())

fun <K, V> Map<K, V>.toDishMap(): DishMap<K, V> =
    when (this) {
        is DishMap<K, V> -> this
        else -> DishMap(this)
    }

/**
 * Compose-immutable inline wrapper around a list of [DishSegmentOption] items for
 * [DishSegmentedChoice].
 */
@Immutable
@JvmInline
value class DishSegmentOptions<T>(
    val items: List<DishSegmentOption<T>>,
) : List<DishSegmentOption<T>> by items

fun <T> dishSegmentOptionsOf(vararg options: DishSegmentOption<T>): DishSegmentOptions<T> = DishSegmentOptions(options.asList())

fun <T> List<DishSegmentOption<T>>.toDishSegmentOptions(): DishSegmentOptions<T> = DishSegmentOptions(this)

fun <T> DishSegmentOptions<T>.toDishSegmentOptions(): DishSegmentOptions<T> = this

/**
 * Compose-immutable inline wrapper around book-posture foldable vertical hinge bounds provided via
 * [LocalDishHingeBounds].
 */
@Immutable
@JvmInline
value class DishHingeBounds(
    val rects: List<Rect>,
)

val EmptyDishHingeBounds: DishHingeBounds = DishHingeBounds(emptyList())

/**
 * Compose-stable holder for a `suspend (T) -> R` submission callback so composables accepting
 * suspend handlers remain skippable under stability inference.
 */
@Stable
class DishSuspendCallback<in T, out R>(
    private val block: suspend (T) -> R,
) {
    suspend operator fun invoke(input: T): R = block(input)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DishSuspendCallback<*, *>) return false
        return block == other.block
    }

    override fun hashCode(): Int = block.hashCode()
}
