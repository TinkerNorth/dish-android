// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.net.HostProtocolKind
import com.tinkernorth.dish.core.net.hostProtocolKindOf
import com.tinkernorth.dish.core.net.normalizeMacAddress
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class HostNetworkPreferences(
    val macByHostId: Map<String, String> = emptyMap(),
    val preferredProtocolByHostId: Map<String, HostProtocolKind> = emptyMap(),
)

/**
 * Stores zero-config auto-learned MAC addresses (for Wake-on-LAN, D-101) and optional per-PC
 * protocol overrides (`Connection Detail › Advanced › Protocol`, D-98).
 */
@Singleton
class RememberedMacStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : AbstractStateSource<HostNetworkPreferences>(
            initialState = loadHostNetworkPreferences(context),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        fun macFor(hostId: String): String? = state.value.macByHostId[hostId]

        fun learnMac(
            hostId: String,
            rawMac: String?,
        ) {
            val normalized = normalizeMacAddress(rawMac) ?: return
            if (state.value.macByHostId[hostId] == normalized) return
            prefs.edit { putString(MAC_PREFIX + hostId, normalized) }
            setState(state.value.copy(macByHostId = state.value.macByHostId + (hostId to normalized)))
        }

        fun setManualMac(
            hostId: String,
            rawMac: String?,
        ): Boolean {
            if (rawMac.isNullOrBlank()) {
                prefs.edit { remove(MAC_PREFIX + hostId) }
                setState(state.value.copy(macByHostId = state.value.macByHostId - hostId))
                return true
            }
            val normalized = normalizeMacAddress(rawMac) ?: return false
            prefs.edit { putString(MAC_PREFIX + hostId, normalized) }
            setState(state.value.copy(macByHostId = state.value.macByHostId + (hostId to normalized)))
            return true
        }

        fun preferredProtocolFor(hostId: String): HostProtocolKind = state.value.preferredProtocolByHostId[hostId] ?: HostProtocolKind.AUTO

        fun setPreferredProtocol(
            hostId: String,
            protocol: HostProtocolKind,
        ) {
            if (protocol == HostProtocolKind.AUTO) {
                prefs.edit { remove(PROTO_PREFIX + hostId) }
                setState(state.value.copy(preferredProtocolByHostId = state.value.preferredProtocolByHostId - hostId))
            } else {
                prefs.edit { putString(PROTO_PREFIX + hostId, protocol.wire) }
                setState(state.value.copy(preferredProtocolByHostId = state.value.preferredProtocolByHostId + (hostId to protocol)))
            }
        }

        fun clearHost(hostId: String) {
            prefs.edit {
                remove(MAC_PREFIX + hostId)
                remove(PROTO_PREFIX + hostId)
            }
            setState(
                state.value.copy(
                    macByHostId = state.value.macByHostId - hostId,
                    preferredProtocolByHostId = state.value.preferredProtocolByHostId - hostId,
                ),
            )
        }

        companion object {
            const val PREFS_NAME = "dish_host_network_prefs"
            const val MAC_PREFIX = "mac:"
            const val PROTO_PREFIX = "proto:"
        }
    }

private fun loadHostNetworkPreferences(context: Context): HostNetworkPreferences {
    val prefs = context.getSharedPreferences(RememberedMacStore.PREFS_NAME, Context.MODE_PRIVATE)
    val macs = LinkedHashMap<String, String>()
    val protos = LinkedHashMap<String, HostProtocolKind>()
    for ((key, value) in prefs.all) {
        val text = value as? String ?: continue
        when {
            key.startsWith(RememberedMacStore.MAC_PREFIX) -> {
                normalizeMacAddress(text)?.let { macs[key.removePrefix(RememberedMacStore.MAC_PREFIX)] = it }
            }
            key.startsWith(RememberedMacStore.PROTO_PREFIX) -> {
                protos[key.removePrefix(RememberedMacStore.PROTO_PREFIX)] = hostProtocolKindOf(text)
            }
        }
    }
    return HostNetworkPreferences(macs, protos)
}
