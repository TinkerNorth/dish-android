// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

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
