// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import com.tinkernorth.dish.composer.MicCaptureComposer
import com.tinkernorth.dish.composer.SpeakerPlayoutComposer
import com.tinkernorth.dish.core.diagnostics.WriteVerdict
import com.tinkernorth.dish.core.diagnostics.writeVerdictOf
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.runtime.WakeStateController
import com.tinkernorth.dish.source.audio.PadAudioFacts
import com.tinkernorth.dish.source.audio.PadAudioFactsStore
import com.tinkernorth.dish.source.audio.SpeakerEngine
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.bluetooth.BluetoothLinkType
import com.tinkernorth.dish.source.bluetooth.BluetoothPadLinkReader
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.inputrate.FrameworkInputTimingStore
import com.tinkernorth.dish.source.inputrate.FrameworkTimingSummary
import com.tinkernorth.dish.source.store.FeedbackActivityStore
import com.tinkernorth.dish.source.store.LinkHistoryStore
import com.tinkernorth.dish.source.store.MicMuteStore
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.SatelliteMotionBackendStatusStore
import com.tinkernorth.dish.source.store.StickTestHistoryStore
import com.tinkernorth.dish.source.store.StickTestRecord
import com.tinkernorth.dish.source.store.TestOutcomeStore
import com.tinkernorth.dish.source.system.BluetoothAdapterStateObserver
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import com.tinkernorth.dish.source.system.NetworkStateObserver
import com.tinkernorth.dish.source.system.WifiLinkSource
import com.tinkernorth.dish.source.usb.UsbDescriptorStore
import com.tinkernorth.dish.source.usb.UsbHardwareStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

class RadioSources
    @Inject
    constructor(
        private val wifi: WifiLinkSource,
        private val network: NetworkStateObserver,
        private val wakeState: WakeStateController,
        private val bluetoothAdapter: BluetoothAdapterStateObserver,
        private val bluetoothPermission: BluetoothPermissionStateObserver,
        private val usbDescriptors: UsbDescriptorStore,
    ) {
        fun flow(ticks: Flow<Unit>): Flow<RadioFacts> =
            combine(
                combine(ticks, network.wifiDrops, wakeState.shouldKeepScreenOn) { _, drops, held -> Triple(wifi.read(), drops, held) },
                bluetoothAdapter.state,
                bluetoothPermission.state,
                usbDescriptors.state,
            ) { (link, drops, held), adapter, permission, usb ->
                RadioFacts(
                    wifi = link,
                    wifiDrops = drops,
                    lowLatencyLockHeld = held,
                    bluetoothAdapter = adapter,
                    bluetoothPermission = permission,
                    usb = usb,
                )
            }
    }

class PadSources
    @Inject
    constructor(
        private val registry: PhysicalGamepadRegistry,
        private val native: PhysicalInputNative,
        private val timing: FrameworkInputTimingStore,
        private val bluetoothLink: BluetoothPadLinkReader,
        private val stickHistory: StickTestHistoryStore,
        private val audioFacts: PadAudioFactsStore,
        private val hardware: UsbHardwareStore,
        private val outcomes: TestOutcomeStore,
    ) {
        private val linkTypes = ConcurrentHashMap<Int, BluetoothLinkType>()
        private val serviceUuids = ConcurrentHashMap<Int, List<String>>()

        private data class DirectPadFacts(
            val latency: Map<Int, DeviceLatency>,
            val info: Map<Int, DirectDeviceInfo>,
            val urbErrors: Map<Int, Long>,
            val reportCounts: Map<Int, Long>,
            val lastWrite: Map<Int, WriteVerdict>,
        )

        private data class FrameworkPadFacts(
            val timing: Map<Int, FrameworkTimingSummary>,
            val eventCounts: Map<Int, Long>,
            val linkTypes: Map<Int, BluetoothLinkType>,
            val serviceUuids: Map<Int, List<String>>,
        )

        internal fun flow(ticks: Flow<Unit>): Flow<PadWorld> =
            combine(
                combine(ticks, registry.devices, stickHistory.state, audioFacts.state) { _, devices, history, audio ->
                    padWorldFor(devices, history, audio)
                },
                hardware.state,
                outcomes.state,
            ) { world, enumerated, answers -> world.copy(hardware = enumerated, outcomes = answers) }

        private fun padWorldFor(
            devices: Map<Int, PhysicalGamepadRegistry.Device>,
            history: Map<String, StickTestRecord>,
            audio: Map<Int, PadAudioFacts>,
        ): PadWorld {
            val directDevices = devices.filterValues { it.isUsbSynthetic }
            val direct = directPadFacts(directDevices.keys)
            val framework = frameworkPadFacts(devices.filterValues { !it.isUsbSynthetic })
            linkTypes.keys.retainAll(devices.keys)
            serviceUuids.keys.retainAll(devices.keys)
            return PadWorld(
                deviceLatency = direct.latency,
                deviceInfo = direct.info,
                urbErrors = direct.urbErrors,
                reportCounts = direct.reportCounts + framework.eventCounts,
                frameworkTiming = framework.timing,
                btLinkTypes = framework.linkTypes,
                btServiceUuids = framework.serviceUuids,
                stickHistory = history,
                audio = audio,
                lastWrite = direct.lastWrite,
                micLamps = directDevices.filterValues(::carriesTheMicLamp).keys,
            )
        }

        private fun carriesTheMicLamp(device: PhysicalGamepadRegistry.Device): Boolean =
            native.modelHasMicMuteLed(device.vendorId, device.productId)

        // A Direct pad is read straight from the native poller: its latency and URB counters.
        private fun directPadFacts(ids: Set<Int>): DirectPadFacts {
            val latencyBuf = DoubleArray(DEVICE_LATENCY_FIELDS)
            val infoInts = IntArray(DEVICE_INFO_INTS)
            val infoStrings = arrayOfNulls<String>(DEVICE_INFO_STRINGS)
            return DirectPadFacts(
                latency =
                    ids
                        .mapNotNull { id ->
                            if (native.readDeviceLatency(id, latencyBuf)) {
                                deviceLatencyFromNative(latencyBuf)?.let { id to it }
                            } else {
                                null
                            }
                        }.toMap(),
                info =
                    ids
                        .mapNotNull { id ->
                            infoStrings.fill(null)
                            if (native.readDeviceInfo(id, infoInts, infoStrings)) {
                                deviceInfoFromNative(infoInts, infoStrings)?.let { id to it }
                            } else {
                                null
                            }
                        }.toMap(),
                urbErrors = ids.associateWith { native.getDeviceUrbErrorCount(it) },
                reportCounts = ids.associateWith { native.getDeviceUrbCount(it) },
                lastWrite = ids.mapNotNull { id -> writeVerdictOf(native.lastWriteVerdict(id))?.let { id to it } }.toMap(),
            )
        }

        // A framework pad is read from the event timing store, and a Bluetooth one also carries
        // its link type, looked up once per device and forgotten with it.
        private fun frameworkPadFacts(devices: Map<Int, PhysicalGamepadRegistry.Device>): FrameworkPadFacts {
            val bluetooth = devices.filterValues { it.transport == Transport.Bluetooth }
            return FrameworkPadFacts(
                timing = devices.keys.mapNotNull { id -> timing.summary(id)?.let { id to it } }.toMap(),
                eventCounts = devices.keys.associateWith { native.getDeviceInputEventCount(it) },
                linkTypes = bluetooth.mapValues { (id, device) -> linkTypes.computeIfAbsent(id) { bluetoothLink.linkType(device.name) } },
                serviceUuids = dualUuids(bluetooth),
            )
        }

        // Only a dual-mode bond needs its UUIDs read: the other link types already name the radio.
        private fun dualUuids(bluetooth: Map<Int, PhysicalGamepadRegistry.Device>): Map<Int, List<String>> =
            bluetooth
                .filter { (id, _) -> linkTypes[id] == BluetoothLinkType.DUAL }
                .mapValues { (id, device) -> serviceUuids.computeIfAbsent(id) { bluetoothLink.serviceUuids(device.name) } }
    }

class LinkSources
    @Inject
    constructor(
        private val history: LinkHistoryStore,
        private val feedback: FeedbackActivityStore,
        private val moonlight: MoonlightConnectionManager,
        private val moonlightFacts: MoonlightHostFactsStore,
        private val bluetoothHosts: BluetoothGamepadRegistry,
        private val motionBackend: SatelliteMotionBackendStatusStore,
    ) {
        internal fun flow(ticks: Flow<Unit>): Flow<LinkWorld> =
            combine(
                history.state,
                ticks.map { feedback.snapshot() },
                moonlightSnapshots(ticks),
                combine(bluetoothHosts.states, ticks) { states, _ ->
                    states.mapValues { (id, state) -> BtHostSnapshot(state, bluetoothHosts.reportsSent(id)) }
                },
                motionBackend.state,
                ::LinkWorld,
            )

        @OptIn(ExperimentalCoroutinesApi::class)
        private fun moonlightSnapshots(ticks: Flow<Unit>): Flow<Map<String, MoonlightSnapshot>> =
            moonlight.connections.flatMapLatest { conns -> moonlightSnapshotsFor(conns, ticks) }

        private fun moonlightSnapshotsFor(
            conns: Map<String, MoonlightConnection>,
            ticks: Flow<Unit>,
        ): Flow<Map<String, MoonlightSnapshot>> {
            if (conns.isEmpty()) return flowOf(emptyMap())
            val perHost = conns.map { (id, conn) -> snapshotOf(id, conn, ticks) }
            return combine(perHost) { it.toMap() }
        }

        private fun snapshotOf(
            id: String,
            conn: MoonlightConnection,
            ticks: Flow<Unit>,
        ): Flow<Pair<String, MoonlightSnapshot>> =
            combine(conn.state, conn.pads, moonlightFacts.state, ticks) { state, pads, facts, _ ->
                id to buildMoonlightSnapshot(id, conn, state, pads, facts)
            }

        private fun buildMoonlightSnapshot(
            id: String,
            conn: MoonlightConnection,
            state: com.tinkernorth.dish.source.connection.moonlight.MoonlightSessionState,
            pads: Map<String, com.tinkernorth.dish.source.connection.moonlight.MoonlightPad>,
            facts: Map<String, com.tinkernorth.dish.core.model.MoonlightHostFacts>,
        ): MoonlightSnapshot =
            MoonlightSnapshot(
                state = state,
                rttMs = conn.controlRoundTripMs(),
                pads = pads,
                reportsByNumber = pads.values.associate { it.number to conn.reportsSentFor(it.number) },
                facts = facts[id],
            )
    }

class AudioSources
    @Inject
    constructor(
        private val micPlans: MicCaptureComposer,
        private val micMute: MicMuteStore,
        private val speakerPlans: SpeakerPlayoutComposer,
        private val speaker: SpeakerEngine,
    ) {
        internal fun flow(ticks: Flow<Unit>): Flow<AudioWorld> =
            combine(micPlans.state, micMute.state, speakerPlans.state, ticks) { mic, muted, plan, _ ->
                AudioWorld(
                    micPlan = mic,
                    micMuted = muted,
                    speakerVoices = plan.voices,
                    speakerDrops =
                        plan.voices.values.associate { it.slotId to speaker.droppedSamplesFor(it.sessionHandle, it.controllerIndex) },
                )
            }
    }
