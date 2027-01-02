// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import android.util.Log
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DiscoverySource
import com.tinkernorth.dish.core.model.stableKey
import com.tinkernorth.dish.core.net.BinaryHttpReply
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_CURRENT
import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.core.net.LanDiscoverySource
import com.tinkernorth.dish.core.net.SatelliteHttpClient
import com.tinkernorth.dish.core.net.ScreenRoute
import com.tinkernorth.dish.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import javax.inject.Inject
import javax.inject.Singleton

private const val MAX_BEACON_BYTES = 2048
private const val DISCOVERY_POLL_MS = 100
private const val NS_PER_MS = 1_000_000L
private const val MAX_UDP_PORT = 65_535
private const val DEFAULT_UDP_PORT = 9876
private const val DEFAULT_HTTPS_PORT = 9443

private val beaconJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class RawSatelliteBeacon(
    val service: String = "",
    val name: String = "",
    val udpPort: Int = DEFAULT_UDP_PORT,
    val pairPort: Int = DEFAULT_HTTPS_PORT,
    val httpPort: Int = DEFAULT_HTTPS_PORT,
    val machineId: String = "",
    val macAddress: String = "",
)

internal fun decodeSatelliteBeacon(
    payload: String,
    senderIp: String,
): DiscoveredServer? {
    if (senderIp.isEmpty()) return null
    val raw = runCatching { beaconJson.decodeFromString<RawSatelliteBeacon>(payload.trimEnd('\u0000')) }.getOrNull()
    if (raw == null || raw.service != "satellite" || raw.name.isEmpty()) return null
    return DiscoveredServer(
        name = raw.name,
        ip = senderIp,
        udpPort = raw.udpPort,
        pairPort = raw.pairPort,
        httpPort = raw.httpPort,
        machineId = raw.machineId,
        macAddress = raw.macAddress,
        source = DiscoverySource.BROADCAST,
    )
}

internal interface SatelliteBroadcastDiscovery {
    suspend fun discover(
        port: Int,
        timeoutMs: Int,
    ): List<DiscoveredServer>
}

internal class UdpSatelliteBroadcastDiscovery(
    private val onSocketBound: ((Int) -> Unit)? = null,
) : SatelliteBroadcastDiscovery {
    private var bindAddress: InetAddress? = null

    internal constructor(
        bindAddress: InetAddress,
        onSocketBound: ((Int) -> Unit)? = null,
    ) : this(onSocketBound) {
        this.bindAddress = bindAddress
    }

    override suspend fun discover(
        port: Int,
        timeoutMs: Int,
    ): List<DiscoveredServer> {
        if (port !in 0..MAX_UDP_PORT || timeoutMs <= 0) return emptyList()
        val socket = openDiscoverySocket(port) ?: return emptyList()
        onSocketBound?.invoke(socket.localPort)
        // A child Job completes immediately on caller cancellation (unlike parent invokeOnCompletion),
        // closing the socket from the cancelling thread so blocking socket.receive() unblocks at once.
        val cancelWatch = Job(currentCoroutineContext().job)
        cancelWatch.invokeOnCompletion { cause -> if (cause != null) closeQuietly(socket) }
        try {
            val results = receiveBeacons(socket, timeoutMs)
            currentCoroutineContext().ensureActive()
            return results
        } finally {
            cancelWatch.complete()
            closeQuietly(socket)
        }
    }

    private fun openDiscoverySocket(port: Int): DatagramSocket? =
        try {
            val target = bindAddress?.let { InetSocketAddress(it, port) } ?: InetSocketAddress(port)
            DatagramSocket(null).apply {
                reuseAddress = true
                bind(target)
                soTimeout = DISCOVERY_POLL_MS
            }
        } catch (_: IOException) {
            null
        }

    private suspend fun receiveBeacons(
        socket: DatagramSocket,
        timeoutMs: Int,
    ): List<DiscoveredServer> {
        val deadlineNs = System.nanoTime() + timeoutMs.coerceAtLeast(0).toLong() * NS_PER_MS
        val buf = ByteArray(MAX_BEACON_BYTES)
        val packet = DatagramPacket(buf, buf.size)
        val seenIps = LinkedHashSet<String>()
        val results = mutableListOf<DiscoveredServer>()
        while (currentCoroutineContext().isActive && deadlineNs - System.nanoTime() > 0L) {
            packet.length = buf.size
            val received = receivePacket(socket, packet)
            if (received == ReceiveResult.CLOSED) break
            if (received == ReceiveResult.PACKET) {
                recordBeacon(packet, seenIps, results)
            }
        }
        return results
    }

    private fun recordBeacon(
        packet: DatagramPacket,
        seenIps: MutableSet<String>,
        results: MutableList<DiscoveredServer>,
    ) {
        val senderIp = packet.address?.hostAddress.orEmpty()
        if (senderIp.isEmpty() || senderIp in seenIps) return
        val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
        val server = decodeSatelliteBeacon(text, senderIp) ?: return
        if (seenIps.add(senderIp)) results += server
    }

    private fun receivePacket(
        socket: DatagramSocket,
        packet: DatagramPacket,
    ): ReceiveResult =
        try {
            socket.receive(packet)
            ReceiveResult.PACKET
        } catch (_: SocketTimeoutException) {
            ReceiveResult.TIMEOUT
        } catch (_: SocketException) {
            ReceiveResult.CLOSED
        } catch (_: IOException) {
            ReceiveResult.CLOSED
        }

    private fun closeQuietly(socket: DatagramSocket) {
        bestEffort(socket::close)
    }

    private enum class ReceiveResult {
        PACKET,
        TIMEOUT,
        CLOSED,
    }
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
        ) : this(mdns, http, ioDispatcher, UdpSatelliteBroadcastDiscovery())

        // Guards ONLY the broadcast+mDNS discovery single-flight. Per-host HTTP is deliberately
        // left off this lock: a hung satellite must not block HTTP to a healthy one.
        private val discoveryMutex = Mutex()

        suspend fun discoverServers(
            port: Int,
            timeoutMs: Int,
        ): List<DiscoveredServer> =
            withContext(ioDispatcher) {
                discoveryMutex.withLock {
                    coroutineScope {
                        val broadcast = async { broadcastDiscovery.discover(port, timeoutMs) }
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
