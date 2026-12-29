// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import android.util.Log
import com.tinkernorth.dish.core.jni.SessionNative
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DiscoverySource
import com.tinkernorth.dish.core.model.stableKey
import com.tinkernorth.dish.core.net.BinaryHttpReply
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_CURRENT
import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.core.net.LanDiscoverySource
import com.tinkernorth.dish.core.net.SatelliteHttpClient
import com.tinkernorth.dish.core.net.ScreenRoute
import com.tinkernorth.dish.core.net.parseServers
import com.tinkernorth.dish.di.IoDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

internal interface SatelliteBroadcastDiscovery {
    fun resetCancellation()

    fun cancel()

    fun discover(
        port: Int,
        timeoutMs: Int,
    ): String
}

private class JniSatelliteBroadcastDiscovery : SatelliteBroadcastDiscovery {
    override fun resetCancellation() {
        SessionNative.resetDiscoveryCancel()
    }

    override fun cancel() {
        SessionNative.cancelDiscovery()
    }

    override fun discover(
        port: Int,
        timeoutMs: Int,
    ): String = SessionNative.discoverServers(port, timeoutMs)
}

@Singleton
class DiscoveryGateway
    internal constructor(
        private val mdns: LanDiscoverySource,
        private val http: SatelliteHttpClient,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
        private val broadcastDiscovery: SatelliteBroadcastDiscovery,
    ) {
        @Inject
        constructor(
            mdns: LanDiscoverySource,
            http: SatelliteHttpClient,
            @IoDispatcher ioDispatcher: CoroutineDispatcher,
        ) : this(mdns, http, ioDispatcher, JniSatelliteBroadcastDiscovery())

        // Guards ONLY the native+mDNS discovery single-flight. Per-host HTTP is deliberately
        // left off this lock: a hung satellite must not block HTTP to a healthy one.
        private val discoveryMutex = Mutex()

        suspend fun discoverServers(
            port: Int,
            timeoutMs: Int,
        ): List<DiscoveredServer> =
            withContext(ioDispatcher) {
                discoveryMutex.withLock {
                    coroutineScope {
                        val cancelled = AtomicBoolean(false)
                        val finished = AtomicBoolean(false)
                        broadcastDiscovery.resetCancellation()
                        val watcher =
                            launch(start = CoroutineStart.UNDISPATCHED) {
                                suspendCancellableCoroutine<Unit> { cont ->
                                    cont.invokeOnCancellation {
                                        if (!finished.get()) {
                                            cancelled.set(true)
                                            broadcastDiscovery.cancel()
                                        }
                                    }
                                }
                            }
                        try {
                            if (cancelled.get() || !isActive) {
                                throw CancellationException("Discovery cancelled")
                            }
                            val broadcast =
                                async {
                                    if (cancelled.get() || !isActive) {
                                        emptyList()
                                    } else {
                                        parseServers(broadcastDiscovery.discover(port, timeoutMs))
                                    }
                                }
                            val viaMdns = async { mdns.discover(timeoutMs) }
                            val broadcastList = broadcast.await()
                            val mdnsList = viaMdns.await()
                            val merged = mergeDiscovered(broadcastList, mdnsList)
                            Log.i(
                                TAG,
                                "discovery scan: broadcast=${broadcastList.size} " +
                                    "mdns=${mdnsList.size} merged=${merged.size}",
                            )
                            merged
                        } finally {
                            finished.set(true)
                            watcher.cancel()
                        }
                    }
                }
            }

        suspend fun pair(
            ip: String,
            port: Int,
            deviceId: String,
            deviceName: String,
            pin: String,
            clientPin: String = "",
            protocolVersion: Int = DISH_PROTOCOL_CURRENT,
        ): HttpReply =
            withContext(ioDispatcher) {
                http.pair(
                    ip,
                    port,
                    deviceId,
                    deviceName,
                    pin,
                    clientPin,
                    protocolVersion,
                )
            }

        suspend fun pairStatus(
            ip: String,
            port: Int,
            deviceId: String,
        ): HttpReply =
            withContext(ioDispatcher) {
                http.pairStatus(ip, port, deviceId)
            }

        fun setClientIdentity(
            formFactor: String?,
            platform: String?,
        ) {
            http.setClientIdentity(formFactor, platform)
        }

        suspend fun putSession(
            ip: String,
            port: Int,
            deviceId: String,
            deviceName: String,
            hmacProof: String,
            descriptorsJson: String,
            requestMouseControl: Boolean,
            protocolVersion: Int = DISH_PROTOCOL_CURRENT,
            requestScreen: Boolean = false,
        ): HttpReply =
            withContext(ioDispatcher) {
                http.putSession(
                    ip,
                    port,
                    deviceId,
                    deviceName,
                    hmacProof,
                    descriptorsJson,
                    requestMouseControl,
                    protocolVersion,
                    requestScreen,
                )
            }

        suspend fun getSession(
            ip: String,
            port: Int,
            connectionId: String,
            deviceId: String,
            hmacProof: String,
        ): HttpReply =
            withContext(ioDispatcher) {
                http.getSession(ip, port, connectionId, deviceId, hmacProof)
            }

        suspend fun putController(
            ip: String,
            port: Int,
            connectionId: String,
            ctrlIdx: Int,
            deviceId: String,
            hmacProof: String,
            descriptorJson: String,
        ): HttpReply =
            withContext(ioDispatcher) {
                http.putController(
                    ip,
                    port,
                    connectionId,
                    ctrlIdx,
                    deviceId,
                    hmacProof,
                    descriptorJson,
                )
            }

        suspend fun deleteController(
            ip: String,
            port: Int,
            connectionId: String,
            ctrlIdx: Int,
            deviceId: String,
            hmacProof: String,
        ): HttpReply =
            withContext(ioDispatcher) {
                http.deleteController(
                    ip,
                    port,
                    connectionId,
                    ctrlIdx,
                    deviceId,
                    hmacProof,
                )
            }

        suspend fun disconnect(
            ip: String,
            port: Int,
            connectionId: String,
            deviceId: String,
            hmacProof: String,
        ): HttpReply =
            withContext(ioDispatcher) {
                http.disconnect(ip, port, connectionId, deviceId, hmacProof)
            }

        suspend fun unpair(
            ip: String,
            port: Int,
            deviceId: String,
            hmacProof: String,
        ): HttpReply =
            withContext(ioDispatcher) {
                http.unpair(ip, port, deviceId, hmacProof)
            }

        suspend fun catalog(
            ip: String,
            port: Int,
            acceptLanguage: String,
            etag: String?,
        ): HttpReply =
            withContext(ioDispatcher) {
                http.getCatalog(ip, port, acceptLanguage, etag)
            }

        suspend fun serverCapabilities(
            ip: String,
            port: Int,
        ): HttpReply =
            withContext(ioDispatcher) {
                http.getServerCapabilities(ip, port)
            }

        suspend fun probeServerCapabilities(
            ip: String,
            port: Int,
            expectedPin: String? = null,
        ): HttpReply =
            withContext(ioDispatcher) {
                http.probeServerCapabilities(ip, port, expectedPin)
            }

        suspend fun probeCatalog(
            ip: String,
            port: Int,
            acceptLanguage: String,
            etag: String? = null,
            expectedPin: String? = null,
        ): HttpReply =
            withContext(ioDispatcher) {
                http.probeCatalog(ip, port, acceptLanguage, etag, expectedPin)
            }

        suspend fun connectionDiagnostics(
            ip: String,
            port: Int,
            connectionId: String,
            deviceId: String,
            hmacProof: String,
            timeoutMs: Int,
        ): HttpReply =
            withContext(ioDispatcher) {
                http.getConnectionDiagnostics(ip, port, connectionId, deviceId, hmacProof, timeoutMs)
            }

        suspend fun screen(
            ip: String,
            port: Int,
            route: ScreenRoute,
            deviceId: String,
            hmacProof: String,
            acceptLanguage: String,
            body: String? = null,
            etag: String? = null,
        ): HttpReply =
            withContext(ioDispatcher) {
                http.screen(ip, port, route, deviceId, hmacProof, acceptLanguage, body, etag)
            }

        suspend fun screenBytes(
            ip: String,
            port: Int,
            route: ScreenRoute,
            deviceId: String,
            hmacProof: String,
            acceptLanguage: String,
            etag: String? = null,
        ): BinaryHttpReply =
            withContext(ioDispatcher) {
                http.screenBytes(ip, port, route, deviceId, hmacProof, acceptLanguage, etag)
            }

        private companion object {
            const val TAG = "DiscoveryGateway"
        }
    }

internal fun mergeDiscovered(
    broadcast: List<DiscoveredServer>,
    mdns: List<DiscoveredServer>,
): List<DiscoveredServer> {
    val byKey = LinkedHashMap<String, DiscoveredServer>()
    for (server in broadcast) {
        byKey[server.stableKey] = server.copy(source = DiscoverySource.BROADCAST)
    }
    // Snapshotted before any mDNS row lands, so a second mDNS row for the same key is not
    // mistaken for the broadcast path having heard it.
    val heardByBroadcast = byKey.keys.toSet()
    for (server in mdns) {
        val key = server.stableKey
        val heardOnBothPaths = key in heardByBroadcast
        val source = if (heardOnBothPaths) DiscoverySource.BOTH else DiscoverySource.MDNS
        byKey[key] = server.copy(source = source)
    }
    return byKey.values.sortedBy { it.name }
}
