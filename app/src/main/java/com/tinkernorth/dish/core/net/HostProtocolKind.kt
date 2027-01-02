// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

/**
 * Clean protocol seam (D-98) isolating Satellite, Sunshine/Apollo/Vibepollo/Wolf (GameStream),
 * and Punktfunk behind one unified host-protocol model.
 */
enum class HostProtocolKind(
    val wire: String,
) {
    AUTO("auto"),
    SATELLITE("satellite"),
    SUNSHINE_APOLLO("gamestream"),
    PUNKTFUNK("punktfunk"),
}

fun hostProtocolKindOf(wire: String?): HostProtocolKind =
    HostProtocolKind.entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) } ?: HostProtocolKind.AUTO
