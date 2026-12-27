// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.bluetooth

import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.core.input.REPORT_SIZE
import com.tinkernorth.dish.core.input.buildHidReport
import com.tinkernorth.dish.core.input.fillHidReport
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBt
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

enum class BtStaleReason {
    KEY_MISSING,
    BOND_REMOVED,
}

@Singleton
class BluetoothGamepadRegistry
    @Inject
    constructor(
        private val store: ConnectionStore,
        private val session: BluetoothHidSession,
    ) {
        data class SlotState(
            val registered: Boolean = false,
            val connected: Boolean = false,
            val connectedName: String? = null,
            val profileName: String? = null,
            val autoReconnecting: Boolean = false,
            val acquiring: Boolean = false,
        )

        private class ActiveBtRoute(
            val connId: String,
            val reportsCounter: AtomicLong,
        )

        private val lock = Any()
        private var activeConnId: String? = null
        private val reportsSent = ConcurrentHashMap<String, AtomicLong>()

        // Published once a host is Connected and cleared on teardown/stop so hot-path report
        // dispatch reads a single volatile reference with zero locks and zero heap allocations.
        @Volatile private var activeRoute: ActiveBtRoute? = null
        private val scratchReport = ThreadLocal.withInitial { ByteArray(REPORT_SIZE) }

        fun reportsSent(connId: String): Long = reportsSent[connId]?.get() ?: 0L

        private val _states = MutableStateFlow<Map<String, SlotState>>(emptyMap())
        val states: StateFlow<Map<String, SlotState>> = _states.asStateFlow()

        private val _errors =
            MutableSharedFlow<String>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val errors: SharedFlow<String> = _errors.asSharedFlow()

        private val _staleBtIds = MutableStateFlow<Map<String, BtStaleReason>>(emptyMap())
        val staleBtIds: StateFlow<Map<String, BtStaleReason>> = _staleBtIds.asStateFlow()

        fun staleReasonFor(id: String): BtStaleReason? = _staleBtIds.value[id]

        // The sessions the person closed (Stop, or Disconnect on the Connections screen), each until
        // its next start: nothing brings a stopped session back before then, so no pad waits for it.
        private val _closedByThePerson = MutableStateFlow<Set<String>>(emptySet())
        val closedByThePerson: StateFlow<Set<String>> = _closedByThePerson.asStateFlow()

        fun markStale(
            id: String,
            reason: BtStaleReason,
        ) {
            _staleBtIds.update { current ->
                val prior = current[id]
                if (prior == reason) return@update current
                // KEY_MISSING is more specific. Don't downgrade to BOND_REMOVED.
                if (prior == BtStaleReason.KEY_MISSING && reason == BtStaleReason.BOND_REMOVED) {
                    return@update current
                }
                current + (id to reason)
            }
        }

        fun clearStale(id: String) {
            _staleBtIds.update { if (id in it) it - id else it }
        }

        init {
            session.addListener(::onSessionState)
        }

        fun state(connId: String): SlotState = _states.value[connId] ?: SlotState()

        fun isConnected(connId: String): Boolean = state(connId).connected

        fun isActive(connId: String): Boolean = synchronized(lock) { activeConnId == connId }

        fun isAutoReconnecting(connId: String): Boolean = state(connId).autoReconnecting

        fun start(
            connId: String,
            profile: GamepadProfile,
            autoConnectMac: String? = null,
        ) {
            synchronized(lock) {
                activeConnId?.takeIf { it != connId }?.let { prior -> _states.update { it - prior } }
                activeConnId = connId
                activeRoute = null
                _closedByThePerson.update { closed -> closed - connId }
                _states.update { map ->
                    map + (
                        connId to
                            SlotState(
                                profileName = profile.profileName,
                                autoReconnecting = autoConnectMac != null,
                                acquiring = true,
                            )
                    )
                }
            }
            session.start(profile, autoConnectMac)
        }

        fun stop(connId: String) {
            val wasActive =
                synchronized(lock) {
                    val active = activeConnId == connId
                    if (active) {
                        activeConnId = null
                        activeRoute = null
                    }
                    _states.update { it - connId }
                    active
                }
            if (wasActive) session.stop()
        }

        // The person's own stop of a session.
        fun disconnect(connId: String) {
            if (connId.startsWith(BLUETOOTH_ID_PREFIX)) {
                _closedByThePerson.update { closed -> closed + connId }
            }
            stop(connId)
        }

        // Stop: the person's stop of every session tracked here.
        fun disconnectAll() = _states.value.keys.forEach(::disconnect)

        fun stopAll() {
            synchronized(lock) {
                activeConnId = null
                activeRoute = null
                _states.value = emptyMap()
            }
            session.stop()
        }

        // Lock-free, zero-allocation hot path: fills a per-thread 14-byte scratch buffer and hands
        // it straight to BluetoothHidSession without taking any lock or allocating a ByteArray.
        fun dispatchHidReport(
            connId: String,
            buttons: Int,
            hat: Int,
            lx: Short,
            ly: Short,
            rx: Short,
            ry: Short,
            lt: Int,
            rt: Int,
        ) {
            val route = activeRoute ?: return
            if (route.connId != connId) return
            val buf = scratchReport.get() ?: return
            fillHidReport(buf, buttons, hat, lx, ly, rx, ry, lt, rt)
            if (session.sendReport(buf)) route.reportsCounter.incrementAndGet()
        }

        fun sendReport(
            connId: String,
            report: ByteArray,
        ) {
            val route = activeRoute ?: return
            if (route.connId != connId) return
            if (session.sendReport(report)) route.reportsCounter.incrementAndGet()
        }

        fun buildReport(
            connId: String,
            buttons: Int,
            hat: Int,
            lx: Short,
            ly: Short,
            rx: Short,
            ry: Short,
            lt: Int,
            rt: Int,
        ): ByteArray? {
            val route = activeRoute ?: return null
            if (route.connId != connId) return null
            return buildHidReport(buttons, hat, lx, ly, rx, ry, lt, rt)
        }

        fun tryAutoReconnect(connId: String): GamepadProfile? {
            val entry = store.rememberedBt().firstOrNull { it.id == connId } ?: return null
            val profile =
                GamepadProfile.entries
                    .firstOrNull { it.profileName == entry.profileName || it.name == entry.profileName }
                    ?: return null
            val current = _states.value[connId]
            // Short-circuit while an acquire is in flight to avoid restarting mid-handshake.
            if (current?.registered == true ||
                current?.connected == true ||
                current?.autoReconnecting == true
            ) {
                return profile
            }
            start(connId, profile, autoConnectMac = entry.mac)
            return profile
        }

        private fun onSessionState(state: BluetoothSessionState) {
            val connId = synchronized(lock) { activeConnId } ?: return
            when (state) {
                is BluetoothSessionState.Idle, is BluetoothSessionState.Failed -> onSessionDown(connId)
                is BluetoothSessionState.Acquiring -> Unit
                is BluetoothSessionState.Registered -> onSessionRegistered(connId)
                is BluetoothSessionState.Connected -> onConnected(connId, state)
            }
            if (state is BluetoothSessionState.Failed) _errors.tryEmit(state.message)
        }

        // Transient pairing keys (bt-pending-*) have no remembered entry and must disappear cleanly
        // when the session drops so no dead Idle/Offline card remains behind.
        private fun onSessionDown(connId: String) {
            synchronized(lock) {
                if (activeConnId == connId) {
                    activeConnId = null
                    activeRoute = null
                }
            }
            val dropTransient =
                connId.startsWith(BLUETOOTH_PENDING_PREFIX) && store.rememberedBt().none { it.id == connId }
            _states.update { map ->
                val cur = map[connId] ?: return@update map
                if (dropTransient) {
                    map - connId
                } else {
                    map + (
                        connId to
                            cur.copy(
                                registered = false,
                                connected = false,
                                connectedName = null,
                                autoReconnecting = false,
                                acquiring = false,
                            )
                    )
                }
            }
        }

        private fun onSessionRegistered(connId: String) {
            synchronized(lock) {
                if (activeConnId == connId) activeRoute = null
            }
            _states.update { map ->
                val cur = map[connId] ?: SlotState()
                map + (
                    connId to
                        cur.copy(
                            registered = true,
                            connected = false,
                            connectedName = null,
                            acquiring = false,
                        )
                )
            }
        }

        private fun onConnected(
            currentId: String,
            state: BluetoothSessionState.Connected,
        ) {
            val stableId = bluetoothConnectionIdFor(state.mac)
            val name = state.name ?: state.mac
            store.rememberBt(
                RememberedBt(
                    id = stableId,
                    name = name,
                    mac = state.mac,
                    profileName = state.profile.profileName,
                ),
            )
            clearStale(stableId)
            synchronized(lock) {
                if (currentId != stableId) activeConnId = stableId
                activeRoute = ActiveBtRoute(stableId, reportsSent.computeIfAbsent(stableId) { AtomicLong() })
                _states.update { map ->
                    val prior = map[currentId] ?: SlotState()
                    val next =
                        prior.copy(
                            registered = true,
                            connected = true,
                            connectedName = name,
                            profileName = state.profile.profileName,
                            autoReconnecting = false,
                            acquiring = false,
                        )
                    (map - currentId) + (stableId to next)
                }
            }
        }
    }

internal const val BLUETOOTH_ID_PREFIX = "bt:"
internal const val BLUETOOTH_PENDING_PREFIX = "bt-pending-"

internal fun isBluetoothSessionId(id: String): Boolean = id.startsWith(BLUETOOTH_ID_PREFIX) || id.startsWith(BLUETOOTH_PENDING_PREFIX)

fun bluetoothConnectionIdFor(mac: String): String = "$BLUETOOTH_ID_PREFIX$mac"
