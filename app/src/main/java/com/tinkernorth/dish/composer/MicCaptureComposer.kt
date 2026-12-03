// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.architecture.abstracts.AbstractComposer
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.source.audio.MicCapturePlan
import com.tinkernorth.dish.source.audio.MicSlotInput
import com.tinkernorth.dish.source.audio.micCapturePlanFor
import com.tinkernorth.dish.source.store.MicMuteStore
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.source.system.MicPermissionGate
import com.tinkernorth.dish.source.system.PresenceSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The five moving facts behind the microphone, folded into one plan: what is bound and streaming,
 * what the capability model says a slot's emulated pad carries and the user switched on, whether
 * RECORD_AUDIO is granted, whether a screen of Dish is visible, and what is muted.
 *
 * They are combined here rather than watched separately by the capture engine because they are one
 * decision. Any of the five going false has to stop the microphone, and five independent
 * collectors would each have a window where they disagreed. [MicCapturePolicy] holds the rule
 * itself, with nothing reactive in it.
 *
 * Read by both consumers of that decision: the capture engine ([MicCapturePlan.delivering]) and
 * the foreground service's type selection ([MicCapturePlan.armed]).
 */
@Singleton
class MicCaptureComposer
    @Inject
    constructor(
        private val hub: ConnectionCoordinator,
        private val capabilities: CapabilityComposer,
        private val micPermission: MicPermissionGate,
        private val micMute: MicMuteStore,
        private val presence: PresenceSource,
        scope: CoroutineScope,
    ) : AbstractComposer<MicCapturePlan>(scope, MicCapturePlan.IDLE) {
        override fun upstream(): Flow<MicCapturePlan> =
            combine(
                hub.bindings,
                hub.connections,
                capabilities.state,
                micPermission.state,
                micMute.state,
            ) { bindings, summaries, caps, granted, muted ->
                MicFacts(micSlotInputsFor(bindings, summaries, caps, muted), granted)
            }.combine(presence.state, ::planWhere)
                .distinctUntilChanged()

        private fun planWhere(
            facts: MicFacts,
            where: DishPresence,
        ): MicCapturePlan =
            micCapturePlanFor(facts.slots, permissionGranted = facts.granted, dishIsVisible = where != DishPresence.OFF_SCREEN)
    }

// What the plan is made of, apart from where Dish is.
private data class MicFacts(
    val slots: List<MicSlotInput>,
    val granted: Boolean,
)

private fun micSlotInputsFor(
    bindings: Map<String, String>,
    summaries: List<ConnectionSummary>,
    caps: Map<String, SlotCapabilities>,
    muted: Map<String, Boolean>,
): List<MicSlotInput> {
    val summariesById = summaries.associateBy { it.id }
    return bindings.map { (slotId, connId) ->
        MicSlotInput(
            slotId = slotId,
            connectionId = connId,
            streaming = isStreamingSatellite(summariesById[connId]),
            micEnabled = Feature.MIC in (caps[slotId] ?: SlotCapabilities.NONE).live,
            muted = muted[slotId] ?: MicMuteStore.DEFAULT_MUTED,
        )
    }
}
