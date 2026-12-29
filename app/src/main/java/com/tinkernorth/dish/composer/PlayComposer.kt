// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.architecture.abstracts.AbstractComposer
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.slotNeedsTheWindow
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.PcScreenStore
import com.tinkernorth.dish.source.store.DEFAULT_LEAVE_BEHAVIOR
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.store.LeaveBehaviorStore
import com.tinkernorth.dish.source.system.BackgroundAskSource
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.source.system.PresenceSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import javax.inject.Inject
import javax.inject.Singleton

// What this device shows or plays of a PC, whatever pads it has: a TV with none still holds what a
// playing pad holds. The sound alone needs no lit screen.
enum class ViewingHere { NOTHING, SOUND, PICTURE }

internal fun viewingHereOf(
    screens: Collection<PcScreen>,
    moonlightVideoActive: Boolean = false,
): ViewingHere {
    if (moonlightVideoActive) return ViewingHere.PICTURE
    val viewings = screens.mapNotNull(PcScreen::viewing)
    return when {
        viewings.isEmpty() -> ViewingHere.NOTHING
        viewings.any { it.picture != null } -> ViewingHere.PICTURE
        else -> ViewingHere.SOUND
    }
}

// What the bound pads can do where Dish is now. A slot is in at most one of the three sets.
data class PlayState(
    val presence: DishPresence = DishPresence.OFF_SCREEN,
    val leaveBehavior: LeaveBehavior = DEFAULT_LEAVE_BEHAVIOR,
    // Sending input: the link streams and the pad can report here.
    val playing: Set<String> = emptySet(),
    // The link streams, but the pad needs a window with focus and Dish has none.
    val waitingForTheWindow: Set<String> = emptySet(),
    // The pad can report here, but its link is down.
    val waitingForTheLink: Set<String> = emptySet(),
    val viewing: ViewingHere = ViewingHere.NOTHING,
) {
    val isViewing: Boolean get() = viewing != ViewingHere.NOTHING

    val playingWithoutTheWindow: Set<String> get() = playing.filterNotTo(mutableSetOf(), ::slotNeedsTheWindow)
    val playingThroughTheWindow: Set<String> get() = playing.filterTo(mutableSetOf(), ::slotNeedsTheWindow)

    companion object {
        val Idle = PlayState()
    }
}

internal fun linkStreams(live: LinkState?): Boolean = live == LinkState.Connected || live == LinkState.Unstable

// A logical slot (the on-screen pad) always exists; a numeric one only while the registry knows
// its device.
private fun slotExists(
    slotId: String,
    deviceIds: Set<Int>,
): Boolean {
    val deviceId = slotId.toIntOrNull() ?: return true
    return deviceId in deviceIds
}

private fun canReportIn(
    presence: DishPresence,
    slotId: String,
): Boolean = presence == DishPresence.ON_SCREEN || !slotNeedsTheWindow(slotId)

internal fun playStateFor(
    bindings: Map<String, String>,
    summaries: List<ConnectionSummary>,
    deviceIds: Set<Int>,
    presence: DishPresence,
    leaveBehavior: LeaveBehavior,
): PlayState {
    val liveById = summaries.associate { it.id to it.live }
    val closedIds = summaries.filter(ConnectionSummary::closedByThePerson).mapTo(mutableSetOf(), ConnectionSummary::id)
    val bound = bindings.filterKeys { slotExists(it, deviceIds) }
    val onAStreamingLink = bound.filterValues { linkStreams(liveById[it]) }.keys
    val onAClosedLink = bound.filterValues { it in closedIds }.keys
    val ableToReport = bound.keys.filterTo(mutableSetOf()) { canReportIn(presence, it) }
    return PlayState(
        presence = presence,
        leaveBehavior = leaveBehavior,
        playing = onAStreamingLink intersect ableToReport,
        waitingForTheWindow = onAStreamingLink - ableToReport,
        waitingForTheLink = ableToReport - onAStreamingLink - onAClosedLink,
    )
}

// The host some slots stream to, for a line that has room for one name: the lowest slot's, so
// the name does not jump between two hosts.
internal fun hostLabelOf(
    slots: Set<String>,
    bindings: Map<String, String>,
    summaries: List<ConnectionSummary>,
): String? {
    val slot = slots.minOrNull() ?: return null
    val connectionId = bindings[slot] ?: return null
    return summaries.firstOrNull { it.id == connectionId }?.label
}

// Whatever was chosen for leaving: a Direct pad plays on off screen once someone leaves Dish, and
// until then the dim takes over a screen left alone, instead of the phone's own screen timeout.
internal fun holdsTheScreenOn(play: PlayState): Boolean {
    if (play.playing.isEmpty() && play.viewing != ViewingHere.PICTURE) return false
    return when (play.presence) {
        DishPresence.ON_SCREEN, DishPresence.TILE -> true
        DishPresence.OFF_SCREEN -> false
    }
}

// The CPU and the Wi-Fi radio: held for a pad that plays, for a PC's picture or sound, and, off screen, for one whose link
// dropped, so the reconnect it waits for can run.
internal fun keepsThePhoneAwake(play: PlayState): Boolean {
    val isWaitingOffScreen = play.presence == DishPresence.OFF_SCREEN && play.waitingForTheLink.isNotEmpty()
    return play.playing.isNotEmpty() || play.isViewing || isWaitingOffScreen
}

// What the composer last saw of where Dish is, what was chosen for leaving, and the Background taps.
internal data class Sighting(
    val presence: DishPresence,
    val chosen: LeaveBehavior,
    val taps: Int,
)

// Where Dish is and what leaving it does now: the choice, or background play for the departure a
// Background tap asked for. Folded in one step, so an ask never ends while Dish still reads as away.
internal data class Whereabouts(
    val presence: DishPresence = DishPresence.OFF_SCREEN,
    val leaveBehavior: LeaveBehavior = DEFAULT_LEAVE_BEHAVIOR,
    val departure: Departure = Departure(),
)

internal fun whereaboutsAfter(
    before: Whereabouts,
    seen: Sighting,
): Whereabouts {
    val departure = departureAfter(before.departure, seen.presence, seen.taps)
    return Whereabouts(seen.presence, leaveBehaviorFor(seen.chosen, departure.ask), departure)
}

private fun playStateIn(
    bindings: Map<String, String>,
    summaries: List<ConnectionSummary>,
    deviceIds: Set<Int>,
    where: Whereabouts,
    viewing: ViewingHere,
): PlayState = playStateFor(bindings, summaries, deviceIds, where.presence, where.leaveBehavior).copy(viewing = viewing)

@Singleton
class PlayComposer
    internal constructor(
        private val hub: ConnectionCoordinator,
        private val registry: PhysicalGamepadRegistry,
        private val presence: PresenceSource,
        private val leaveBehavior: LeaveBehaviorStore,
        private val backgroundAsks: BackgroundAskSource,
        private val screens: PcScreenStore,
        scope: CoroutineScope,
        private val moonlightVideoPlaying: Flow<Boolean> = flowOf(false),
    ) : AbstractComposer<PlayState>(scope, PlayState.Idle) {
        @Inject
        constructor(
            hub: ConnectionCoordinator,
            registry: PhysicalGamepadRegistry,
            presence: PresenceSource,
            leaveBehavior: LeaveBehaviorStore,
            backgroundAsks: BackgroundAskSource,
            screens: PcScreenStore,
            moonlight: MoonlightConnectionManager,
            scope: CoroutineScope,
        ) : this(
            hub = hub,
            registry = registry,
            presence = presence,
            leaveBehavior = leaveBehavior,
            backgroundAsks = backgroundAsks,
            screens = screens,
            scope = scope,
            moonlightVideoPlaying = moonlight.activeVideoPlaying,
        )

        override fun upstream(): Flow<PlayState> =
            combine(
                hub.bindings,
                hub.connections,
                registry.devices.map { it.keys }.distinctUntilChanged(),
                whereabouts(),
                viewingHere(),
                ::playStateIn,
            ).distinctUntilChanged()

        private fun viewingHere(): Flow<ViewingHere> =
            combine(screens.state, moonlightVideoPlaying) { screenMap, moonlightActive ->
                viewingHereOf(screenMap.values, moonlightVideoActive = moonlightActive)
            }.distinctUntilChanged()

        // The fold's seed is no sighting at all, so it is dropped rather than published.
        private fun whereabouts(): Flow<Whereabouts> =
            combine(presence.state, leaveBehavior.state, backgroundAsks.state, ::Sighting)
                .scan(Whereabouts(), ::whereaboutsAfter)
                .drop(1)
    }
