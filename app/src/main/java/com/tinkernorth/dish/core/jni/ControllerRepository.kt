// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.jni

import com.tinkernorth.dish.core.model.TouchpadReport
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ControllerRepository
    @Inject
    constructor() {
        fun openSocket(
            ip: String,
            port: Int,
        ): Int = SessionNative.openSocket(ip, port)

        fun closeSocket(handle: Int) {
            SessionNative.closeSocket(handle)
        }

        fun setConnectionParams(
            handle: Int,
            token: ByteArray,
            key: ByteArray,
            protocolVersion: Int,
        ) {
            SessionNative.setConnectionParams(handle, token, key, protocolVersion)
        }

        fun sendReport(
            handle: Int,
            index: Int,
            buttons: Int,
            lt: Int,
            rt: Int,
            lx: Int,
            ly: Int,
            rx: Int,
            ry: Int,
        ) {
            SlotReportNative.sendReport(handle, index, buttons, lt, rt, lx, ly, rx, ry)
        }

        fun sendMicFrame(
            handle: Int,
            index: Int,
            pcmMono: ShortArray,
        ): Boolean = SlotReportNative.sendMicFrame(handle, index, pcmMono)

        fun getPackedHeartbeatAck(handle: Int): Long = SessionNative.getPackedHeartbeatAck(handle)

        fun isPointerRefused(handle: Int): Boolean = SessionNative.isPointerRefused(handle)

        fun setScreenEpoch(
            handle: Int,
            granted: Boolean,
            epoch: Long,
        ) {
            SessionNative.setScreenEpoch(handle, granted, epoch)
        }

        fun getSessionCloseReason(handle: Int): Int = SessionNative.getSessionCloseReason(handle)

        fun getSendCounter(handle: Int): Long = SessionNative.getSendCounter(handle)

        fun readSessionStats(
            handle: Int,
            summaryOut10: DoubleArray,
            recentOut32: DoubleArray? = null,
        ): Int = SessionNative.readSessionStats(handle, summaryOut10, recentOut32)

        fun sessionMessageCounts(handle: Int): LongArray? = SessionNative.sessionMessageCounts(handle)

        fun getSlotSendCount(
            handle: Int,
            controllerIndex: Int,
        ): Long = SlotReportNative.getSlotSendCount(handle, controllerIndex)

        fun getSlotMotionCount(
            handle: Int,
            controllerIndex: Int,
        ): Long = SlotReportNative.getSlotMotionCount(handle, controllerIndex)

        fun sendMotion(
            handle: Int,
            index: Int,
            gyroX: Short,
            gyroY: Short,
            gyroZ: Short,
            accelX: Short,
            accelY: Short,
            accelZ: Short,
            timestampDeltaUs: Int,
        ) {
            SlotReportNative.sendMotion(
                handle,
                index,
                gyroX,
                gyroY,
                gyroZ,
                accelX,
                accelY,
                accelZ,
                timestampDeltaUs,
            )
        }

        fun sendBattery(
            handle: Int,
            index: Int,
            level: Int,
            status: Int,
        ) {
            SlotReportNative.sendBattery(handle, index, level, status)
        }

        fun sendTouchpad(
            handle: Int,
            index: Int,
            report: TouchpadReport,
        ) {
            SlotReportNative.sendTouchpad(
                handle,
                index,
                report.finger0Active,
                report.finger1Active,
                report.buttonPressed,
                report.rightPressed,
                report.middlePressed,
                report.finger0TrackingId,
                report.finger0X,
                report.finger0Y,
                report.finger1TrackingId,
                report.finger1X,
                report.finger1Y,
                report.eventTimeMs,
                report.scrollDelta,
            )
        }

        fun sendPointer(
            handle: Int,
            report: TouchpadReport,
        ) {
            var flags = 0
            if (report.finger0Active) flags = flags or FLAG_F0
            if (report.finger1Active) flags = flags or FLAG_F1
            if (report.buttonPressed) flags = flags or FLAG_LEFT
            if (report.rightPressed) flags = flags or FLAG_RIGHT
            if (report.middlePressed) flags = flags or FLAG_MIDDLE
            val trackingIds =
                (report.finger0TrackingId and BYTE_MASK) or ((report.finger1TrackingId and BYTE_MASK) shl BYTE_SHIFT)
            if (
                !SlotReportNative.sendPointer(
                    handle = handle,
                    flagsAndButtons = flags,
                    trackingIds = trackingIds,
                    finger0X = report.finger0X,
                    finger0Y = report.finger0Y,
                    finger1X = report.finger1X,
                    finger1Y = report.finger1Y,
                    eventTimeMs = report.eventTimeMs,
                    scrollDelta = report.scrollDelta,
                )
            ) {
                return
            }
        }

        fun startHeartbeat(handle: Int) {
            SessionNative.startHeartbeat(handle)
        }

        fun stopHeartbeat(handle: Int) {
            SessionNative.stopHeartbeat(handle)
        }

        fun isConnectionAlive(handle: Int): Boolean = SessionNative.isConnectionAlive(handle)

        fun startReceive(handle: Int) {
            SessionNative.startReceive(handle)
        }

        private companion object {
            const val FLAG_F0 = 0x01
            const val FLAG_F1 = 0x02
            const val FLAG_LEFT = 0x04
            const val FLAG_RIGHT = 0x08
            const val FLAG_MIDDLE = 0x10
            const val BYTE_MASK = 0xFF
            const val BYTE_SHIFT = 8
        }
    }
