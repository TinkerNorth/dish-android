// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.jni

import com.tinkernorth.dish.core.controllerdb.ServedRows
import com.tinkernorth.dish.repository.TrackpadPick
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PhysicalInputNative
    @Inject
    constructor() {
        // The active controller database's usb rows, which the attach path reads after the
        // compiled tables. Startup and every update only.
        fun setServedModels(rows: ServedRows) =
            ModelTableNative.setServedModels(rows.vendorIds, rows.productIds, rows.parsers, rows.inits, rows.orders, rows.verified)

        fun isKnownFastLaneModel(
            vendorId: Int,
            productId: Int,
        ): Boolean = ModelTableNative.isKnownFastLaneModel(vendorId, productId)

        fun modelHasImu(
            vendorId: Int,
            productId: Int,
        ): Boolean = ModelTableNative.modelHasImu(vendorId, productId)

        fun modelHasRumble(
            vendorId: Int,
            productId: Int,
        ): Boolean = ModelTableNative.modelHasRumble(vendorId, productId)

        fun modelHasLightbar(
            vendorId: Int,
            productId: Int,
        ): Boolean = ModelTableNative.modelHasLightbar(vendorId, productId)

        fun modelHasPlayerLeds(
            vendorId: Int,
            productId: Int,
        ): Boolean = ModelTableNative.modelHasPlayerLeds(vendorId, productId)

        fun modelHasTriggerEffects(
            vendorId: Int,
            productId: Int,
        ): Boolean = ModelTableNative.modelHasTriggerEffects(vendorId, productId)

        fun modelHasMicMuteLed(
            vendorId: Int,
            productId: Int,
        ): Boolean = ModelTableNative.modelHasMicMuteLed(vendorId, productId)

        fun modelHasHapticLanes(
            vendorId: Int,
            productId: Int,
        ): Boolean = ModelTableNative.modelHasHapticLanes(vendorId, productId)

        fun modelHasTriggerRumble(
            vendorId: Int,
            productId: Int,
        ): Boolean = ModelTableNative.modelHasTriggerRumble(vendorId, productId)

        fun modelHasExtendedButtons(
            vendorId: Int,
            productId: Int,
        ): Boolean = ModelTableNative.modelHasExtendedButtons(vendorId, productId)

        fun modelSteamTrackpads(
            vendorId: Int,
            productId: Int,
        ): Int = ModelTableNative.modelSteamTrackpads(vendorId, productId)

        fun modelFrameworkRumbleUnreliable(
            vendorId: Int,
            productId: Int,
        ): Boolean = ModelTableNative.modelFrameworkRumbleUnreliable(vendorId, productId)

        fun modelHasTouchpad(
            vendorId: Int,
            productId: Int,
        ): Boolean = ModelTableNative.modelHasTouchpad(vendorId, productId)

        fun modelExpectsFrameworkGamepad(
            vendorId: Int,
            productId: Int,
        ): Boolean = ModelTableNative.modelExpectsFrameworkGamepad(vendorId, productId)

        fun lookupKnownModelName(
            vendorId: Int,
            productId: Int,
        ): String = ModelTableNative.lookupKnownModelName(vendorId, productId)

        fun setDeviceDeadzones(
            deviceId: Int,
            flatX: Float,
            flatY: Float,
            flatZ: Float,
            flatRZ: Float,
        ) {
            PhysicalSlotNative.setDeviceDeadzones(deviceId, flatX, flatY, flatZ, flatRZ)
        }

        fun setDeviceQuirk(
            deviceId: Int,
            quirk: Int,
        ) {
            PhysicalSlotNative.setDeviceQuirk(deviceId, quirk)
        }

        fun bindPhysicalSlotSatellite(
            deviceId: Int,
            sessionHandle: Int,
            controllerIndex: Int,
        ) {
            PhysicalSlotNative.bindPhysicalSlotSatellite(deviceId, sessionHandle, controllerIndex)
        }

        fun bindPhysicalSlotBluetooth(
            deviceId: Int,
            connectionId: String,
        ) {
            PhysicalSlotNative.bindPhysicalSlotBluetooth(deviceId, connectionId)
        }

        fun bindPhysicalSlotMoonlight(
            deviceId: Int,
            connectionId: String,
            controllerNumber: Int,
        ) {
            PhysicalSlotNative.bindPhysicalSlotMoonlight(deviceId, connectionId, controllerNumber)
        }

        fun unbindPhysicalSlot(deviceId: Int) {
            PhysicalSlotNative.unbindPhysicalSlot(deviceId)
        }

        fun forgetPhysicalDevice(deviceId: Int) {
            PhysicalSlotNative.forgetPhysicalDevice(deviceId)
        }

        fun clearAllPhysicalSlots() {
            PhysicalSlotNative.clearAllPhysicalSlots()
        }

        fun attachUsbDevice(
            fd: Int,
            vendorId: Int,
            productId: Int,
            claim: UsbInterfaceClaim,
        ): Int = UsbDirectNative.attachUsbDevice(fd, vendorId, productId, claim)

        fun detachUsbDevice(syntheticDeviceId: Int) {
            UsbDirectNative.detachUsbDevice(syntheticDeviceId)
        }

        fun setTrackpadPick(
            syntheticDeviceId: Int,
            pick: TrackpadPick,
        ) {
            UsbDirectNative.setTrackpadPick(syntheticDeviceId, pick.ordinal)
        }

        fun sendUsbRumble(
            syntheticDeviceId: Int,
            strong: Int,
            weak: Int,
            durationMs: Int = 0,
        ) {
            UsbDirectNative.sendUsbRumble(syntheticDeviceId, strong, weak, durationMs)
        }

        fun sendUsbTriggerRumble(
            syntheticDeviceId: Int,
            leftMagnitude: Int,
            rightMagnitude: Int,
            durationMs: Int = 0,
        ) {
            UsbDirectNative.sendUsbTriggerRumble(syntheticDeviceId, leftMagnitude, rightMagnitude, durationMs)
        }

        fun sendUsbLightbar(
            syntheticDeviceId: Int,
            r: Int,
            g: Int,
            b: Int,
        ) {
            UsbDirectNative.sendUsbLightbar(syntheticDeviceId, r, g, b)
        }

        fun sendUsbPlayerLeds(
            syntheticDeviceId: Int,
            ledMask: Int,
        ) {
            UsbDirectNative.sendUsbPlayerLeds(syntheticDeviceId, ledMask)
        }

        fun sendUsbTriggerEffects(
            syntheticDeviceId: Int,
            blocks: ByteArray,
        ) {
            UsbDirectNative.sendUsbTriggerEffects(syntheticDeviceId, blocks)
        }

        fun sendUsbMicMuteLed(
            syntheticDeviceId: Int,
            state: Int,
        ) {
            UsbDirectNative.sendUsbMicMuteLed(syntheticDeviceId, state)
        }

        fun attachBlePad(
            vendorId: Int,
            productId: Int,
            inputReportId: Int,
        ): Int = SteamBleNative.attachBlePad(vendorId, productId, inputReportId)

        fun startBlePad(padId: Int): Boolean = SteamBleNative.startBlePad(padId)

        fun detachBlePad(
            padId: Int,
            restore: Boolean,
        ) {
            SteamBleNative.detachBlePad(padId, restore)
        }

        fun processBleReport(
            padId: Int,
            value: ByteArray,
        ) {
            SteamBleNative.processBleReport(padId, value)
        }

        fun getDeviceUrbCount(deviceId: Int): Long = UsbDirectNative.getDeviceUrbCount(deviceId)

        fun getDirectPadBattery(deviceId: Int): Int = UsbDirectNative.getDirectPadBattery(deviceId)

        fun isUsbPadLinked(deviceId: Int): Boolean = UsbDirectNative.isUsbPadLinked(deviceId)

        fun getDeviceMotionCount(deviceId: Int): Long = UsbDirectNative.getDeviceMotionCount(deviceId)

        fun getDeviceInputEventCount(deviceId: Int): Long = PhysicalSlotNative.getDeviceInputEventCount(deviceId)

        fun getDeviceUrbErrorCount(deviceId: Int): Long = UsbDirectNative.getDeviceUrbErrorCount(deviceId)

        fun deviceInfoJson(deviceId: Int): String = UsbDirectNative.deviceInfoJson(deviceId)

        fun lastWriteVerdict(deviceId: Int): LongArray = UsbDirectNative.lastWriteVerdict(deviceId)

        fun armReportCapture(deviceId: Int): Boolean = UsbDirectNative.armReportCapture(deviceId)

        fun capturedReportsJson(deviceId: Int): String = UsbDirectNative.capturedReportsJson(deviceId)

        fun deviceLatencyJson(deviceId: Int): String = UsbDirectNative.deviceLatencyJson(deviceId)

        // Opt-in latency benchmark (stage-1 USB-direct hot path + stage-2 heartbeat RTT).
        fun setHotPathBench(on: Boolean) = InstrumentationNative.setHotPathBench(on)

        fun hotPathBenchJson(reset: Boolean): String = InstrumentationNative.hotPathBenchJson(reset)

        fun setLatencyProbe(on: Boolean) = InstrumentationNative.setLatencyProbe(on)

        fun setInputInspection(on: Boolean) = InstrumentationNative.setInputInspection(on)

        fun deviceStateJson(deviceId: Int): String = PhysicalSlotNative.deviceStateJson(deviceId)

        fun refreshDeviceStates() = InstrumentationNative.refreshDeviceStates()
    }
