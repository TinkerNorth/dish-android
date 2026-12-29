// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import java.util.Locale

// The bench measures the full heartbeat round trip; one-way network latency is half of it
// (symmetric-path estimate). The RTT window slides, so the figure answers "now"; the sample
// count travels with it so a barely-seeded window reads as tentative instead of authoritative.
data class LatencyPanel(
    val phonePathP50Ms: Double?,
    val phonePathP99Ms: Double?,
    val pollingJitterP50Ms: Double?,
    val pollingJitterP99Ms: Double?,
    val networkOneWayP50Ms: Double?,
    val rttSamples: Int?,
    val rttHistoryMs: List<Float>,
)

fun latencyPanelFromNative(
    summary: DoubleArray,
    recent: DoubleArray,
    recentCount: Int,
): LatencyPanel? {
    if (recentCount < 0 || summary.size < BENCH_SUMMARY_FIELDS) return null
    return LatencyPanel(
        phonePathP50Ms = percentileMs(summary, BENCH_STAGE1_BASE, P50_OFFSET),
        phonePathP99Ms = percentileMs(summary, BENCH_STAGE1_BASE, P99_OFFSET),
        pollingJitterP50Ms = percentileMs(summary, BENCH_URB_GAP_BASE, P50_OFFSET),
        pollingJitterP99Ms = percentileMs(summary, BENCH_URB_GAP_BASE, P99_OFFSET),
        networkOneWayP50Ms = percentileMs(summary, BENCH_RTT_BASE, P50_OFFSET)?.let { it / 2.0 },
        rttSamples = summary[BENCH_RTT_BASE].toInt(),
        rttHistoryMs = recentRttMs(recent, recentCount),
    )
}

internal fun deviceLatencyFromNative(fields: DoubleArray): DeviceLatency? {
    if (fields.size < DEVICE_LATENCY_FIELDS) return null
    return DeviceLatency(
        samples = fields[0].toInt(),
        stage1P50Ms = percentileMs(fields, 0, P50_OFFSET),
        stage1P99Ms = percentileMs(fields, 0, P99_OFFSET),
        gapP50Ms = percentileMs(fields, PERCENTILE_FIELDS, P50_OFFSET),
        gapP99Ms = percentileMs(fields, PERCENTILE_FIELDS, P99_OFFSET),
    )
}

internal fun deviceInfoFromNative(
    ints: IntArray,
    strings: Array<String?>,
): DirectDeviceInfo? {
    if (ints.size < DEVICE_INFO_INTS || strings.size < DEVICE_INFO_STRINGS) return null
    val fwVersion = ints[3]
    val firmware =
        if (fwVersion >= 0) {
            String.format(Locale.US, "%X.%02X", (fwVersion ushr BYTE_BITS) and BYTE_MASK, fwVersion and BYTE_MASK)
        } else {
            null
        }
    return DirectDeviceInfo(
        model = strings[0].orEmpty(),
        parser = strings[1].orEmpty(),
        init = strings[2].orEmpty(),
        reportBytes = ints[0],
        endpointOut = ints[1] != 0,
        lastUrbStatus = ints[2],
        firmware = firmware,
    )
}

internal fun sessionStatsFromNative(
    summary: DoubleArray,
    recent: DoubleArray,
    recentCount: Int,
): SatelliteSessionStats? {
    if (recentCount < 0 || summary.size < SESSION_STATS_FIELDS) return null
    return SatelliteSessionStats(
        rttP50Ms = percentileMs(summary, 0, P50_OFFSET),
        rttP99Ms = percentileMs(summary, 0, P99_OFFSET),
        rttSamples = summary[0].toInt(),
        rttRecentMs = recentRttMs(recent, recentCount),
        pings = summary[SESSION_PINGS_INDEX].toLong(),
        acks = summary[SESSION_ACKS_INDEX].toLong(),
        missed = summary[SESSION_MISSED_INDEX].toInt(),
    )
}

internal fun messageCountsFromNative(counts: LongArray?): SessionMessageCounts? {
    if (counts == null || counts.size < SESSION_MESSAGE_COUNTS) return null
    val sent = SENT_MESSAGE_NAMES.indices.associate { SENT_MESSAGE_NAMES[it] to counts[it] }
    val received = RECEIVED_MESSAGE_NAMES.indices.associate { RECEIVED_MESSAGE_NAMES[it] to counts[SENT_MESSAGE_NAMES.size + it] }
    return SessionMessageCounts(sent = sent, received = received)
}

private fun percentileMs(
    fields: DoubleArray,
    base: Int,
    offset: Int,
): Double? = if (fields[base] >= 1.0) fields[base + offset] / MICROS_PER_MS else null

// Recent full-RTT samples in ms for the sparkline; empty hides it until two samples exist.
private fun recentRttMs(
    recent: DoubleArray,
    count: Int,
): List<Float> {
    val n = minOf(count, recent.size)
    if (n < 2) return emptyList()
    return List(n) { (recent[it] / MICROS_PER_MS).toFloat() }
}

internal const val MICROS_PER_MS = 1000.0
internal const val PERCENTILE_FIELDS = 7
internal const val BENCH_SUMMARY_FIELDS = 22
internal const val BENCH_RECENT_CAP = 32
internal const val DEVICE_LATENCY_FIELDS = 14
internal const val DEVICE_INFO_INTS = 4
internal const val DEVICE_INFO_STRINGS = 3
internal const val SESSION_STATS_FIELDS = 10
internal const val SESSION_MESSAGE_COUNTS = 14

private const val P50_OFFSET = 2
private const val P99_OFFSET = 4
private const val BENCH_STAGE1_BASE = 1
private const val BENCH_URB_GAP_BASE = 8
private const val BENCH_RTT_BASE = 15
private const val SESSION_PINGS_INDEX = 7
private const val SESSION_ACKS_INDEX = 8
private const val SESSION_MISSED_INDEX = 9
private const val BYTE_BITS = 8
private const val BYTE_MASK = 0xFF

private val SENT_MESSAGE_NAMES = listOf("input", "motion", "battery", "pointer", "mic")
private val RECEIVED_MESSAGE_NAMES =
    listOf(
        "rumble",
        "lightbar",
        "triggerEffects",
        "playerLeds",
        "micLed",
        "speaker",
        "haptic",
        "sessionClose",
        "pointerRefused",
    )
