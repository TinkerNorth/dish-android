// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.google.android.material.button.MaterialButton
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_DUALSENSE
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.inputrate.SlotInputRates
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.ui.connections.BluetoothListAdapter
import com.tinkernorth.dish.ui.connections.BluetoothRow
import com.tinkernorth.dish.ui.connections.BluetoothRowListener
import com.tinkernorth.dish.ui.connections.BtRowUi
import com.tinkernorth.dish.ui.connections.ConnectionsActivity
import com.tinkernorth.dish.ui.connections.SatelliteListAdapter
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.connections.SatelliteRowListener
import com.tinkernorth.dish.ui.main.BatteryUi
import com.tinkernorth.dish.ui.main.ConfigureBindingsActivity
import com.tinkernorth.dish.ui.main.ControllerAdapter
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.ControllerSlot
import com.tinkernorth.dish.ui.main.InputPathMode
import com.tinkernorth.dish.ui.main.MainActivity
import com.tinkernorth.dish.ui.main.PathCapabilities
import com.tinkernorth.dish.ui.main.PathCard
import com.tinkernorth.dish.ui.main.PathRisk
import com.tinkernorth.dish.ui.main.PointerSlotUi
import com.tinkernorth.dish.ui.main.SlotActionListener
import com.tinkernorth.dish.ui.main.SlotAssignment
import com.tinkernorth.dish.ui.main.SlotInputType
import com.tinkernorth.dish.ui.main.VIRTUAL_SLOT_ID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class CardsIntegrationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private var fake: FakeSatellite? = null

    @Before
    fun setUp() {
        AppSingletons.resetConnections()
    }

    @After
    fun tearDown() {
        AppSingletons.resetConnections()
        fake?.close()
        fake = null
    }

    @Test
    fun unboundVirtualControllerCard_showsPlaceholdersBindButtonAndAddControllerCard() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val notBound = context.getString(R.string.binding_card_not_bound)
            val notSet = context.getString(R.string.card_value_not_set)
            val notStreaming = context.getString(R.string.card_value_not_streaming)
            val bindLabel = context.getString(R.string.card_action_bind)

            assertTrue(
                "controller card should render unbound state",
                await {
                    readFrom(scenario) { activity ->
                        val sends = activity.findViewById<TextView>(R.id.tvSendsToValue)?.text?.toString()
                        val bind = activity.findViewById<MaterialButton>(R.id.btnPrimaryFilled)
                        sends == notBound && bind?.isVisible == true && bind.text.toString() == bindLabel
                    }
                },
            )

            scenario.onActivity { activity ->
                assertEquals(notSet, activity.findViewById<TextView>(R.id.tvEmulateValue).text.toString())
                assertEquals(notStreaming, activity.findViewById<TextView>(R.id.tvRatesEmpty).text.toString())
                assertFalse(activity.findViewById<View>(R.id.btnConfigure).isVisible)
                assertNotNull(activity.findViewById<View>(R.id.cardAddController))
                assertNotNull(activity.findViewById<View>(R.id.btnAddController))
            }
        }
    }

    @Test
    fun boundVirtualControllerCard_showsStreamingFactsAndOpensConfigureBindings() {
        val satellite = FakeSatellite().also { fake = it }
        val server = satellite.server(name = "Living Room PC")
        val id = satelliteConnectionIdFor(server)
        AppSingletons.satellite.pairWithPin(server, "1234")
        assertTrue(
            await {
                AppSingletons.satellite
                    .get(id)
                    ?.state
                    ?.value == SatelliteSessionState.Live
            },
        )
        assertTrue(AppSingletons.hub.bind(VIRTUAL_SLOT_ID, id, CONTROLLER_TYPE_XBOX))

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val streaming = context.getString(R.string.card_status_streaming)
            val openGamepad = context.getString(R.string.card_action_open_gamepad)

            assertTrue(
                "bound controller card should show streaming status and Open gamepad",
                await {
                    readFrom(scenario) { activity ->
                        val status = activity.findViewById<TextView>(R.id.tvStatusWords)?.text?.toString()
                        val sends =
                            activity
                                .findViewById<TextView>(R.id.tvSendsToValue)
                                ?.text
                                ?.toString()
                                .orEmpty()
                        val tonal = activity.findViewById<MaterialButton>(R.id.btnPrimaryTonal)
                        val configure = activity.findViewById<View>(R.id.btnConfigure)
                        status == streaming &&
                            sends.contains("Living Room PC") &&
                            tonal?.isVisible == true &&
                            tonal.text.toString() == openGamepad &&
                            configure?.isVisible == true
                    }
                },
            )

            scenario.onActivity { it.findViewById<View>(R.id.btnConfigure).performClick() }
            assertTrue(
                "Configure icon should open ConfigureBindingsActivity",
                await { resumedActivities().any { it is ConfigureBindingsActivity } },
            )
            finishResumed(ConfigureBindingsActivity::class.java)
        }
    }

    @Test
    fun satellitePcCard_transitionsBetweenLiveStoppedAndReconnectedOnConnectionsScreen() {
        val satellite = FakeSatellite().also { fake = it }
        val server = satellite.server(name = "Desk PC")
        val id = satelliteConnectionIdFor(server)
        AppSingletons.satellite.pairWithPin(server, "1234")
        assertTrue(
            await {
                AppSingletons.satellite
                    .get(id)
                    ?.state
                    ?.value == SatelliteSessionState.Live
            },
        )

        ActivityScenario.launch(ConnectionsActivity::class.java).use { scenario ->
            val openMouse = context.getString(R.string.card_action_open_mouse)
            val connectLabel = context.getString(R.string.pc_action_connect)
            val readyStatus = context.getString(R.string.pc_status_ready)

            assertTrue(
                "live satellite PC card should show host name and enabled Open mouse",
                await {
                    readFrom(scenario) { activity ->
                        val title = activity.findViewById<TextView>(R.id.tvRowTitle)?.text?.toString()
                        val tonal = activity.findViewById<MaterialButton>(R.id.btnPcActionTonal)
                        title == "Desk PC" && tonal?.isVisible == true && tonal.isEnabled && tonal.text.toString() == openMouse
                    }
                },
            )

            AppSingletons.satellite.disconnect(id)

            assertTrue(
                "stopped satellite PC card should show Ready and enabled Connect",
                await {
                    readFrom(scenario) { activity ->
                        val status = activity.findViewById<TextView>(R.id.tvPcStatusWords)?.text?.toString()
                        val filled = activity.findViewById<MaterialButton>(R.id.btnPcActionFilled)
                        status == readyStatus && filled?.isVisible == true && filled.isEnabled && filled.text.toString() == connectLabel
                    }
                },
            )

            scenario.onActivity { it.findViewById<View>(R.id.btnPcActionFilled).performClick() }

            assertTrue(
                "tapping Connect should bring the satellite back to Live",
                await {
                    AppSingletons.satellite
                        .get(id)
                        ?.state
                        ?.value == SatelliteSessionState.Live
                },
            )
            assertTrue(
                "reconnected satellite PC card should restore enabled Open mouse",
                await {
                    readFrom(scenario) { activity ->
                        val tonal = activity.findViewById<MaterialButton>(R.id.btnPcActionTonal)
                        tonal?.isVisible == true && tonal.isEnabled && tonal.text.toString() == openMouse
                    }
                },
            )
        }
    }

    @Test
    fun controllerCardsAcrossStates_measureIdenticalHeightOnEveryFontScaleTier() {
        val streamingRow = sampleStreamingControllerRow()
        val escalatedRow = sampleEscalatedControllerRow()

        for (scale in FONT_SCALES) {
            val (streamingHeight, escalatedHeight, hasTile) =
                measureControllerPairAtScale(scale, streamingRow, escalatedRow)
            assertEquals(
                "controller cards must share identical fixed-box height at fontScale=$scale",
                streamingHeight,
                escalatedHeight,
            )
            assertEquals(
                "glyph tile should be omitted only on the large two-line tier at fontScale=$scale",
                scale < TWO_LINE_FONT_SCALE,
                hasTile,
            )
        }
    }

    @Test
    fun pcCardsAcrossStates_measureIdenticalHeightOnEveryFontScaleTier() {
        val liveSat = sampleLiveSatelliteRow()
        val offlineSat = sampleOfflineSatelliteRow()
        val onlineBt = sampleOnlineBluetoothRow()

        for (scale in FONT_SCALES) {
            val heights = measurePcTripleAtScale(scale, liveSat, offlineSat, onlineBt)
            assertEquals(
                "live and offline satellite PC cards must share height at fontScale=$scale",
                heights.liveSat,
                heights.offlineSat,
            )
            assertEquals(
                "satellite and actionless Bluetooth PC cards must share height at fontScale=$scale",
                heights.liveSat,
                heights.onlineBt,
            )
            assertEquals(
                "PC glyph tile should be omitted only on the large two-line tier at fontScale=$scale",
                scale < TWO_LINE_FONT_SCALE,
                heights.hasTile,
            )
        }
    }

    private fun measureControllerPairAtScale(
        fontScale: Float,
        first: ControllerRow,
        second: ControllerRow,
    ): Triple<Int, Int, Boolean> {
        val result = AtomicReference<Triple<Int, Int, Boolean>>()
        instrumentation.runOnMainSync {
            val themed = themedContextAtFontScale(fontScale)
            val parent = FrameLayout(themed)
            val widthPx = (CARD_WIDTH_DP * themed.resources.displayMetrics.density).toInt()
            val adapter = ControllerAdapter(noopSlotListener())
            adapter.submitList(listOf(first, second))

            val vhA = adapter.onCreateViewHolder(parent, 0)
            adapter.onBindViewHolder(vhA, 0)
            val heightA = measureHeight(vhA.itemView, widthPx)

            val vhB = adapter.onCreateViewHolder(parent, 0)
            adapter.onBindViewHolder(vhB, 1)
            val heightB = measureHeight(vhB.itemView, widthPx)

            val hasTile = vhA.itemView.findViewById<View>(R.id.ivControllerIcon) != null
            result.set(Triple(heightA, heightB, hasTile))
        }
        return result.get()
    }

    private data class PcHeights(
        val liveSat: Int,
        val offlineSat: Int,
        val onlineBt: Int,
        val hasTile: Boolean,
    )

    private fun measurePcTripleAtScale(
        fontScale: Float,
        liveSat: SatelliteRow.Known,
        offlineSat: SatelliteRow.Known,
        onlineBt: BluetoothRow.Item,
    ): PcHeights {
        val result = AtomicReference<PcHeights>()
        instrumentation.runOnMainSync {
            val themed = themedContextAtFontScale(fontScale)
            val parent = FrameLayout(themed)
            val widthPx = (CARD_WIDTH_DP * themed.resources.displayMetrics.density).toInt()

            val satAdapter = SatelliteListAdapter(noopSatelliteListener())
            satAdapter.submitList(listOf(liveSat, offlineSat))

            val vhLive = satAdapter.onCreateViewHolder(parent, satAdapter.getItemViewType(0))
            satAdapter.onBindViewHolder(vhLive, 0)
            val liveHeight = measureHeight(vhLive.itemView, widthPx)

            val vhOffline = satAdapter.onCreateViewHolder(parent, satAdapter.getItemViewType(1))
            satAdapter.onBindViewHolder(vhOffline, 1)
            val offlineHeight = measureHeight(vhOffline.itemView, widthPx)

            val btAdapter = BluetoothListAdapter(noopBluetoothListener())
            btAdapter.submitList(listOf(onlineBt))
            val vhBt = btAdapter.onCreateViewHolder(parent, btAdapter.getItemViewType(0))
            btAdapter.onBindViewHolder(vhBt, 0)
            val btHeight = measureHeight(vhBt.itemView, widthPx)

            val hasTile = vhLive.itemView.findViewById<View>(R.id.ivRowGlyph) != null
            if (!hasTile) {
                assertNull(vhBt.itemView.findViewById<View>(R.id.ivRowGlyph))
            }
            result.set(PcHeights(liveHeight, offlineHeight, btHeight, hasTile))
        }
        return result.get()
    }

    private fun themedContextAtFontScale(fontScale: Float): Context {
        val config = Configuration(context.resources.configuration).apply { this.fontScale = fontScale }
        return ContextThemeWrapper(context.createConfigurationContext(config), R.style.Theme_Dish)
    }

    private fun measureHeight(
        view: View,
        widthPx: Int,
    ): Int {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        return view.measuredHeight
    }

    private fun sampleStreamingControllerRow(): ControllerRow {
        val host =
            ConnectionSummary(
                id = "sat-1",
                kind = ConnectionKind.SATELLITE,
                label = "Living Room PC",
                detail = "192.168.1.40:5555",
                live = LinkState.Connected,
                boundSlotIds = listOf("pad-1"),
                satelliteControllerTypes = mapOf("pad-1" to CONTROLLER_TYPE_DUALSENSE),
            )
        return ControllerRow(
            slot =
                ControllerSlot(
                    id = "pad-1",
                    inputType = SlotInputType.PHYSICAL,
                    name = "DualSense",
                    physicalDeviceId = 1,
                    boundConnectionId = host.id,
                    boundStatus = host,
                    battery = BatteryUi(level = 82, charging = false),
                ),
            connections = listOf(host),
            pathCard =
                PathCard(
                    transport = Transport.Usb,
                    currentMode = InputPathMode.Direct,
                    selected = PathChoice.Direct,
                    directAvailable = true,
                    recognized = true,
                    risk = PathRisk.None,
                    standard = PathCapabilities(rumble = true, motion = false),
                    direct = PathCapabilities(rumble = true, motion = true),
                    directPollHz = 250,
                    suggestDirectForTouch = false,
                    restoring = false,
                ),
            inputRates = SlotInputRates(controllerHz = 250, gyroHz = 250),
            slotAssignment = SlotAssignment(slotNumber = 1, maxSlots = 4, registered = true),
        )
    }

    private fun sampleEscalatedControllerRow(): ControllerRow {
        val host =
            ConnectionSummary(
                id = "sat-1",
                kind = ConnectionKind.SATELLITE,
                label = "Living Room PC",
                detail = "192.168.1.40:5555",
                live = LinkState.Connected,
                boundSlotIds = listOf("pad-2"),
                satelliteControllerTypes = mapOf("pad-2" to CONTROLLER_TYPE_DUALSENSE),
            )
        return ControllerRow(
            slot =
                ControllerSlot(
                    id = "pad-2",
                    inputType = SlotInputType.PHYSICAL,
                    name = "DualSense",
                    physicalDeviceId = 2,
                    boundConnectionId = host.id,
                    boundStatus = host,
                    battery = BatteryUi(level = 12, charging = false),
                ),
            connections = listOf(host),
            pointer = PointerSlotUi(mode = "ds4", touchpadOpenable = true, mouseOpenable = true),
            pathCard =
                PathCard(
                    transport = Transport.Usb,
                    currentMode = InputPathMode.Direct,
                    selected = PathChoice.Direct,
                    directAvailable = true,
                    recognized = false,
                    risk = PathRisk.GuessedLayout,
                    standard = PathCapabilities(rumble = true, motion = false),
                    direct = PathCapabilities(rumble = true, motion = true),
                    directPollHz = 250,
                    suggestDirectForTouch = false,
                    restoring = false,
                ),
            slotAssignment = SlotAssignment(slotNumber = 2, maxSlots = 4, registered = true),
        )
    }

    private fun sampleLiveSatelliteRow(): SatelliteRow.Known =
        SatelliteRow.Known(
            summary =
                ConnectionSummary(
                    id = "sat-1",
                    kind = ConnectionKind.SATELLITE,
                    label = "Living Room PC",
                    detail = "192.168.1.40:5555",
                    live = LinkState.Connected,
                    boundSlotIds = listOf("pad-1"),
                ),
            compat = DishProtocolCompat.SATELLITE_UPDATE_AVAILABLE,
            mouseControlSupported = true,
            boundPadNames = listOf("DualSense"),
            maxSlots = 4,
            pointerActiveOnPhone = false,
            pointerPadNames = listOf("DualSense"),
            rttMs = 3L,
        )

    private fun sampleOfflineSatelliteRow(): SatelliteRow.Known =
        SatelliteRow.Known(
            summary =
                ConnectionSummary(
                    id = "sat-2",
                    kind = ConnectionKind.SATELLITE,
                    label = "Bedroom PC",
                    detail = "192.168.1.41:5555",
                    live = LinkState.Saved,
                    boundSlotIds = emptyList(),
                ),
        )

    private fun sampleOnlineBluetoothRow(): BluetoothRow.Item =
        BluetoothRow.Item(
            BtRowUi(
                summary =
                    ConnectionSummary(
                        id = "bt-1",
                        kind = ConnectionKind.BLUETOOTH,
                        label = "Steam Deck",
                        detail = "AA:BB:CC:DD:EE:FF",
                        live = LinkState.Connected,
                        boundSlotIds = listOf("pad-1"),
                    ),
                connectingLabel = null,
                secondaryIsForget = true,
            ),
        )

    private fun <A : Activity> readFrom(
        scenario: ActivityScenario<A>,
        predicate: (A) -> Boolean,
    ): Boolean {
        val matched = AtomicBoolean()
        scenario.onActivity { matched.set(predicate(it)) }
        return matched.get()
    }

    private fun resumedActivities(): List<Activity> {
        val activities = AtomicReference<List<Activity>>(emptyList())
        instrumentation.runOnMainSync {
            activities.set(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).toList())
        }
        return activities.get()
    }

    private fun <A : Activity> finishResumed(clazz: Class<A>) {
        val count = AtomicInteger()
        instrumentation.runOnMainSync {
            ActivityLifecycleMonitorRegistry
                .getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance(clazz)
                .forEach {
                    it.finish()
                    count.incrementAndGet()
                }
        }
        assertTrue(count.get() > 0)
    }

    private fun noopSlotListener(): SlotActionListener =
        object : SlotActionListener {
            override fun onConfigure(slotId: String) = Unit

            override fun onOpenGamepad(slotId: String) = Unit

            override fun onOpenTouchpad(slotId: String) = Unit

            override fun onSwitchToDirect(slotId: String) = Unit

            override fun onCheckButtons(
                slotId: String,
                deviceName: String,
            ) = Unit

            override fun onRetryBind(slotId: String) = Unit
        }

    private fun noopSatelliteListener(): SatelliteRowListener =
        object : SatelliteRowListener {
            override fun onConnect(row: SatelliteRow) = Unit

            override fun onCancel(id: String) = Unit

            override fun onRepair(id: String) = Unit

            override fun onOpenMouse(row: SatelliteRow.Known) = Unit

            override fun onHowToUpdate(row: SatelliteRow.Known) = Unit

            override fun onUpdateDish(row: SatelliteRow.Known) = Unit

            override fun onOpenMenu(row: SatelliteRow.Known) = Unit
        }

    private fun noopBluetoothListener(): BluetoothRowListener =
        object : BluetoothRowListener {
            override fun onConnect(id: String) = Unit

            override fun onCancel(id: String) = Unit

            override fun onRepair(id: String) = Unit

            override fun onOpenMenu(ui: BtRowUi) = Unit
        }

    private companion object {
        const val CARD_WIDTH_DP = 360f
        const val TWO_LINE_FONT_SCALE = 1.8f
        val FONT_SCALES = listOf(1.0f, 1.3f, 2.0f)
    }
}
