// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

/**
 * Separates passive capabilities-probe backend availability from live controller-apply
 * refusal verdicts so an async `GET /api/server/capabilities` probe can never clobber an
 * explicit `"backendUnavailable"` apply failure while a subsequent `"ok"` apply heals both.
 */
data class HostBackendStatus(
    val probedUnavailable: Boolean = false,
    val applyUnavailable: Boolean = false,
) {
    val unavailable: Boolean get() = probedUnavailable || applyUnavailable

    companion object {
        val HEALTHY = HostBackendStatus()
    }
}

/**
 * Interpreted virtual-controller backend state for a Satellite host.
 *
 * Satellite opens its virtual-pad bus lazily on first plug and closes it whenever
 * `totalActiveControllers == 0`, so an ack reporting `ackBackendAvailable == false`
 * with zero active controllers on an otherwise healthy host means [IDLE], not [UNAVAILABLE].
 */
enum class HostBackendState {
    AVAILABLE,
    IDLE,
    UNAVAILABLE,
    UNKNOWN,
}

fun satelliteBackendState(
    capabilitiesBackendUnavailable: Boolean,
    ackBackendAvailable: Boolean?,
    ackActiveControllers: Int,
): HostBackendState =
    when {
        capabilitiesBackendUnavailable -> HostBackendState.UNAVAILABLE
        ackBackendAvailable == null -> HostBackendState.UNKNOWN
        ackBackendAvailable -> HostBackendState.AVAILABLE
        ackActiveControllers > 0 -> HostBackendState.UNAVAILABLE
        ackActiveControllers == 0 -> HostBackendState.IDLE
        else -> HostBackendState.UNKNOWN
    }

fun isSatelliteBackendUnavailable(
    capabilitiesBackendUnavailable: Boolean,
    ackBackendAvailable: Boolean?,
    ackActiveControllers: Int,
): Boolean =
    satelliteBackendState(
        capabilitiesBackendUnavailable = capabilitiesBackendUnavailable,
        ackBackendAvailable = ackBackendAvailable,
        ackActiveControllers = ackActiveControllers,
    ) == HostBackendState.UNAVAILABLE

/**
 * Tear-free decoded view of native `Session::heartbeatAck`:
 * - bit 63: present (1 once an enriched ack has landed)
 * - bit 40: backendAvailable (0 or 1)
 * - bits 32..39: activeControllers (u8)
 * - bits 16..31: epoch (u16)
 * - bits 0..15: activeBitmap (u16)
 */
data class HeartbeatAckSnapshot(
    val backendAvailable: Boolean,
    val activeControllers: Int,
    val epoch: Int,
    val activeBitmap: Int,
)

private const val HEARTBEAT_ACK_PRESENT_BIT = Long.MIN_VALUE
private const val HEARTBEAT_ACK_BACKEND_SHIFT = 40
private const val HEARTBEAT_ACK_ACTIVE_SHIFT = 32
private const val HEARTBEAT_ACK_EPOCH_SHIFT = 16
private const val MASK_U8 = 0xFFL
private const val MASK_U16 = 0xFFFFL

fun unpackHeartbeatAck(packed: Long): HeartbeatAckSnapshot? {
    if ((packed and HEARTBEAT_ACK_PRESENT_BIT) == 0L) return null
    return HeartbeatAckSnapshot(
        backendAvailable = ((packed ushr HEARTBEAT_ACK_BACKEND_SHIFT) and 1L) != 0L,
        activeControllers = ((packed ushr HEARTBEAT_ACK_ACTIVE_SHIFT) and MASK_U8).toInt(),
        epoch = ((packed ushr HEARTBEAT_ACK_EPOCH_SHIFT) and MASK_U16).toInt(),
        activeBitmap = (packed and MASK_U16).toInt(),
    )
}
