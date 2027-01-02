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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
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

    private val wakeJobs = ConcurrentHashMap<String, Job>()
    private val _wakingConnectionIds = MutableStateFlow<Set<String>>(emptySet())
    override val wakingConnectionIds: StateFlow<Set<String>> = _wakingConnectionIds.asStateFlow()

    override fun wakePc(
        connectionId: String,
        macAddress: String,
        hostIp: String?,
        reconnect: (String) -> Unit,
        isReachable: (String) -> Boolean,
    ) {
        wakeJobs.remove(connectionId)?.cancel()
        _wakingConnectionIds.update { it + connectionId }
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
        wakeJobs[connectionId] = job
        job.invokeOnCompletion {
            if (wakeJobs.remove(connectionId, job)) {
                _wakingConnectionIds.update { it - connectionId }
            }
        }
        job.start()
    }

    override fun cancel(connectionId: String) {
        wakeJobs.remove(connectionId)?.cancel()
        _wakingConnectionIds.update { it - connectionId }
    }
}
