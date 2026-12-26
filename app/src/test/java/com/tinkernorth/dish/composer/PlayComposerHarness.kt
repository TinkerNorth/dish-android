// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.screen.PcScreenStore
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.store.LeaveBehaviorStore
import com.tinkernorth.dish.source.system.BackgroundAskSource
import com.tinkernorth.dish.source.system.PresenceSource
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

// A PlayComposer over flows a test moves by hand: the hub's bindings and links, the registry's
// pads, where Dish is and what leaving does.
internal class PlayComposerHarness(
    scope: CoroutineScope,
    bindings: Map<String, String> = emptyMap(),
    connections: List<ConnectionSummary> = emptyList(),
    padIds: Set<Int> = emptySet(),
) {
    val bindings = MutableStateFlow(bindings)
    val connections = MutableStateFlow(connections)
    val pads = MutableStateFlow(padsOf(padIds))
    val presence = PresenceSource()
    val leaveBehavior = LeaveBehaviorStore(mapBackedPrefs().first)
    private val backgroundAsks = BackgroundAskSource()
    private val screens = mockk<LifecycleOwner>()
    private val hub =
        mockk<ConnectionCoordinator> {
            every { this@mockk.bindings } returns this@PlayComposerHarness.bindings
            every { this@mockk.connections } returns this@PlayComposerHarness.connections
        }
    private val registry = mockk<PhysicalGamepadRegistry> { every { devices } returns pads }

    val pcScreens = PcScreenStore()

    val composer = PlayComposer(hub, registry, presence, leaveBehavior, backgroundAsks, pcScreens, scope)

    fun comeOnScreen() = presence.onStart(screens)

    fun leaveTheScreen() = presence.onStop(screens)

    fun choose(behavior: LeaveBehavior) = leaveBehavior.setBehavior(behavior)

    fun tapBackground() = backgroundAsks.ask()

    fun plugIn(padIds: Set<Int>) {
        pads.value = padsOf(padIds)
    }
}

private fun padsOf(padIds: Set<Int>): Map<Int, PhysicalGamepadRegistry.Device> =
    padIds.associateWith { PhysicalGamepadRegistry.Device(id = it, name = "pad $it") }

internal fun satelliteLink(
    id: String,
    live: LinkState,
): ConnectionSummary =
    ConnectionSummary(
        id = id,
        kind = ConnectionKind.SATELLITE,
        label = id,
        detail = "",
        live = live,
        boundSlotIds = emptyList(),
    )

// The foreground service as it is whenever a pad streams: up. Background play carries on only
// while it is, so a test of anything off screen starts from here.
internal fun serviceUp(): StreamingServiceLiveness = StreamingServiceLiveness().also(StreamingServiceLiveness::markLive)
