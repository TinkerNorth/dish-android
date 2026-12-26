// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.HostFeatureGrantDto
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.screenGrantOf
import com.tinkernorth.dish.repository.RememberedScreenGrant
import com.tinkernorth.dish.repository.RememberedScreenGrantRepository
import com.tinkernorth.dish.source.store.SatelliteScreenFacts
import com.tinkernorth.dish.source.store.ScreenAccess

/**
 * One connection's hold on the PC's screen: the grant its session PUT got, the grant as a later
 * reconcile read reports it, and the native session told the same, so a heartbeat names the screen
 * epoch only while the grant stands.
 */
class SatelliteScreenSession(
    private val connectionId: String,
    private val controllerRepo: ControllerRepository,
    private val facts: SatelliteScreenFacts,
    private val remembered: RememberedScreenGrantRepository,
) {
    val grant: ScreenGrant get() = facts.grants.accessFor(connectionId)?.grant ?: ScreenGrant.NotAsked

    internal fun begin(
        handle: Int,
        grant: ScreenGrant,
    ) = publish(handle, grant)

    // The reconcile read is where the PC's own switch arrives. A session that never asked is told
    // nothing, and nothing here asks again.
    internal fun adoptView(
        handle: Int,
        answer: HostFeatureGrantDto?,
    ) {
        val before = grant
        val now = screenGrantOf(before.asked, answer)
        if (now != before) publish(handle, now)
    }

    internal fun end(handle: Int) {
        facts.grants.clearConnection(connectionId)
        facts.notices.clearSession(handle)
    }

    // The epoch starts at 0, never read: the PC answers it with a notice, which starts the first read.
    private fun publish(
        handle: Int,
        grant: ScreenGrant,
    ) {
        if (grant.asked) {
            controllerRepo.setScreenEpoch(handle, grant.granted, NEVER_READ)
            remembered.put(RememberedScreenGrant(connectionId, grant.granted, grant.denyReason))
        }
        facts.grants.setAccess(connectionId, ScreenAccess(handle, grant))
    }

    private companion object {
        const val NEVER_READ = 0L
    }
}
