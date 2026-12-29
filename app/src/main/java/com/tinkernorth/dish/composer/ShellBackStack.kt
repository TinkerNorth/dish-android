// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Pure top-level tab places mirrored by `DishPlace` in `ui/screens` (D-111).
 */
@Serializable
enum class ShellPlace {
    HOME,
    CONTROLLERS,
    CONNECTIONS,
    SETTINGS,
}

/**
 * Ordered navigation entries on the single-Activity Dish shell back stack (D-111, NAV-AND-10..22).
 * Invariant: `backStack.first()` is always `ShellEntry.Tab(ShellPlace.HOME)`.
 */
@Serializable
sealed interface ShellEntry {
    @Serializable
    @SerialName("tab")
    data class Tab(
        val place: ShellPlace,
    ) : ShellEntry

    @Serializable
    @SerialName("pc")
    data class PcDetail(
        val connectionId: String,
        val scrollToScreenAndSound: Boolean = false,
    ) : ShellEntry

    @Serializable
    @SerialName("lib")
    data class AppLibrary(
        val connectionId: String,
    ) : ShellEntry

    @Serializable
    @SerialName("ctrl")
    data class ControllerDetail(
        val slotId: String,
    ) : ShellEntry

    @Serializable
    @SerialName("edit")
    data class EditBinding(
        val slotId: String,
        val preselectedHostId: String? = null,
    ) : ShellEntry

    @Serializable
    @SerialName("remap")
    data class ButtonRemap(
        val slotId: String,
    ) : ShellEntry
}

data class ShellNavState(
    val backStack: List<ShellEntry> = listOf(ShellEntry.Tab(ShellPlace.HOME)),
    val tvDrawerExpanded: Boolean = false,
) {
    init {
        require(backStack.isNotEmpty() && backStack.first() == ShellEntry.Tab(ShellPlace.HOME)) {
            "Shell back stack must always be rooted at HOME"
        }
    }

    val topEntry: ShellEntry get() = backStack.last()

    val activePlace: ShellPlace
        get() = (backStack.lastOrNull { it is ShellEntry.Tab } as? ShellEntry.Tab)?.place ?: ShellPlace.HOME

    val hasOpenDetail: Boolean get() = topEntry !is ShellEntry.Tab

    val activeEditBindingSlotId: String?
        get() = backStack.filterIsInstance<ShellEntry.EditBinding>().lastOrNull()?.slotId
}

sealed interface ShellNavEvent {
    data class SelectTab(
        val place: ShellPlace,
    ) : ShellNavEvent

    data class PushDetail(
        val entry: ShellEntry,
    ) : ShellNavEvent

    data object PopDetail : ShellNavEvent

    data object BackPressed : ShellNavEvent

    data class SetTvDrawerExpanded(
        val expanded: Boolean,
    ) : ShellNavEvent

    data class EntitiesChanged(
        val knownSlotIds: Set<String>,
        val knownConnectionIds: Set<String>,
    ) : ShellNavEvent
}

sealed interface ShellNavEffect {
    data object ScrollActiveTabToTop : ShellNavEffect

    data class ConfirmDiscardEditBinding(
        val deferredEvent: ShellNavEvent,
    ) : ShellNavEffect

    data object AllowSystemExit : ShellNavEffect
}

data class ShellNavReduction(
    val state: ShellNavState,
    val effect: ShellNavEffect? = null,
)

/**
 * Pure shell navigation reducer enforcing Home-rooted Back (`NAV-AND-10`), cross-tab detail
 * history (`NAV-AND-11/12`), active-tab retap (`NAV-AND-14`), stale entity pruning (`NAV-AND-15`),
 * single-point EditBinding dirty guard (`NAV-AND-19`), and ordered TV Drawer Back (`NAV-AND-20..22`).
 */
fun reduceShellNav(
    current: ShellNavState,
    event: ShellNavEvent,
    editBindingDirty: Boolean = false,
    hasOpenModal: Boolean = false,
    isTelevision: Boolean = false,
): ShellNavReduction =
    when (event) {
        is ShellNavEvent.SelectTab -> reduceSelectTab(current, event.place, editBindingDirty)
        is ShellNavEvent.PushDetail -> reducePushDetail(current, event.entry, editBindingDirty)
        ShellNavEvent.PopDetail -> reducePopDetail(current, editBindingDirty)
        ShellNavEvent.BackPressed -> reduceShellBack(current, editBindingDirty, hasOpenModal, isTelevision)
        is ShellNavEvent.SetTvDrawerExpanded -> ShellNavReduction(current.copy(tvDrawerExpanded = event.expanded))
        is ShellNavEvent.EntitiesChanged -> reduceEntitiesChanged(current, event.knownSlotIds, event.knownConnectionIds)
    }

private fun reduceSelectTab(
    current: ShellNavState,
    place: ShellPlace,
    editBindingDirty: Boolean,
): ShellNavReduction {
    if (editBindingDirty && current.activeEditBindingSlotId != null) {
        return ShellNavReduction(current, ShellNavEffect.ConfirmDiscardEditBinding(ShellNavEvent.SelectTab(place)))
    }
    if (place == current.activePlace) {
        return reduceActiveTabRetap(current, place)
    }
    val nextStack =
        if (place == ShellPlace.HOME) {
            listOf(ShellEntry.Tab(ShellPlace.HOME))
        } else {
            listOf(ShellEntry.Tab(ShellPlace.HOME), ShellEntry.Tab(place))
        }
    return ShellNavReduction(ShellNavState(backStack = nextStack, tvDrawerExpanded = false))
}

private fun reduceActiveTabRetap(
    current: ShellNavState,
    place: ShellPlace,
): ShellNavReduction {
    if (current.hasOpenDetail) {
        val tabIndex = current.backStack.indexOfLast { it is ShellEntry.Tab && it.place == place }
        val trimmed = if (tabIndex >= 0) current.backStack.subList(0, tabIndex + 1) else listOf(ShellEntry.Tab(ShellPlace.HOME))
        return ShellNavReduction(ShellNavState(backStack = trimmed, tvDrawerExpanded = false))
    }
    return ShellNavReduction(current.copy(tvDrawerExpanded = false), ShellNavEffect.ScrollActiveTabToTop)
}

private fun reducePushDetail(
    current: ShellNavState,
    entry: ShellEntry,
    editBindingDirty: Boolean,
): ShellNavReduction {
    val leavingDirtyBinding =
        editBindingDirty &&
            current.activeEditBindingSlotId != null &&
            entry !is ShellEntry.ControllerDetail &&
            entry !is ShellEntry.ButtonRemap &&
            (entry !is ShellEntry.EditBinding || entry.slotId != current.activeEditBindingSlotId)
    if (leavingDirtyBinding) {
        return ShellNavReduction(current, ShellNavEffect.ConfirmDiscardEditBinding(ShellNavEvent.PushDetail(entry)))
    }
    if (current.topEntry == entry) {
        return ShellNavReduction(current.copy(tvDrawerExpanded = false))
    }
    val nextStack = current.backStack + entry
    return ShellNavReduction(ShellNavState(backStack = nextStack, tvDrawerExpanded = false))
}

private fun reducePopDetail(
    current: ShellNavState,
    editBindingDirty: Boolean,
): ShellNavReduction {
    if (!current.hasOpenDetail) return ShellNavReduction(current)
    val poppingDirtyBinding = editBindingDirty && current.topEntry is ShellEntry.EditBinding
    if (poppingDirtyBinding) {
        return ShellNavReduction(current, ShellNavEffect.ConfirmDiscardEditBinding(ShellNavEvent.PopDetail))
    }
    return ShellNavReduction(current.copy(backStack = current.backStack.dropLast(1)))
}

private fun reduceShellBack(
    current: ShellNavState,
    editBindingDirty: Boolean,
    hasOpenModal: Boolean,
    isTelevision: Boolean,
): ShellNavReduction =
    when {
        isTelevision && current.tvDrawerExpanded -> reduceTvDrawerOpenBack(current)
        current.hasOpenDetail -> reducePopDetail(current, editBindingDirty)
        isTelevision && !hasOpenModal -> ShellNavReduction(current.copy(tvDrawerExpanded = true))
        !isTelevision && current.backStack.size > 1 ->
            ShellNavReduction(ShellNavState(backStack = current.backStack.dropLast(1), tvDrawerExpanded = false))
        else -> ShellNavReduction(current, ShellNavEffect.AllowSystemExit)
    }

private fun reduceTvDrawerOpenBack(current: ShellNavState): ShellNavReduction =
    when {
        current.hasOpenDetail -> ShellNavReduction(current.copy(tvDrawerExpanded = false))
        current.activePlace != ShellPlace.HOME ->
            ShellNavReduction(
                ShellNavState(backStack = listOf(ShellEntry.Tab(ShellPlace.HOME)), tvDrawerExpanded = false),
            )
        else -> ShellNavReduction(current, ShellNavEffect.AllowSystemExit)
    }

private fun reduceEntitiesChanged(
    current: ShellNavState,
    knownSlotIds: Set<String>,
    knownConnectionIds: Set<String>,
): ShellNavReduction {
    val pruned =
        current.backStack.filter { entry ->
            when (entry) {
                is ShellEntry.Tab -> true
                is ShellEntry.PcDetail -> entry.connectionId in knownConnectionIds
                is ShellEntry.AppLibrary -> entry.connectionId in knownConnectionIds
                is ShellEntry.ControllerDetail -> entry.slotId in knownSlotIds
                is ShellEntry.EditBinding -> entry.slotId in knownSlotIds
                is ShellEntry.ButtonRemap -> entry.slotId in knownSlotIds
            }
        }
    val normalized =
        if (pruned.isEmpty() || pruned.first() != ShellEntry.Tab(ShellPlace.HOME)) {
            listOf(ShellEntry.Tab(ShellPlace.HOME)) + pruned
        } else {
            pruned
        }
    return ShellNavReduction(current.copy(backStack = normalized))
}
