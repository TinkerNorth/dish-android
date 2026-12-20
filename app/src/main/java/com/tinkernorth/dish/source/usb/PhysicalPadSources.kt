// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.usb

import com.tinkernorth.dish.core.controllerdb.ActiveControllerDb
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.source.bluetooth.SteamBleManager
import com.tinkernorth.dish.source.controllerdb.ControllerDbUpdater
import com.tinkernorth.dish.source.store.UsbPathPreferenceStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * The physical-pad side a screen reads as one: the registry of pads the framework or USB
 * Direct sees, the native model tables that say what each model can do, the USB manager
 * that claims and releases them, the remembered USB path choice, the manager of the Steam
 * Controllers paired over Bluetooth LE, and the active controller-database state.
 */
class PhysicalPadSources
    internal constructor(
        val registry: PhysicalGamepadRegistry,
        val native: PhysicalInputNative,
        val usb: UsbGamepadManager,
        val pathPrefs: UsbPathPreferenceStore,
        val steamBle: SteamBleManager,
        val controllerDbActive: StateFlow<ActiveControllerDb?> = MutableStateFlow(null),
    ) {
        @Inject
        constructor(
            registry: PhysicalGamepadRegistry,
            native: PhysicalInputNative,
            usb: UsbGamepadManager,
            pathPrefs: UsbPathPreferenceStore,
            steamBle: SteamBleManager,
            controllerDb: ControllerDbUpdater,
        ) : this(registry, native, usb, pathPrefs, steamBle, controllerDb.active)
    }
