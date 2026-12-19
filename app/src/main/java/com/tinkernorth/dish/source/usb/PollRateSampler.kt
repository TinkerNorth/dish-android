// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.usb

import android.os.SystemClock
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PollRateSampler
    internal constructor(
        private val registry: PhysicalGamepadRegistry,
        private val scope: CoroutineScope,
        private val native: PhysicalInputNative,
        private val pollRateStore: PollRateStore,
        private val nowMs: () -> Long,
    ) {
        @Inject
        constructor(
            registry: PhysicalGamepadRegistry,
            scope: CoroutineScope,
            native: PhysicalInputNative,
            pollRateStore: PollRateStore,
        ) : this(registry, scope, native, pollRateStore, SystemClock::elapsedRealtime)

        private data class Snapshot(
            val count: Long,
            val elapsedMs: Long,
        )

        private val snapshots = HashMap<Int, Snapshot>()
        private var job: Job? = null

        @OptIn(ExperimentalCoroutinesApi::class)
        fun install() {
            if (job != null) return
            job =
                pollRateStore.hasSubscribers
                    .flatMapLatest(::samplingTicksFor)
                    .onEach(::sampleAll)
                    .launchIn(scope)
        }

        private fun samplingTicksFor(active: Boolean): Flow<Long> {
            snapshots.clear()
            if (!active) return emptyFlow()
            return flow {
                emit(nowMs())
                while (true) {
                    delay(SAMPLE_INTERVAL_MS)
                    emit(nowMs())
                }
            }
        }

        internal fun sampleAll(nowMs: Long) {
            val present = registry.devices.value
            val liveSyntheticIds = HashSet<Int>()
            for ((id, device) in present) {
                if (!device.isUsbSynthetic) continue
                liveSyntheticIds.add(id)
                val count = native.getDeviceUrbCount(id)
                val prev = snapshots[id]
                snapshots[id] = Snapshot(count, nowMs)
                if (prev == null) continue
                pollRateStore.record(
                    id,
                    measuredPollRateHz(count - prev.count, nowMs - prev.elapsedMs),
                )
            }
            snapshots.keys.retainAll(liveSyntheticIds)
            pollRateStore.retainOnly(liveSyntheticIds)
        }

        private companion object {
            const val SAMPLE_INTERVAL_MS = 500L
        }
    }
