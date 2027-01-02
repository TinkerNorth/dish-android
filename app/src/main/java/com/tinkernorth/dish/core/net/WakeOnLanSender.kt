// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

const val WOL_MAGIC_PACKET_BYTES = 102
const val WOL_PORT_PRIMARY = 9
const val WOL_PORT_ALT = 7

/** Shared Wake-on-LAN reconnect polling budget across all Dish clients (X-14: 90 s). */
const val WOL_POLL_BUDGET_MS = 90_000L
const val WOL_RECONNECT_POLL_MS = 5_000L

/**
 * Builds the IEEE 802.1 Wake-on-LAN magic packet: 6 bytes of 0xFF followed by 16 repetitions of
 * the target 6-byte MAC address (102 bytes total). Returns null if [macAddress] is invalid.
 */
fun buildWakeOnLanPacket(macAddress: String): ByteArray? {
    val normalized = normalizeMacAddress(macAddress) ?: return null
    val octets = normalized.split(':').map { it.toInt(16).toByte() }
    if (octets.size != MAC_OCTET_COUNT) return null
    val packet = ByteArray(WOL_MAGIC_PACKET_BYTES)
    for (i in 0 until SYNC_STREAM_BYTES) {
        packet[i] = 0xFF.toByte()
    }
    var offset = SYNC_STREAM_BYTES
    repeat(MAC_REPETITIONS) {
        for (b in 0 until MAC_OCTET_COUNT) {
            packet[offset++] = octets[b]
        }
    }
    return packet
}

/**
 * Computes the directed /24 IPv4 broadcast address for [hostIp] (e.g. `192.168.1.42` ->
 * `192.168.1.255`) when [hostIp] is a private IPv4 literal, or null otherwise.
 */
fun directedBroadcastForIpv4(hostIp: String?): String? {
    val trimmed = hostIp?.trim()?.takeIf(String::isNotEmpty) ?: return null
    if (!isPrivateHostLiteral(trimmed)) return null
    val octets = parseIpv4Octets(trimmed) ?: return null
    return "${octets[0]}.${octets[1]}.${octets[2]}.255"
}

/**
 * Sends a Wake-on-LAN magic packet over UDP ports 9 and 7 to both the directed subnet broadcast
 * (when a LAN IPv4 address is known) and the global broadcast `255.255.255.255` (D-101).
 */
fun sendWakeOnLan(
    macAddress: String,
    hostIp: String? = null,
): Boolean {
    val payload = buildWakeOnLanPacket(macAddress) ?: return false
    val targets =
        buildList {
            directedBroadcastForIpv4(hostIp)?.let(::add)
            add(GLOBAL_BROADCAST_IPV4)
        }.distinct()
    return runCatching {
        DatagramSocket().use { socket ->
            socket.broadcast = true
            for (target in targets) {
                val addr = InetAddress.getByName(target)
                for (port in WOL_PORTS) {
                    socket.send(DatagramPacket(payload, payload.size, addr, port))
                }
            }
        }
        true
    }.getOrDefault(false)
}

private const val SYNC_STREAM_BYTES = 6
private const val MAC_OCTET_COUNT = 6
private const val MAC_REPETITIONS = 16
private const val GLOBAL_BROADCAST_IPV4 = "255.255.255.255"
private val WOL_PORTS = intArrayOf(WOL_PORT_PRIMARY, WOL_PORT_ALT)
