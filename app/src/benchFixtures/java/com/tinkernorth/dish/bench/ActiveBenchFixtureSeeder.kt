// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.bench

import android.content.Intent
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_DUALSENSE
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_DUALSENSE_EDGE
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_SWITCHPRO
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.ControllerApplyDto
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_CURRENT
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
import com.tinkernorth.dish.core.net.moonlight.moonlightHostIdFor
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBt
import com.tinkernorth.dish.repository.RememberedMoonlightRepository
import com.tinkernorth.dish.source.bluetooth.bluetoothConnectionIdFor
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.inputrate.InputRateStore
import com.tinkernorth.dish.source.sensor.BatteryValidator
import com.tinkernorth.dish.source.store.BatteryStatusStore
import com.tinkernorth.dish.source.store.ControllerTypeStore
import com.tinkernorth.dish.source.store.LeaveBehaviorStore
import com.tinkernorth.dish.source.store.OnboardingPreferenceStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SlotBindingStore
import com.tinkernorth.dish.source.system.ConnectionForegroundObserver
import com.tinkernorth.dish.source.usb.PollRateStore
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "BenchFixtureSeeder"

private const val DEFAULT_REALISTIC_CONTROLLERS = 6
private const val DEFAULT_REALISTIC_PCS = 6
private const val DEFAULT_STRESS_CONTROLLERS = 50
private const val DEFAULT_STRESS_PCS = 50

private const val BENCH_DEVICE_ID_BASE = 900_001
private const val BENCH_SAT_MACHINE_PREFIX = "bench-sat-"
private const val BENCH_ML_UNIQUE_PREFIX = "bench-ml-"
private const val BENCH_BT_MAC_PREFIX = "DE:AD:BE:EF:"
private const val BENCH_BT_ID_PREFIX = "bt:DE:AD:BE:EF:"
private const val BENCH_ML_PAIRED_IP_PREFIX = "192.168.251."
private const val BENCH_ML_FOUND_IP_PREFIX = "192.168.252."

// Invalid HTTP port so CatalogPrewarmer's URL(...) fails in pure Java before opening any socket.
private const val BENCH_DISABLED_HTTP_PORT = -2
private const val BENCH_SAT_UDP_PORT = 9876
private const val BENCH_SAT_MAX_CONTROLLERS = 16
private const val BENCH_MAX_LIVE_HOSTS = 2
private const val BENCH_TICK_DEVICE_CAP = 16
private const val BENCH_TICK_BURST_LOW = 50
private const val BENCH_TICK_BURST_HIGH = 60
private const val BENCH_POLL_LOW_HZ = 250
private const val BENCH_POLL_HIGH_HZ = 500
private const val BENCH_BATTERY_BASE_PCT = 70
private const val BENCH_BATTERY_SPAN_PCT = 25
private const val IP_OCTET_START = 10
private const val IP_OCTET_MOD = 240
private const val HEX_RADIX = 16
private const val BYTE_MASK = 0xFF
private const val BYTE_SHIFT = 8

private data class FixtureSpec(
    val mode: String,
    val controllers: Int,
    val pcs: Int,
    val sessionBar: Boolean,
    val tickMs: Long,
)

private data class PadTemplate(
    val name: String,
    val vendorId: Int,
    val productId: Int,
    val hasGyro: Boolean,
    val pollRateHz: Int,
    val transport: Transport,
    val batteryLevel: Int,
    val batteryStatus: Int,
    val controllerType: Int,
)

private val PAD_TEMPLATES =
    listOf(
        PadTemplate(
            name = "DualSense Wireless",
            vendorId = 0x054C,
            productId = 0x0CE6,
            hasGyro = true,
            pollRateHz = 500,
            transport = Transport.Usb,
            batteryLevel = 86,
            batteryStatus = BatteryValidator.STATUS_DISCHARGING,
            controllerType = CONTROLLER_TYPE_DUALSENSE,
        ),
        PadTemplate(
            name = "DualShock 4",
            vendorId = 0x054C,
            productId = 0x09CC,
            hasGyro = true,
            pollRateHz = 250,
            transport = Transport.Usb,
            batteryLevel = 74,
            batteryStatus = BatteryValidator.STATUS_DISCHARGING,
            controllerType = CONTROLLER_TYPE_PLAYSTATION,
        ),
        PadTemplate(
            name = "Xbox Wireless Controller",
            vendorId = 0x045E,
            productId = 0x0B12,
            hasGyro = false,
            pollRateHz = 125,
            transport = Transport.Bluetooth,
            batteryLevel = 62,
            batteryStatus = BatteryValidator.STATUS_DISCHARGING,
            controllerType = CONTROLLER_TYPE_XBOX,
        ),
        PadTemplate(
            name = "Pro Controller",
            vendorId = 0x057E,
            productId = 0x2009,
            hasGyro = true,
            pollRateHz = 125,
            transport = Transport.Bluetooth,
            batteryLevel = 15,
            batteryStatus = BatteryValidator.STATUS_DISCHARGING,
            controllerType = CONTROLLER_TYPE_SWITCHPRO,
        ),
        PadTemplate(
            name = "DualSense Edge",
            vendorId = 0x054C,
            productId = 0x0DF2,
            hasGyro = true,
            pollRateHz = 1000,
            transport = Transport.Usb,
            batteryLevel = 100,
            batteryStatus = BatteryValidator.STATUS_CHARGING,
            controllerType = CONTROLLER_TYPE_DUALSENSE_EDGE,
        ),
    )

private val SATELLITE_NAMES =
    listOf("Gaming PC", "Living Room PC", "Studio Rig", "Den Desktop", "LAN Box")
private val MOONLIGHT_PAIRED_NAMES =
    listOf("Workstation", "Render Node", "Bedroom PC")
private val MOONLIGHT_FOUND_NAMES =
    listOf("Media HTPC", "Guest PC", "Lounge Sunshine")
private val BLUETOOTH_HOST_NAMES =
    listOf("Steam Deck", "ROG Ally X", "Legion Go", "Apple TV")

@Singleton
class BenchFixtureHostStores
    @Inject
    constructor(
        val connectionStore: ConnectionStore,
        val moonlightRepo: RememberedMoonlightRepository,
        val satellite: SatelliteConnectionManager,
        val hostFeatures: SatelliteHostFeaturesStore,
        val foregroundObserver: ConnectionForegroundObserver,
        val leaveBehaviorStore: LeaveBehaviorStore,
    )

@Singleton
class BenchFixturePadStores
    @Inject
    constructor(
        val gamepadRegistry: PhysicalGamepadRegistry,
        val bindingStore: SlotBindingStore,
        val typeStore: ControllerTypeStore,
        val batteryStore: BatteryStatusStore,
        val inputRateStore: InputRateStore,
        val pollRateStore: PollRateStore,
    )

/**
 * Active in-memory benchmark & baseline-profile fixture seeder compiled ONLY into non-release
 * build types (`debug`, `benchmark`, `nonMinifiedRelease`, `benchmarkRelease`).
 */
@Singleton
class ActiveBenchFixtureSeeder
    @Inject
    constructor(
        private val onboarding: OnboardingPreferenceStore,
        private val hosts: BenchFixtureHostStores,
        private val pads: BenchFixturePadStores,
        private val processScope: CoroutineScope,
    ) : BenchFixtureSeeder {
        private var lastAppliedSpec: FixtureSpec? = null
        private var seededDeviceIds: List<Int> = emptyList()
        private var tickJob: Job? = null
        private var lifecycleObserverRegistered = false

        private inner class TickStopObserver : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                stopTickLoop()
            }
        }

        override fun applyFromIntentIfPresent(intent: Intent?): Boolean {
            val spec = parseFixtureSpec(intent) ?: return false
            when {
                spec.mode == BENCH_FIXTURE_STARTUP -> applyStartupFixture(spec)
                spec == lastAppliedSpec -> if (spec.tickMs > 0L) startTickLoop(spec.tickMs, seededDeviceIds)
                else -> applyPopulatedFixture(spec)
            }
            return true
        }

        private fun applyStartupFixture(spec: FixtureSpec) {
            clearBenchFixtures()
            if (!onboarding.state.value.welcomeCompleted) {
                onboarding.markWelcomeCompleted()
            }
            lastAppliedSpec = spec
        }

        private fun applyPopulatedFixture(spec: FixtureSpec) {
            hosts.foregroundObserver.suppressAutoReconnectForFixture()
            if (!onboarding.state.value.welcomeCompleted) {
                onboarding.markWelcomeCompleted()
            }
            clearBenchFixtures()

            val satellites = seedHosts(spec.pcs)
            val deviceIds = seedControllersAndBindings(spec.controllers, satellites)
            seededDeviceIds = deviceIds
            if (spec.sessionBar || spec.tickMs > 0L) {
                seedLiveSessions(satellites, maxLiveHosts = if (spec.mode == BENCH_FIXTURE_STRESS) BENCH_MAX_LIVE_HOSTS else 1)
            }
            if (spec.tickMs > 0L) {
                startTickLoop(spec.tickMs, deviceIds)
            }
            lastAppliedSpec = spec
        }

        private fun clearBenchFixtures() {
            stopTickLoop()
            clearSyntheticLiveSessions()
            clearBenchPads()
            clearBenchHosts()
            seededDeviceIds = emptyList()
        }

        private fun clearBenchPads() {
            val benchDeviceIds =
                pads.gamepadRegistry.devices.value.keys
                    .filter { it >= BENCH_DEVICE_ID_BASE }
            for (deviceId in benchDeviceIds) {
                val slotId = deviceId.toString()
                pads.bindingStore.unbind(slotId)
                pads.batteryStore.clear(slotId)
                pads.pollRateStore.remove(deviceId)
                pads.gamepadRegistry.removeUsbSynthetic(deviceId)
            }
            val virtualTarget = pads.bindingStore.connectionFor(VIRTUAL_SLOT_ID)
            if (virtualTarget != null && isBenchConnectionId(virtualTarget)) {
                pads.bindingStore.unbind(VIRTUAL_SLOT_ID)
                pads.typeStore.clear(virtualTarget, VIRTUAL_SLOT_ID)
            }
            val existingTypeKeys = pads.typeStore.state.value.keys
            for ((connId, slotId) in existingTypeKeys.toList()) {
                if (isBenchConnectionId(connId) || (slotId.toIntOrNull() ?: 0) >= BENCH_DEVICE_ID_BASE) {
                    pads.typeStore.clear(connId, slotId)
                }
            }
        }

        private fun clearBenchHosts() {
            val benchSatellites =
                hosts.connectionStore.remembered().filter { it.machineId.startsWith(BENCH_SAT_MACHINE_PREFIX) }
            for (sat in benchSatellites) {
                hosts.connectionStore.forgetSatellite(sat.id, reachedAt = null)
                hosts.hostFeatures.clearConnection(sat.id)
            }
            val benchBt =
                hosts.connectionStore.rememberedBt().filter { it.id.startsWith(BENCH_BT_ID_PREFIX) }
            for (bt in benchBt) {
                hosts.connectionStore.forgetBt(bt.id)
            }
            val benchMoonlight =
                hosts.moonlightRepo.all().filter {
                    it.uniqueId.startsWith(BENCH_ML_UNIQUE_PREFIX) ||
                        it.address.startsWith(BENCH_ML_PAIRED_IP_PREFIX) ||
                        it.address.startsWith(BENCH_ML_FOUND_IP_PREFIX)
                }
            for (ml in benchMoonlight) {
                hosts.moonlightRepo.remove(ml.id)
            }
        }

        private fun seedHosts(pcCount: Int): List<DiscoveredServer> {
            val satCount = maxOf(1, (pcCount * 2 + 2) / 5)
            val btCount = if (pcCount >= 4) maxOf(1, pcCount / 5) else 0
            val moonlightTotal = (pcCount - satCount - btCount).coerceAtLeast(0)
            val moonlightPairedCount = (moonlightTotal + 1) / 2
            val moonlightFoundCount = moonlightTotal - moonlightPairedCount

            val satellites = seedSatelliteHosts(satCount)
            seedMoonlightHosts(moonlightPairedCount, paired = true)
            seedMoonlightHosts(moonlightFoundCount, paired = false)
            seedBluetoothHosts(btCount)
            return satellites
        }

        private fun seedSatelliteHosts(count: Int): List<DiscoveredServer> {
            val seeded = ArrayList<DiscoveredServer>(count)
            val features = HostFeatureSet.SATELLITE_DEFAULT.copy(hasCatalog = true, protocolVersion = DISH_PROTOCOL_CURRENT)
            for (index in 0 until count) {
                val baseName = SATELLITE_NAMES[index % SATELLITE_NAMES.size]
                val name = if (index < SATELLITE_NAMES.size) baseName else "$baseName ${index + 1}"
                val server =
                    DiscoveredServer(
                        name = name,
                        ip = benchIpv4(thirdOctetBase = 250, index = index),
                        udpPort = BENCH_SAT_UDP_PORT,
                        pairPort = BENCH_DISABLED_HTTP_PORT,
                        httpPort = BENCH_DISABLED_HTTP_PORT,
                        machineId = "$BENCH_SAT_MACHINE_PREFIX${index + 1}",
                    )
                hosts.connectionStore.rememberSatellite(server)
                hosts.hostFeatures.setFeatures(satelliteConnectionIdFor(server), features)
                seeded += server
            }
            return seeded
        }

        private fun seedMoonlightHosts(
            count: Int,
            paired: Boolean,
        ) {
            val names = if (paired) MOONLIGHT_PAIRED_NAMES else MOONLIGHT_FOUND_NAMES
            val thirdOctet = if (paired) 251 else 252
            val prefix = if (paired) "${BENCH_ML_UNIQUE_PREFIX}paired-" else "${BENCH_ML_UNIQUE_PREFIX}found-"
            for (index in 0 until count) {
                val baseName = names[index % names.size]
                val name = if (index < names.size) baseName else "$baseName ${index + 1}"
                val ip = benchIpv4(thirdOctetBase = thirdOctet, index = index)
                val id = moonlightHostIdFor(ip, MoonlightHost.DEFAULT_HTTP_PORT)
                hosts.moonlightRepo.put(
                    RememberedMoonlight(
                        id = id,
                        name = name,
                        address = ip,
                        uniqueId = "$prefix${index + 1}",
                        paired = paired,
                    ),
                )
            }
        }

        private fun seedBluetoothHosts(count: Int) {
            for (index in 0 until count) {
                val baseName = BLUETOOTH_HOST_NAMES[index % BLUETOOTH_HOST_NAMES.size]
                val name = if (index < BLUETOOTH_HOST_NAMES.size) baseName else "$baseName ${index + 1}"
                val mac = benchBtMac(index + 1)
                val profile = if (index % 2 == 0) "Xbox" else "DualShock 4"
                hosts.connectionStore.rememberBt(
                    RememberedBt(
                        id = bluetoothConnectionIdFor(mac),
                        name = name,
                        mac = mac,
                        profileName = profile,
                    ),
                )
            }
        }

        private fun seedControllersAndBindings(
            controllerCount: Int,
            satellites: List<DiscoveredServer>,
        ): List<Int> {
            val satIds = satellites.map(::satelliteConnectionIdFor)
            val primarySatId = satIds.firstOrNull()
            if (primarySatId != null) {
                pads.typeStore.setType(primarySatId, VIRTUAL_SLOT_ID, CONTROLLER_TYPE_XBOX)
                pads.bindingStore.bind(VIRTUAL_SLOT_ID, primarySatId)
            }
            val physicalCount = (controllerCount - 1).coerceAtLeast(0)
            val deviceIds = ArrayList<Int>(physicalCount)
            for (index in 0 until physicalCount) {
                val deviceId = seedSinglePhysicalController(index, satIds)
                deviceIds += deviceId
            }
            return deviceIds
        }

        private fun seedSinglePhysicalController(
            index: Int,
            satIds: List<String>,
        ): Int {
            val template = PAD_TEMPLATES[index % PAD_TEMPLATES.size]
            val deviceId = BENCH_DEVICE_ID_BASE + index
            val slotId = deviceId.toString()
            val name = if (index < PAD_TEMPLATES.size) template.name else "${template.name} #${index + 1}"
            pads.gamepadRegistry.addUsbSynthetic(
                deviceId = deviceId,
                name = name,
                hasGyro = template.hasGyro,
                pollRateHz = template.pollRateHz,
                vendorId = template.vendorId,
                productId = template.productId,
                descriptor = "bench-pad-$deviceId",
                transport = template.transport,
            )
            pads.batteryStore.put(slotId, BatteryValidator.BatterySample(template.batteryLevel, template.batteryStatus))
            pads.pollRateStore.record(deviceId, template.pollRateHz)
            // Keep roughly one in five physical pads unbound so both bound and unbound cards render.
            val shouldBind = satIds.isNotEmpty() && (index + 1) % 5 != 0
            if (shouldBind) {
                val targetSatId = satIds[index % satIds.size]
                pads.typeStore.setType(targetSatId, slotId, template.controllerType)
                pads.bindingStore.bind(slotId, targetSatId)
            }
            return deviceId
        }

        private fun seedLiveSessions(
            satellites: List<DiscoveredServer>,
            maxLiveHosts: Int,
        ) {
            if (satellites.isEmpty()) return
            // Pause on leave so StreamingService releases wake locks and stops immediately after pressHome().
            hosts.leaveBehaviorStore.setBehavior(LeaveBehavior.PAUSE)
            val liveMap = LinkedHashMap<String, SatelliteConnection>()
            for (server in satellites.take(maxLiveHosts)) {
                val conn = buildSyntheticLiveConnection(server) ?: continue
                liveMap[conn.id] = conn
            }
            if (liveMap.isNotEmpty()) {
                val updated = setBackingStateFlow(hosts.satellite, "_connections", liveMap)
                if (!updated) {
                    Log.w(TAG, "Skipped live session-bar fixture: SatelliteConnectionManager._connections unavailable")
                }
            }
        }

        private fun buildSyntheticLiveConnection(server: DiscoveredServer): SatelliteConnection? {
            val connId = satelliteConnectionIdFor(server)
            val conn =
                SatelliteConnection(
                    id = connId,
                    server = server,
                    scope = processScope,
                    controllerRepo = hosts.satellite.controllerRepo,
                )
            conn.noteSessionFacts(
                maxControllers = BENCH_SAT_MAX_CONTROLLERS,
                protocolVersion = DISH_PROTOCOL_CURRENT,
            )
            val desired = desiredSlotTypesFor(connId)
            if (desired.isNotEmpty()) {
                conn.applyDesired(desired)
                val descriptors = conn.desiredDescriptors()
                val applied =
                    descriptors.map { desc ->
                        ControllerApplyDto(
                            ctrlIdx = desc.ctrlIdx,
                            result = ControllerApplyDto.APPLY_OK,
                            appliedType = desc.type,
                        )
                    }
                conn.applyResults(applied, descriptors)
            }
            if (!setBackingStateFlow(conn, "_state", SatelliteSessionState.Live)) {
                return null
            }
            return conn
        }

        private fun desiredSlotTypesFor(connectionId: String): Map<String, Int> {
            val boundSlots = pads.bindingStore.slotsFor(connectionId).take(BENCH_SAT_MAX_CONTROLLERS)
            val types = pads.typeStore.slotTypesFor(connectionId, boundSlots)
            return boundSlots.associateWith { slotId -> types[slotId] ?: CONTROLLER_TYPE_XBOX }
        }

        private fun clearSyntheticLiveSessions() {
            val current = hosts.satellite.connections.value
            val remaining = current.filterKeys { id -> !isBenchConnectionId(id) }
            if (remaining.size != current.size) {
                val updated = setBackingStateFlow(hosts.satellite, "_connections", remaining)
                if (!updated) {
                    Log.w(TAG, "Unable to clear synthetic live sessions from SatelliteConnectionManager")
                }
            }
        }

        private fun startTickLoop(
            tickMs: Long,
            deviceIds: List<Int>,
        ) {
            stopTickLoop()
            ensureLifecycleObserverRegistered()
            val trackedIds = deviceIds.take(BENCH_TICK_DEVICE_CAP)
            tickJob =
                processScope.launch {
                    var tick = 0
                    while (isActive) {
                        emitSyntheticTelemetryTick(tick, trackedIds)
                        tick += 1
                        delay(tickMs)
                    }
                }
        }

        private fun emitSyntheticTelemetryTick(
            tick: Int,
            deviceIds: List<Int>,
        ) {
            val burst = if (tick % 2 == 0) BENCH_TICK_BURST_LOW else BENCH_TICK_BURST_HIGH
            repeat(burst) {
                pads.inputRateStore.recordScreenSample()
                pads.inputRateStore.recordMotionSample(VIRTUAL_SLOT_ID)
            }
            val pollHz = if (tick % 2 == 0) BENCH_POLL_LOW_HZ else BENCH_POLL_HIGH_HZ
            for ((index, deviceId) in deviceIds.withIndex()) {
                pads.pollRateStore.record(deviceId, pollHz)
                val level = BENCH_BATTERY_BASE_PCT + ((tick + index) % BENCH_BATTERY_SPAN_PCT)
                pads.batteryStore.put(
                    deviceId.toString(),
                    BatteryValidator.BatterySample(level, BatteryValidator.STATUS_DISCHARGING),
                )
            }
        }

        private fun stopTickLoop() {
            tickJob?.cancel()
            tickJob = null
        }

        private fun ensureLifecycleObserverRegistered() {
            if (lifecycleObserverRegistered) return
            lifecycleObserverRegistered = true
            ProcessLifecycleOwner.get().lifecycle.addObserver(TickStopObserver())
        }
    }

@Module
@InstallIn(SingletonComponent::class)
abstract class ActiveBenchFixtureModule {
    @Binds
    @ActiveBenchFixture
    @Singleton
    abstract fun bindActiveBenchFixtureSeeder(impl: ActiveBenchFixtureSeeder): BenchFixtureSeeder
}

private fun parseFixtureSpec(intent: Intent?): FixtureSpec? {
    val mode = intent?.getStringExtra(EXTRA_BENCH_FIXTURE)?.takeIf(String::isNotBlank) ?: return null
    return when (mode) {
        BENCH_FIXTURE_STARTUP ->
            FixtureSpec(
                mode = mode,
                controllers = 0,
                pcs = 0,
                sessionBar = false,
                tickMs = 0L,
            )
        BENCH_FIXTURE_REALISTIC ->
            FixtureSpec(
                mode = mode,
                controllers = intent.getIntExtra(EXTRA_BENCH_CONTROLLERS, DEFAULT_REALISTIC_CONTROLLERS).coerceAtLeast(1),
                pcs = intent.getIntExtra(EXTRA_BENCH_PCS, DEFAULT_REALISTIC_PCS).coerceAtLeast(1),
                sessionBar = intent.getBooleanExtra(EXTRA_BENCH_SESSION_BAR, true),
                tickMs = intent.getLongExtra(EXTRA_BENCH_TICK_MS, 0L).coerceAtLeast(0L),
            )
        BENCH_FIXTURE_STRESS ->
            FixtureSpec(
                mode = mode,
                controllers = intent.getIntExtra(EXTRA_BENCH_CONTROLLERS, DEFAULT_STRESS_CONTROLLERS).coerceAtLeast(1),
                pcs = intent.getIntExtra(EXTRA_BENCH_PCS, DEFAULT_STRESS_PCS).coerceAtLeast(1),
                sessionBar = intent.getBooleanExtra(EXTRA_BENCH_SESSION_BAR, false),
                tickMs = intent.getLongExtra(EXTRA_BENCH_TICK_MS, 0L).coerceAtLeast(0L),
            )
        else -> null
    }
}

private fun isBenchConnectionId(connectionId: String): Boolean =
    connectionId.contains(BENCH_SAT_MACHINE_PREFIX) ||
        connectionId.startsWith(BENCH_BT_ID_PREFIX) ||
        connectionId.contains(BENCH_ML_PAIRED_IP_PREFIX) ||
        connectionId.contains(BENCH_ML_FOUND_IP_PREFIX)

private fun benchIpv4(
    thirdOctetBase: Int,
    index: Int,
): String {
    val third = (thirdOctetBase - (index / IP_OCTET_MOD)).coerceAtLeast(1)
    val fourth = IP_OCTET_START + (index % IP_OCTET_MOD)
    return "192.168.$third.$fourth"
}

private fun benchBtMac(index: Int): String {
    val hi = ((index ushr BYTE_SHIFT) and BYTE_MASK).toString(HEX_RADIX).uppercase(Locale.ROOT).padStart(2, '0')
    val lo = (index and BYTE_MASK).toString(HEX_RADIX).uppercase(Locale.ROOT).padStart(2, '0')
    return "$BENCH_BT_MAC_PREFIX$hi:$lo"
}

private fun setBackingStateFlow(
    owner: Any,
    fieldName: String,
    value: Any,
): Boolean {
    val field = owner.javaClass.declaredFields.firstOrNull { it.name == fieldName }
    val setter =
        MutableStateFlow::class.java.methods.firstOrNull { method ->
            method.name == "setValue" && method.parameterTypes.size == 1
        }
    if (field == null || setter == null) return false
    return invokeStateFlowSetter(owner, field, setter, value)
}

private fun invokeStateFlowSetter(
    owner: Any,
    field: Field,
    setter: Method,
    value: Any,
): Boolean =
    try {
        field.isAccessible = true
        val flow = field.get(owner) as? MutableStateFlow<*>
        if (flow != null) {
            val result = setter.invoke(flow, value)
            result == null || result === Unit
        } else {
            false
        }
    } catch (e: ReflectiveOperationException) {
        Log.w(TAG, "Failed to update fixture backing flow ${field.name}", e)
        false
    }
