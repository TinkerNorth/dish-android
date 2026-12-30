// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.source.inputrate.SlotInputRates
import com.tinkernorth.dish.source.sensor.BatteryValidator

enum class SlotInputType { VIRTUAL, PHYSICAL }

@Immutable
data class BatteryUi(
    val level: Int?,
    val charging: Boolean,
) {
    val isLow: Boolean get() = level != null && !charging && level <= LOW_THRESHOLD

    companion object {
        const val LOW_THRESHOLD = 15
    }
}

// Returns null only when both level and status are UNKNOWN: nothing to render.
fun batteryUiFromWire(
    level: Int,
    status: Int,
): BatteryUi? {
    val charging =
        status == BatteryValidator.STATUS_CHARGING ||
            status == BatteryValidator.STATUS_FULL ||
            status == BatteryValidator.STATUS_WIRED
    val pct = if (level == BatteryValidator.LEVEL_UNKNOWN) null else level
    if (pct == null && status == BatteryValidator.STATUS_UNKNOWN) return null
    return BatteryUi(level = pct, charging = charging)
}

// The spoken state: low outranks charging, since isLow is already false while charging.
@StringRes
internal fun batteryStateRes(battery: BatteryUi): Int =
    when {
        battery.isLow -> R.string.battery_state_low
        battery.charging -> R.string.battery_state_charging
        else -> R.string.battery_state_discharging
    }

@Immutable
data class ControllerSlot(
    val id: String,
    val inputType: SlotInputType,
    val name: String,
    val physicalDeviceId: Int = -1,
    val boundConnectionId: String? = null,
    val boundStatus: ConnectionSummary? = null,
    val battery: BatteryUi? = null,
    val isDisconnecting: Boolean = false,
    val disconnectTimeLeft: Int = 0,
)

// One slot's derived pointer routing (the wire's own mode string) plus which phone
// surfaces can open for it. Both surfaces require the phone to be the touch source: a pad
// that streams its own trackpad must not share the slot's stream with a phone surface.
// The virtual slot never offers the touchpad surface here because its trackpad lives
// inside the on-screen pad itself.
@Immutable
data class PointerSlotUi(
    val mode: String,
    val touchpadOpenable: Boolean,
    val mouseOpenable: Boolean,
) {
    val anyOpenable: Boolean get() = touchpadOpenable || mouseOpenable
}

@Immutable
data class MainUiState(
    val slots: List<ControllerSlot> =
        listOf(
            // Localised label set by ViewModel; blank here so no English literal survives in data layer.
            ControllerSlot(id = VIRTUAL_SLOT_ID, inputType = SlotInputType.VIRTUAL, name = ""),
        ),
    val connections: List<ConnectionSummary> = emptyList(),
    val motionCapabilities: Map<String, SlotCapabilities> = emptyMap(),
    val pointerBySlot: Map<String, PointerSlotUi> = emptyMap(),
    val pathCards: Map<String, PathCard> = emptyMap(),
    val inputRates: Map<String, SlotInputRates> = emptyMap(),
    val screenPeakHz: Int = 0,
    // Per-connection protocol verdict (satellite hosts only), for the update chips.
    val hostCompat: Map<String, DishProtocolCompat> = emptyMap(),
    val slotAssignments: Map<String, SlotAssignment> = emptyMap(),
) {
    val virtualSlot get() = slots.first { it.id == VIRTUAL_SLOT_ID }
    val physicalSlots get() = slots.filter { it.inputType == SlotInputType.PHYSICAL }
    val anyConnected get() = connections.any { it.live == LinkState.Connected }
    val anyConnecting get() = connections.any { it.live == LinkState.Connecting }

    // Distinct from connections.count { CONNECTED }: excludes physical slots with no device attached.
    val streamingSlotCount: Int get() = slots.count { it.isStreaming() }
}

private fun ControllerSlot.isStreaming(): Boolean {
    val isBound = boundConnectionId != null
    val hostIsConnected = boundStatus?.live == LinkState.Connected
    val hasAnInput = inputType == SlotInputType.VIRTUAL || physicalDeviceId >= 0
    return !isDisconnecting && isBound && hostIsConnected && hasAnInput
}

sealed class MainEvent {
    data class ShowConnectionError(
        val error: ConnectionError,
    ) : MainEvent()

    data class ShowPairingDialog(
        val connectionId: String,
    ) : MainEvent()

    data object ShowSteamBlePermissionNeeded : MainEvent()
}
