// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.bench

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import com.tinkernorth.dish.BuildConfig
import com.tinkernorth.dish.core.jni.InstrumentationNative
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class BenchPercentileDto(
    val n: Int,
    val min: Double? = null,
    val p50: Double? = null,
    val p90: Double? = null,
    val p99: Double? = null,
    val max: Double? = null,
    val mean: Double? = null,
)

@Serializable
private data class BenchSnapshotDto(
    val enabled: Boolean,
    @SerialName("stage1_hotpath_us") val stage1: BenchPercentileDto,
    @SerialName("urb_gap_us") val urbGap: BenchPercentileDto,
    @SerialName("rtt_recent_us") val rttRecent: List<Double>,
    @SerialName("rtt_us") val rtt: BenchPercentileDto,
)

/**
 * Debug-only driver for the native hot-path latency benchmark (stage-1 USB-direct +
 * stage-2 heartbeat RTT). Registered only on debuggable builds; never on release.
 *
 * Drive it over adb (no UI):
 *   adb shell am broadcast -a com.tinkernorth.dish.HOTPATH_BENCH -p com.tinkernorth.dish --ez on true
 *   ...play with a USB-direct controller for ~30 s...
 *   adb shell am broadcast -a com.tinkernorth.dish.HOTPATH_BENCH -p com.tinkernorth.dish --ez on false
 *
 * While enabled it logs a JSON snapshot every [LOG_INTERVAL_MS] under tag [TAG];
 * disabling logs a final reset snapshot. Read with:
 *   adb logcat -s DishHotpathBench
 */
object HotPathBenchController {
    // The adb-only switch: a broadcast turns the bench on and off without a UI, which is the
    // whole reason the bench build exists.
    private class BenchToggleReceiver(
        private val scope: CoroutineScope,
    ) : BroadcastReceiver() {
        override fun onReceive(
            context: Context,
            intent: Intent,
        ) {
            if (intent.action != ACTION) return
            val on = intent.getBooleanExtra("on", true)
            if (on) enable(scope) else disable()
        }
    }

    private const val TAG = "DishHotpathBench"
    private const val ACTION = "com.tinkernorth.dish.HOTPATH_BENCH"
    private const val LOG_INTERVAL_MS = 3000L
    private const val SUMMARY_FIELDS = 22
    private const val RECENT_CAP = 32
    private const val STAGE1_BASE = 1
    private const val URB_GAP_BASE = 8
    private const val RTT_BASE = 15

    @OptIn(ExperimentalSerializationApi::class)
    private val benchJson = Json { explicitNulls = false }

    private var logJob: Job? = null

    fun install(
        app: Application,
        scope: CoroutineScope,
    ) {
        if (!BuildConfig.HOTPATH_BENCH) return

        val receiver = BenchToggleReceiver(scope)
        ContextCompat.registerReceiver(
            app,
            receiver,
            IntentFilter(ACTION),
            ContextCompat.RECEIVER_EXPORTED,
        )
        Log.i(TAG, "ready: am broadcast -a $ACTION -p ${app.packageName} --ez on true")
    }

    private fun enable(scope: CoroutineScope) {
        if (logJob?.isActive == true) return
        InstrumentationNative.setHotPathBench(true)
        Log.i(TAG, "enabled; stream a USB-direct controller now")
        logJob =
            scope.launch {
                while (isActive) {
                    delay(LOG_INTERVAL_MS)
                    Log.i(TAG, formatSnapshot(reset = false))
                }
            }
    }

    private fun disable() {
        logJob?.cancel()
        logJob = null
        Log.i(TAG, "final " + formatSnapshot(reset = true))
        InstrumentationNative.setHotPathBench(false)
        Log.i(TAG, "disabled")
    }

    private fun formatSnapshot(reset: Boolean): String {
        val summary = DoubleArray(SUMMARY_FIELDS)
        val recent = DoubleArray(RECENT_CAP)
        val recentCount = InstrumentationNative.readHotPathBench(reset, summary, recent).coerceIn(0, RECENT_CAP)
        val dto =
            BenchSnapshotDto(
                enabled = summary[0] != 0.0,
                stage1 = percentileDto(summary, STAGE1_BASE),
                urbGap = percentileDto(summary, URB_GAP_BASE),
                rttRecent = List(recentCount) { recent[it] },
                rtt = percentileDto(summary, RTT_BASE),
            )
        return benchJson.encodeToString(BenchSnapshotDto.serializer(), dto)
    }

    private fun percentileDto(
        summary: DoubleArray,
        base: Int,
    ): BenchPercentileDto {
        val n = summary[base].toInt()
        if (n <= 0) return BenchPercentileDto(n = 0)
        return BenchPercentileDto(
            n = n,
            min = summary[base + 1],
            p50 = summary[base + 2],
            p90 = summary[base + 3],
            p99 = summary[base + 4],
            max = summary[base + 5],
            mean = summary[base + 6],
        )
    }
}
