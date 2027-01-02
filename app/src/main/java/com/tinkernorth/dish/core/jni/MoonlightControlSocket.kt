// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.jni

import java.util.concurrent.atomic.AtomicInteger

/**
 * Narrow JNI adapter over [MoonlightNative]'s POSIX non-blocking UDP control socket table.
 * Bypasses Android's Java `DatagramDispatcher` / `BlockGuard` check so hot UI-thread inputs
 * (virtual gamepad, touch, pen, mouse, keyboard) send directly on the calling thread without
 * triggering `NetworkOnMainThreadException` or `StrictMode` violations.
 */
class MoonlightControlSocket internal constructor(
    initialHandle: Int,
) : AutoCloseable {
    private val handle = AtomicInteger(initialHandle)

    fun send(
        datagram: ByteArray,
        length: Int,
    ) {
        val h = handle.get()
        if (h <= 0 || length <= 0) return
        val written = MoonlightNative.sendControlSocket(h, datagram, length)
        if (written < 0) return
    }

    fun receiveInto(
        dst: ByteArray,
        timeoutMs: Int,
    ): Int {
        val h = handle.get()
        if (h <= 0) return 0
        return MoonlightNative.receiveControlSocket(h, dst, dst.size, timeoutMs)
    }

    fun wakeup() {
        val h = handle.get()
        if (h > 0) MoonlightNative.wakeControlSocket(h)
    }

    override fun close() {
        val h = handle.getAndSet(0)
        if (h > 0) MoonlightNative.closeControlSocket(h)
    }
}

fun isNativeMoonlightControlSocketAvailable(): Boolean = MoonlightNative.isLoaded()

fun openNativeMoonlightControlSocket(
    addrBytes: ByteArray,
    scopeId: Int,
    port: Int,
): MoonlightControlSocket? {
    if (!MoonlightNative.isLoaded()) return null
    val handle = MoonlightNative.openControlSocket(addrBytes, scopeId, port)
    return if (handle > 0) MoonlightControlSocket(handle) else null
}
