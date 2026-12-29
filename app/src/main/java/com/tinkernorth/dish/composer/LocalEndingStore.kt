// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure Layer-3 store for client-side local picture endings (`UNKNOWN_APP`, `NO_DECODER`,
 * `NOTHING_PLAYABLE`, `NO_VIEWER`) honoring the 10-minute TTL and next-play reset rules (D-91).
 */
@Singleton
class LocalEndingStore internal constructor(
    private val scope: CoroutineScope,
    private val clockMs: () -> Long,
) {
    @Inject
    constructor(scope: CoroutineScope) : this(scope, System::currentTimeMillis)

    private val _localEndings = MutableStateFlow<Map<String, LocalPictureEnding>>(emptyMap())
    val localEndings: StateFlow<Map<String, LocalPictureEnding>> = _localEndings.asStateFlow()

    private val expiryJobs = ConcurrentHashMap<String, Job>()

    fun activeFor(connectionId: String): EndedViewing? = activeLocalEndingFor(_localEndings.value, connectionId, clockMs())

    fun record(
        connectionId: String,
        reason: EndReason,
        app: String?,
        currentEpoch: Long,
    ) {
        val ending = EndedViewing(reason = reason, what = EndedPart.PICTURE, app = app, epoch = currentEpoch + 1L)
        val entry = LocalPictureEnding(ending = ending, recordedAtMs = clockMs())
        _localEndings.update { it + (connectionId to entry) }
        expiryJobs.remove(connectionId)?.cancel()
        expiryJobs[connectionId] =
            scope.launch {
                delay(LOCAL_ENDING_TTL_MS + 1L)
                _localEndings.update { current ->
                    if (current[connectionId] == entry) current - connectionId else current
                }
            }
    }

    fun clear(connectionId: String) {
        expiryJobs.remove(connectionId)?.cancel()
        if (connectionId !in _localEndings.value) return
        _localEndings.update { it - connectionId }
    }
}
