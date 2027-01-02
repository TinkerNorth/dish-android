// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.integration

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.SlotBindingStores
import com.tinkernorth.dish.composer.StreamingServiceLiveness
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.SatelliteCatalogRepository
import com.tinkernorth.dish.runtime.StreamingLifecycle
import com.tinkernorth.dish.source.connection.HeartbeatReader
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.store.ControllerTypeStore
import com.tinkernorth.dish.source.store.DimTimeoutStore
import com.tinkernorth.dish.source.store.LeaveBehaviorStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SlotBindingStore
import com.tinkernorth.dish.source.system.PERMISSION
import com.tinkernorth.dish.source.system.isEnforced
import com.tinkernorth.dish.ui.main.MainActivity

/**
 * The app's real @Singleton graph, grabbed once per instrumentation process by
 * bouncing through MainActivity's public injection fields and reflecting the
 * rest off the manager/hub/composer they hold. The suite exercises production
 * wiring, so there is no Hilt test component to ask. Prefs are wiped and the
 * welcome flag set before the first launch so MainActivity does not bounce to
 * setup and startup auto-reconnect has no ghost to chase. On Android 17 the
 * local-network permission is granted first, as a person would have.
 */
object AppSingletons {
    lateinit var satellite: SatelliteConnectionManager
        private set

    lateinit var hub: ConnectionCoordinator
        private set

    lateinit var store: ConnectionStore
        private set

    lateinit var bindingStore: SlotBindingStore
        private set

    lateinit var typeStore: ControllerTypeStore
        private set

    lateinit var catalogRepo: SatelliteCatalogRepository
        private set

    lateinit var hostFeaturesStore: SatelliteHostFeaturesStore
        private set

    lateinit var capabilityComposer: CapabilityComposer
        private set

    lateinit var registry: PhysicalGamepadRegistry
        private set

    lateinit var play: PlayComposer
        private set

    lateinit var leaveBehavior: LeaveBehaviorStore
        private set

    lateinit var dimTimeout: DimTimeoutStore
        private set

    lateinit var streaming: StreamingLifecycle
        private set

    lateinit var heartbeats: HeartbeatReader
        private set

    lateinit var serviceLiveness: StreamingServiceLiveness
        private set

    lateinit var screenController: ScreenController
        private set

    private var grabbed = false

    @Synchronized
    fun grab() {
        if (grabbed) return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Connect UiAutomation before launching Compose activities so AccessibilityManager is
        // already enabled when AndroidComposeView attaches (prevents an API 28 IPC race).
        InstrumentationRegistry.getInstrumentation().uiAutomation
        grantTheLocalNetwork(context)
        context
            .getSharedPreferences("user_preferences", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("onboarding_welcome_completed", true)
            .putLong("donate_pill_dismissed_at", System.currentTimeMillis())
            .commit()
        context
            .getSharedPreferences("connection_store", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity(::captureActivitySingletons)
        }
        leaveBehavior = play.fieldValue("leaveBehavior") as LeaveBehaviorStore
        serviceLiveness = streaming.fieldValue("serviceLiveness") as StreamingServiceLiveness
        store = satellite.fieldValue("store") as ConnectionStore
        val slots = hub.testSlotStores()
        bindingStore = slots.bindings
        typeStore = slots.types
        capabilityComposer =
            satellite.fieldValue("capabilityProvider").let { provider ->
                provider.javaClass
                    .getMethod("get")
                    .invoke(provider) as CapabilityComposer
            }
        // The composer takes the per-host facts as one bundle; the two the tests drive
        // are reached through it.
        val hostFacts = capabilityComposer.fieldValue("hostFacts") as SatelliteHostFacts
        catalogRepo = hostFacts.catalog
        hostFeaturesStore = hostFacts.features
        grabbed = true
    }

    private fun captureActivitySingletons(activity: MainActivity) {
        satellite = activity.eventDeps.satellite
        hub = activity.eventDeps.hub
        registry = activity.chromeDeps.gamepad.gamepadRegistry
        play = activity.chromeDeps.gamepad.play
        dimTimeout = activity.chromeDeps.gamepad.dimTimeoutStore
        streaming = activity.eventDeps.backgroundPlayLedger.fieldValue("streaming") as StreamingLifecycle
        heartbeats = activity.eventDeps.awayMeter.fieldValue("heartbeats") as HeartbeatReader
        screenController = activity.startupDeps.screenController
    }

    // Android 17 asks a person before Dish reaches a host on the local network. Until they agree,
    // the main screen shows that dialog over itself and the reconnects Dish makes on its own wait.
    // The suite stands in for the person who agreed; an older Android has nothing to grant.
    private fun grantTheLocalNetwork(context: Context) {
        if (!isEnforced()) return
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, PERMISSION)
    }

    // Emptied and never filled: the app's next scan replaces this list with what it heard, so a
    // server written here is gone within seconds. A test that needs a PC found on the network has
    // its fake announce itself (FakeSatellite.announce).
    private fun clearFoundServers() {
        val flow = satellite.fieldValue("discoveryController").fieldValue("_discoveredServers")
        flow.javaClass.getMethod("setValue", Any::class.java).invoke(flow, emptyList<DiscoveredServer>())
    }

    fun resetConnections() {
        grab()
        clearFoundServers()
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext
            .getSharedPreferences("user_preferences", Context.MODE_PRIVATE)
            .edit()
            .remove("play_telemetry_hud_enabled")
            .commit()
        screenController.stopAllImmediately()
        // Forget every id the manager knows about, from BOTH the live map and
        // the persisted list: a session that failed before it was remembered,
        // or one a death-retry re-added, would otherwise linger and flake the
        // next test. forget() drops key/pin/row synchronously, removes the
        // connection from the map, and neutralises any pending retry.
        val ids = (satellite.connections.value.keys + store.remembered().map { it.id }).toSet()
        ids.forEach { id -> satellite.forget(id) }
        await(timeoutMs = 5_000) { satellite.connections.value.isEmpty() }
        // Each test spins up a fresh FakeSatellite on 127.0.0.1 with a new self-signed cert.
        // Drop any pin left from an un-remembered loopback probe (e.g. GET /api/catalog) and
        // clear the process-local dropped-pin history so Unpinned.LAST_PIN does not reject the
        // next test's fresh FakeSatellite as a mismatch against an earlier test's cert.
        resetLoopbackPinHistory()
        leaveBehavior.setBehavior(LeaveBehavior.BACKGROUND)
        dimTimeout.setTimeout(DimTimeoutStore.DEFAULT)
        bindingStore.state.value.keys
            .toList()
            .forEach { bindingStore.unbind(it) }
        await(timeoutMs = 5_000) { bindingStore.state.value.isEmpty() && !streaming.run.value.running }
    }

    private fun resetLoopbackPinHistory() {
        val pins = store.satellitePins
        pins.forget("127.0.0.1")
        val lock = pins.fieldValue("lock")
        val dropped = pins.fieldValue("dropped") as MutableMap<*, *>
        synchronized(lock) { dropped.clear() }
    }
}

internal fun await(
    timeoutMs: Long = 25_000,
    condition: () -> Boolean,
): Boolean {
    val startedUptimeMs = SystemClock.uptimeMillis()
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (condition()) return true
        flushLegacyAccessibilityCacheIfDue(startedUptimeMs)
        Thread.sleep(100)
    }
    return condition()
}

// Read to its end, so the command has finished when this returns.
internal fun shell(command: String): String {
    val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().decodeToString().trim() }
}

internal fun ConnectionCoordinator.testSlotStores(): SlotBindingStores = fieldValue("slotStores") as SlotBindingStores

internal fun Any.fieldValue(name: String): Any {
    var cls: Class<*>? = javaClass
    while (cls != null) {
        val field = cls.declaredFields.firstOrNull { it.name == name }
        if (field != null) {
            field.isAccessible = true
            return field.get(this) ?: error("field $name is null on ${javaClass.name}")
        }
        cls = cls.superclass
    }
    error("field $name not found on ${javaClass.name}")
}
