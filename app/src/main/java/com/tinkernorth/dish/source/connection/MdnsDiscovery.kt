// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DiscoverySource
import com.tinkernorth.dish.core.model.stableKey
import com.tinkernorth.dish.core.net.LanDiscoverySource
import com.tinkernorth.dish.core.net.normalizeMacAddress
import com.tinkernorth.dish.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MdnsDiscovery
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : LanDiscoverySource {
        override suspend fun discover(timeoutMs: Int): List<DiscoveredServer> =
            withContext(ioDispatcher) {
                val nsd =
                    context.getSystemService(Context.NSD_SERVICE) as? NsdManager
                        ?: return@withContext emptyList()

                // Serialise via channel: NsdManager.resolveService is single-flight on older Android.
                val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)
                val listener = ChannelDiscoveryListener(TAG, found)

                // Many devices drop inbound mDNS multicast in Wi-Fi power-save unless a lock is held.
                val multicastLock = acquireMulticastLock()
                try {
                    try {
                        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
                    } catch (e: IllegalArgumentException) {
                        Log.w(TAG, "discoverServices rejected: ${e.message}")
                        return@withContext emptyList()
                    }

                    val results = LinkedHashMap<String, DiscoveredServer>()
                    try {
                        withTimeoutOrNull(timeoutMs.toLong()) {
                            for (info in found) {
                                val server = resolveOne(nsd, info)
                                if (server != null) {
                                    // Key on the stable id so a satellite that also
                                    // answers the broadcast beacon merges to one row.
                                    results[server.stableKey] = server
                                }
                            }
                        }
                    } finally {
                        // MUST run on cancellation too, or the DiscoveryListener leaks for the process' life.
                        bestEffort { nsd.stopServiceDiscovery(listener) }
                        found.close()
                    }
                    results.values.toList()
                } finally {
                    multicastLock?.let { if (it.isHeld) bestEffort { it.release() } }
                }
            }

        private fun acquireMulticastLock(): WifiManager.MulticastLock? {
            val wifi = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
            return runCatching {
                wifi.createMulticastLock(MULTICAST_LOCK_TAG).apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
        }

        private suspend fun resolveOne(
            nsd: NsdManager,
            info: NsdServiceInfo,
        ): DiscoveredServer? = resolveNsdService(nsd, info)?.let(::toServer)

        private fun toServer(info: NsdServiceInfo): DiscoveredServer? =
            mdnsServiceToServer(
                serviceName = info.serviceName.orEmpty(),
                hostAddress = hostAddress(info),
                srvPort = info.port,
                txt = info.attributes.orEmpty(),
            )

        private companion object {
            const val TAG = "MdnsDiscovery"
            const val SERVICE_TYPE = "_satellite._udp."
            const val MULTICAST_LOCK_TAG = "Dish::Discovery"
        }
    }

internal const val MDNS_DEFAULT_UDP = 9876
internal const val MDNS_DEFAULT_PAIR = 9443
internal const val MDNS_DEFAULT_HTTP = 9443

internal fun mdnsServiceToServer(
    serviceName: String,
    hostAddress: String?,
    srvPort: Int,
    txt: Map<String, ByteArray?>,
): DiscoveredServer? {
    val ip = hostAddress ?: return null
    return DiscoveredServer(
        name = serviceName.ifEmpty { ip },
        ip = ip,
        udpPort = mdnsTxtInt(txt, TXT_UDP) ?: srvPort.takeIf { it > 0 } ?: MDNS_DEFAULT_UDP,
        pairPort = mdnsTxtInt(txt, TXT_PAIR) ?: MDNS_DEFAULT_PAIR,
        httpPort = mdnsTxtInt(txt, TXT_HTTP) ?: MDNS_DEFAULT_HTTP,
        machineId = mdnsTxtString(txt, TXT_MACHINE_ID).orEmpty(),
        macAddress = normalizeMacAddress(mdnsTxtString(txt, TXT_MAC)).orEmpty(),
        source = DiscoverySource.MDNS,
    )
}

internal fun mdnsTxtInt(
    txt: Map<String, ByteArray?>,
    key: String,
): Int? = txt[key]?.let { String(it).trim().toIntOrNull() }

internal fun mdnsTxtString(
    txt: Map<String, ByteArray?>,
    key: String,
): String? = txt[key]?.let { String(it).trim() }?.takeIf { it.isNotEmpty() }

// The TXT record keys a satellite advertises (satellite docs/contract.md §discovery).
private const val TXT_UDP = "udp"
private const val TXT_PAIR = "pair"
private const val TXT_HTTP = "http"
private const val TXT_MACHINE_ID = "mid"
private const val TXT_MAC = "mac"
