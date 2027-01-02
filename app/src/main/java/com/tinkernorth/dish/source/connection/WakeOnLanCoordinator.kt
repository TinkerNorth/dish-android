// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.net.WOL_POLL_BUDGET_MS
import com.tinkernorth.dish.core.net.WOL_RECONNECT_POLL_MS
import com.tinkernorth.dish.core.net.WakeOnLanPort
import com.tinkernorth.dish.core.net.sendWakeOnLan
import com.tinkernorth.dish.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Layer-2 Wake-on-LAN coordinator dispatching magic packets on an injected `@IoDispatcher`
 * and polling reconnect until the PC becomes reachable, cancelled, or the shared 90 s budget expires.
 */
@Singleton
class WakeOnLanCoordinator internal constructor(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val sendPacket: (macAddress: String, hostIp: String?) -> Boolean,
) : WakeOnLanPort {
    @Inject
    constructor(
        scope: CoroutineScope,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(scope, ioDispatcher, ::sendWakeOnLan)

    private val lock = Any()
    private val wakeJobs = LinkedHashMap<String, Job>()
    private val _wakingConnectionIds = MutableStateFlow<Set<String>>(emptySet())
    override val wakingConnectionIds: StateFlow<Set<String>> = _wakingConnectionIds.asStateFlow()

    override fun wakePc(
        connectionId: String,
        macAddress: String,
        hostIp: String?,
        reconnect: (String) -> Unit,
        isReachable: (String) -> Boolean,
    ) {
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val sent = withContext(ioDispatcher) { sendPacket(macAddress, hostIp) }
                if (!sent) return@launch
                var elapsedMs = 0L
                while (elapsedMs < WOL_POLL_BUDGET_MS) {
                    reconnect(connectionId)
                    delay(WOL_RECONNECT_POLL_MS)
                    elapsedMs += WOL_RECONNECT_POLL_MS
                    if (isReachable(connectionId)) break
                }
            }
        val prior =
            synchronized(lock) {
                val previous = wakeJobs.put(connectionId, job)
                _wakingConnectionIds.value = wakeJobs.keys.toSet()
                previous
            }
        prior?.cancel()
        job.invokeOnCompletion {
            synchronized(lock) {
                if (wakeJobs[connectionId] === job) {
                    wakeJobs.remove(connectionId)
                    _wakingConnectionIds.value = wakeJobs.keys.toSet()
                }
            }
        }
        job.start()
    }

    override fun cancel(connectionId: String) {
        val prior =
            synchronized(lock) {
                val removed = wakeJobs.remove(connectionId)
                if (removed != null) {
                    _wakingConnectionIds.value = wakeJobs.keys.toSet()
                }
                removed
            }
        prior?.cancel()
    }
}
