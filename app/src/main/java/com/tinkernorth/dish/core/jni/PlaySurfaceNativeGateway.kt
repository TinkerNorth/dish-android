// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.jni

import javax.inject.Inject
import javax.inject.Singleton

/** Narrow native gateway for PlaySurface chord polling, desktop pad snapshots, and session mode. */
interface PlayInterceptNativeGateway {
    fun pollPlayChordAndTimers(nowMs: Long): Int

    fun readDesktopPadSnapshot(out7: IntArray): Boolean

    fun setPlayInterceptFlags(
        active: Boolean,
        desktopMode: Boolean,
        overlayOpen: Boolean,
    )

    fun getPackedSessionMode(handle: Int): Long

    fun sendSessionMode(
        handle: Int,
        modeCode: Int,
        reason: Int,
        flags: Int,
        epoch: Long,
    ): Boolean
}

/** Narrow native gateway for zero-allocation Satellite pointer, touch, pen, keyboard, and text frames. */
interface PlayPointerKeyboardNativeGateway {
    fun sendPointerRel(
        handle: Int,
        dx: Int,
        dy: Int,
        buttons: Int,
        flags: Int,
        wheelV: Int,
        wheelH: Int,
        eventTimeUs: Long,
    ): Boolean

    fun sendPointerLegacy(
        handle: Int,
        flagsAndButtons: Int,
        trackingIds: Int,
        finger0X: Short,
        finger0Y: Short,
        finger1X: Short,
        finger1Y: Short,
        eventTimeMs: Long,
        scrollDelta: Short,
    ): Boolean

    fun sendPointerAbs(
        handle: Int,
        normX: Int,
        normY: Int,
        buttons: Int,
        flags: Int,
        wheelV: Int,
        wheelH: Int,
        seq: Int,
        eventTimeUs: Long,
    ): Boolean

    fun sendTouch(
        handle: Int,
        flags: Int,
        count: Int,
        packedContacts: IntArray,
    ): Boolean

    fun sendPen(
        handle: Int,
        eventTypeAndTool: Int,
        normX: Int,
        normY: Int,
        pressure: Int,
        tiltXDeg: Int,
        tiltYDeg: Int,
        rotationDeg: Int,
        eventTimeUs: Long,
    ): Boolean

    fun sendKeyboard(
        handle: Int,
        hidUsage: Int,
        flags: Int,
        modifiers: Int,
        seq: Int,
        eventTimeUs: Long,
    ): Boolean

    fun sendText(
        handle: Int,
        seq: Int,
        utf8: ByteArray,
    ): Boolean
}

/** Combined native seam eliminating direct `*Native` calls and `UnsatisfiedLinkError` catches in `ui/`. */
interface PlaySurfaceNativeGateway :
    PlayInterceptNativeGateway,
    PlayPointerKeyboardNativeGateway

@Singleton
class DefaultPlaySurfaceNativeGateway
    @Inject
    constructor() : PlaySurfaceNativeGateway {
        override fun pollPlayChordAndTimers(nowMs: Long): Int =
            try {
                PhysicalSlotNative.pollPlayChordAndTimers(nowMs)
            } catch (_: UnsatisfiedLinkError) {
                0
            }

        override fun readDesktopPadSnapshot(out7: IntArray): Boolean =
            try {
                PhysicalSlotNative.readDesktopPadSnapshot(out7)
            } catch (_: UnsatisfiedLinkError) {
                false
            }

        override fun setPlayInterceptFlags(
            active: Boolean,
            desktopMode: Boolean,
            overlayOpen: Boolean,
        ) {
            try {
                PhysicalSlotNative.setPlayInterceptFlags(active, desktopMode, overlayOpen)
            } catch (_: UnsatisfiedLinkError) {
                // Native library is absent in host JVM unit tests.
            }
        }

        override fun getPackedSessionMode(handle: Int): Long =
            try {
                SessionNative.getPackedSessionMode(handle)
            } catch (_: UnsatisfiedLinkError) {
                0L
            }

        override fun sendSessionMode(
            handle: Int,
            modeCode: Int,
            reason: Int,
            flags: Int,
            epoch: Long,
        ): Boolean =
            try {
                SlotReportNative.sendSessionMode(handle, modeCode, reason, flags, epoch)
            } catch (_: UnsatisfiedLinkError) {
                false
            }

        override fun sendPointerRel(
            handle: Int,
            dx: Int,
            dy: Int,
            buttons: Int,
            flags: Int,
            wheelV: Int,
            wheelH: Int,
            eventTimeUs: Long,
        ): Boolean = SlotReportNative.sendPointerRel(handle, dx, dy, buttons, flags, wheelV, wheelH, eventTimeUs)

        override fun sendPointerLegacy(
            handle: Int,
            flagsAndButtons: Int,
            trackingIds: Int,
            finger0X: Short,
            finger0Y: Short,
            finger1X: Short,
            finger1Y: Short,
            eventTimeMs: Long,
            scrollDelta: Short,
        ): Boolean =
            SlotReportNative.sendPointer(
                handle = handle,
                flagsAndButtons = flagsAndButtons,
                trackingIds = trackingIds,
                finger0X = finger0X,
                finger0Y = finger0Y,
                finger1X = finger1X,
                finger1Y = finger1Y,
                eventTimeMs = eventTimeMs,
                scrollDelta = scrollDelta,
            )

        override fun sendPointerAbs(
            handle: Int,
            normX: Int,
            normY: Int,
            buttons: Int,
            flags: Int,
            wheelV: Int,
            wheelH: Int,
            seq: Int,
            eventTimeUs: Long,
        ): Boolean = SlotReportNative.sendPointerAbs(handle, normX, normY, buttons, flags, wheelV, wheelH, seq, eventTimeUs)

        override fun sendTouch(
            handle: Int,
            flags: Int,
            count: Int,
            packedContacts: IntArray,
        ): Boolean = SlotReportNative.sendTouch(handle, flags, count, packedContacts)

        override fun sendPen(
            handle: Int,
            eventTypeAndTool: Int,
            normX: Int,
            normY: Int,
            pressure: Int,
            tiltXDeg: Int,
            tiltYDeg: Int,
            rotationDeg: Int,
            eventTimeUs: Long,
        ): Boolean =
            SlotReportNative.sendPen(
                handle = handle,
                eventTypeAndTool = eventTypeAndTool,
                normX = normX,
                normY = normY,
                pressure = pressure,
                tiltXDeg = tiltXDeg,
                tiltYDeg = tiltYDeg,
                rotationDeg = rotationDeg,
                eventTimeUs = eventTimeUs,
            )

        override fun sendKeyboard(
            handle: Int,
            hidUsage: Int,
            flags: Int,
            modifiers: Int,
            seq: Int,
            eventTimeUs: Long,
        ): Boolean = SlotReportNative.sendKeyboard(handle, hidUsage, flags, modifiers, seq, eventTimeUs)

        override fun sendText(
            handle: Int,
            seq: Int,
            utf8: ByteArray,
        ): Boolean = SlotReportNative.sendText(handle, seq, utf8)
    }
