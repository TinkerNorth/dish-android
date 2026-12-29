// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.tinkernorth.dish.composer.ShellEntry
import com.tinkernorth.dish.composer.ShellNavEffect
import com.tinkernorth.dish.composer.ShellNavEvent
import com.tinkernorth.dish.composer.reduceShellNav
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.LogicalControllerIdentity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.updateAndGet
import javax.inject.Inject

@Immutable
internal data class ShellBackStackTransition(
    val effect: ShellNavEffect?,
    val clearedEditBinding: Boolean,
)

/**
 * Configuration-change and process-death resilient owner of [ShellNavigationState],
 * back-stack transitions, active-tab re-tap scroll events, N-14 dirty-draft pending navigation,
 * cold-launch deep-link queue, and twin-slot identity reconciliation.
 * Zero `Context` and zero `source.*` manager dependencies.
 */
@HiltViewModel
class MainShellNavigationViewModel
    @Inject
    constructor(
        private val savedState: SavedStateHandle,
    ) : ViewModel() {
        private val persistence = ShellNavigationPersistence()
        private val persistLock = Any()
        private val initialState = persistence.restore(savedState)
        private var lastPersisted: PersistedShellNavigationState = persistence.snapshotOf(initialState)
        private var nextDeepLinkToken = 0L

        private val stateFlow = MutableStateFlow(initialState)
        internal val state: StateFlow<ShellNavigationState> = stateFlow.asStateFlow()

        internal val chromeState: Flow<ShellNavigationState> =
            stateFlow.map(::stripOverlaysForChrome).distinctUntilChanged()
        internal val overlayState: Flow<ShellOverlayState> =
            stateFlow.map(::overlayStateOf).distinctUntilChanged()
        internal val pendingDeepLink: Flow<PendingDeepLink?> =
            stateFlow.map { it.pendingDeepLink }.distinctUntilChanged()

        private val scrollToTopFlow =
            MutableSharedFlow<DishPlace>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val scrollToTopEvents: SharedFlow<DishPlace> = scrollToTopFlow.asSharedFlow()

        private val scrollToScreenAndSoundFlow = MutableStateFlow(0)
        val scrollToScreenAndSoundToken: StateFlow<Int> = scrollToScreenAndSoundFlow.asStateFlow()

        internal fun update(transform: (ShellNavigationState) -> ShellNavigationState) {
            val next = stateFlow.updateAndGet(transform)
            persistIfChanged(next)
        }

        internal fun dispatchBackStack(
            event: ShellNavEvent,
            editBindingDirty: Boolean = false,
            isTelevision: Boolean = false,
            skipDirtyGuard: Boolean = false,
        ): ShellBackStackTransition {
            val current = stateFlow.value
            val dirty = if (skipDirtyGuard) false else editBindingDirty
            val reduction =
                reduceShellNav(
                    current = current.toShellNavState(),
                    event = event,
                    editBindingDirty = dirty,
                    hasOpenModal = current.hasOpenModal,
                    isTelevision = isTelevision,
                )
            if (reduction.effect is ShellNavEffect.ConfirmDiscardEditBinding) {
                return ShellBackStackTransition(effect = reduction.effect, clearedEditBinding = false)
            }
            val nextStack = reduction.state.backStack
            val clearingEditBinding = current.editingBindingSlotId != null && nextStack.none { it is ShellEntry.EditBinding }
            update { it.projectBackStack(nextStack) }
            return ShellBackStackTransition(effect = reduction.effect, clearedEditBinding = clearingEditBinding)
        }

        internal fun emitScrollToTop(place: DishPlace) {
            scrollToTopFlow.tryEmit(place)
        }

        internal fun bumpScrollToScreenAndSound() {
            scrollToScreenAndSoundFlow.value += 1
        }

        internal fun pushCrossTabFromDetail(
            place: DishPlace,
            editBindingDirty: Boolean,
        ): Boolean {
            if (editBindingDirty) {
                update { it.copy(pendingNavigation = ShellIntent.SelectPlace(place)) }
                return false
            }
            val nextStack = stateFlow.value.toShellNavState().backStack + ShellEntry.Tab(place.toShellPlace())
            update { it.projectBackStack(nextStack) }
            return true
        }

        internal fun pruneStaleEntities(
            knownSlotIds: Set<String>,
            knownConnectionIds: Set<String>,
            isTelevision: Boolean,
        ): Boolean {
            val current = stateFlow.value
            if (current.backStack.size <= 1) return false
            val reduction =
                reduceShellNav(
                    current = current.toShellNavState(),
                    event = ShellNavEvent.EntitiesChanged(knownSlotIds = knownSlotIds, knownConnectionIds = knownConnectionIds),
                    editBindingDirty = false,
                    hasOpenModal = current.hasOpenModal,
                    isTelevision = isTelevision,
                )
            if (reduction.state.backStack == current.backStack) return false
            val nextStack = reduction.state.backStack
            val clearedEditBinding = current.editingBindingSlotId != null && nextStack.none { it is ShellEntry.EditBinding }
            update { it.projectBackStack(nextStack) }
            return clearedEditBinding
        }

        internal fun queuePendingDeepLink(deepLink: DishDeepLink) {
            nextDeepLinkToken += 1L
            val pending = PendingDeepLink(token = nextDeepLinkToken, link = deepLink)
            update { it.copy(pendingDeepLink = pending) }
        }

        internal fun consumePendingDeepLink(pending: PendingDeepLink): Boolean {
            if (stateFlow.value.pendingDeepLink != pending) return false
            update { it.copy(pendingDeepLink = null) }
            return true
        }

        internal fun openAddAddressPrefilled(link: DishDeepLink.CustomConnection) {
            update {
                it.copy(
                    place = DishPlace.CONNECTIONS,
                    editingBindingSlotId = null,
                    editingBindingIdentity = null,
                    showingControllerSettingsFromBinding = false,
                    showingRemapForSlotId = null,
                    showAddAddressSheet = true,
                    addAddressPrefill =
                        AddAddressPrefill(
                            kind = link.kind ?: AddHostTargetKind.SATELLITE,
                            host = link.host.orEmpty(),
                            udpPort = link.udpPort.orEmpty(),
                        ),
                )
            }
        }

        internal fun repointSelectedConnectionId(
            expectedOldId: String,
            newConnectionId: String,
        ) {
            update { current ->
                if (current.selectedConnectionId == expectedOldId) {
                    current.copy(selectedConnectionId = newConnectionId)
                } else {
                    current
                }
            }
        }

        internal fun reconcileTwinSlot(
            newSlotId: String,
            nextIdentity: LogicalControllerIdentity,
        ) {
            val current = stateFlow.value
            if (current.selectedSlotId == newSlotId) {
                if (current.selectedControllerIdentity != nextIdentity) {
                    update {
                        if (it.selectedSlotId == newSlotId) it.copy(selectedControllerIdentity = nextIdentity) else it
                    }
                }
                return
            }
            update {
                it.copy(
                    selectedSlotId = newSlotId,
                    selectedControllerIdentity = nextIdentity,
                    showingRemapForSlotId = if (it.showingRemapForSlotId != null) newSlotId else null,
                )
            }
        }

        internal fun reconcileEditBindingTwinSlot(
            newSlotId: String,
            nextIdentity: LogicalControllerIdentity,
        ) {
            val current = stateFlow.value
            if (current.editingBindingSlotId == newSlotId) {
                if (current.editingBindingIdentity != nextIdentity) {
                    update {
                        if (it.editingBindingSlotId == newSlotId) it.copy(editingBindingIdentity = nextIdentity) else it
                    }
                }
                return
            }
            update {
                it.copy(
                    editingBindingSlotId = newSlotId,
                    editingBindingIdentity = nextIdentity,
                    showingRemapForSlotId = if (it.showingRemapForSlotId != null) newSlotId else null,
                )
            }
        }

        private fun persistIfChanged(state: ShellNavigationState) {
            val candidate = persistence.snapshotOf(state)
            synchronized(persistLock) {
                if (candidate == lastPersisted) return
                lastPersisted = candidate
                persistence.persist(savedState, candidate)
            }
        }
    }

/**
 * Pure deadline helper for pairing-sheet countdown leaves backed by an
 * `expiresAtElapsedMs` monotonic deadline rather than a 1 Hz ViewModel tick.
 */
internal fun remainingPairingSeconds(
    expiresAtElapsedMs: Long?,
    nowElapsedMs: Long,
): Int {
    val target = expiresAtElapsedMs ?: return 0
    val remainingMs = target - nowElapsedMs
    if (remainingMs <= 0L) return 0
    return ((remainingMs + PAIRING_ROUND_MS) / PAIRING_MS_PER_SEC).toInt().coerceAtLeast(1)
}

private const val PAIRING_MS_PER_SEC = 1_000L
private const val PAIRING_ROUND_MS = 999L
