// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

// Where the streaming service stands with Android: started and not yet in the foreground, in the
// foreground with its notification, or on its way out. Only a service in the foreground posts, so
// nothing it would post can outlive it.
enum class ServicePhase { STARTING, FOREGROUND, STOPPING }

// A refused declaration ends the service the way Stop does, so it is a STOP too.
internal enum class ServiceEvent { PROMOTED, STOP }

internal fun servicePhaseAfter(
    phase: ServicePhase,
    event: ServiceEvent,
): ServicePhase =
    when {
        phase == ServicePhase.STOPPING -> ServicePhase.STOPPING
        event == ServiceEvent.PROMOTED -> ServicePhase.FOREGROUND
        else -> ServicePhase.STOPPING
    }

internal fun postsIn(phase: ServicePhase): Boolean = phase == ServicePhase.FOREGROUND
