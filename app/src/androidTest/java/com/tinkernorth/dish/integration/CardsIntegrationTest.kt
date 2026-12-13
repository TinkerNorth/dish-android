// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.constraintlayout.helper.widget.Flow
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
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
            assertTrue(
                "controller card should render unbound state",
                await { readFrom(scenario, ::isUnboundControllerCardReady) },
            )
            scenario.onActivity(::assertUnboundControllerCardDetails)
        }
    }

    private fun isUnboundControllerCardReady(activity: MainActivity): Boolean {
        val notBound = context.getString(R.string.binding_card_not_bound)
        val bindLabel = context.getString(R.string.card_action_bind)
        val sends = activity.findViewById<TextView>(R.id.tvSendsToValue)?.text?.toString()
        val bind = activity.findViewById<MaterialButton>(R.id.btnPrimaryFilled)
        return sends == notBound && bind?.isVisible == true && bind.text.toString() == bindLabel
    }

    private fun assertUnboundControllerCardDetails(activity: MainActivity) {
        val notSet = context.getString(R.string.card_value_not_set)
        val notStreaming = context.getString(R.string.card_value_not_streaming)
        assertEquals(notSet, activity.findViewById<TextView>(R.id.tvEmulateValue).text.toString())
        assertEquals(notStreaming, activity.findViewById<TextView>(R.id.tvRatesEmpty).text.toString())
        assertFalse(activity.findViewById<View>(R.id.btnConfigure).isVisible)
        assertNotNull(activity.findViewById<View>(R.id.cardAddController))
        assertNotNull(activity.findViewById<View>(R.id.btnAddController))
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
            assertTrue(
                "bound controller card should show streaming status and Open gamepad",
                await { readFrom(scenario, ::isBoundControllerCardStreaming) },
            )

            scenario.onActivity { it.findViewById<View>(R.id.btnConfigure).performClick() }
            assertTrue(
                "Configure icon should open ConfigureBindingsActivity",
                await { resumedActivities().any { it is ConfigureBindingsActivity } },
            )
            finishResumed(ConfigureBindingsActivity::class.java)
        }
    }

    private fun isBoundControllerCardStreaming(activity: MainActivity): Boolean {
        val streaming = context.getString(R.string.card_status_streaming)
        val openGamepad = context.getString(R.string.card_action_open_gamepad)
        val status = activity.findViewById<TextView>(R.id.tvStatusWords)?.text?.toString()
        val sends =
            activity
                .findViewById<TextView>(R.id.tvSendsToValue)
                ?.text
                ?.toString()
                .orEmpty()
        val tonal = activity.findViewById<MaterialButton>(R.id.btnPrimaryTonal)
        val configure = activity.findViewById<View>(R.id.btnConfigure)
        return status == streaming &&
            sends.contains("Living Room PC") &&
            tonal?.isVisible == true &&
            tonal.text.toString() == openGamepad &&
            configure?.isVisible == true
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
            assertTrue(
                "live satellite PC card should show host name and enabled Open mouse",
                await { readFrom(scenario, ::isLiveSatellitePcCardReady) },
            )

            AppSingletons.satellite.disconnect(id)

            assertTrue(
                "stopped satellite PC card should show Ready and enabled Connect",
                await { readFrom(scenario, ::isStoppedSatellitePcCardReady) },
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
                await { readFrom(scenario, ::isReconnectedSatellitePcCardReady) },
            )
        }
    }

    private fun isLiveSatellitePcCardReady(activity: ConnectionsActivity): Boolean {
        val openMouse = context.getString(R.string.card_action_open_mouse)
        val title = activity.findViewById<TextView>(R.id.tvRowTitle)?.text?.toString()
        val tonal = activity.findViewById<MaterialButton>(R.id.btnPcActionTonal)
        return title == "Desk PC" && tonal?.isVisible == true && tonal.isEnabled && tonal.text.toString() == openMouse
    }

    private fun isStoppedSatellitePcCardReady(activity: ConnectionsActivity): Boolean {
        val connectLabel = context.getString(R.string.pc_action_connect)
        val readyStatus = context.getString(R.string.pc_status_ready)
        val status = activity.findViewById<TextView>(R.id.tvPcStatusWords)?.text?.toString()
        val filled = activity.findViewById<MaterialButton>(R.id.btnPcActionFilled)
        return status == readyStatus && filled?.isVisible == true && filled.isEnabled && filled.text.toString() == connectLabel
    }

    private fun isReconnectedSatellitePcCardReady(activity: ConnectionsActivity): Boolean {
        val openMouse = context.getString(R.string.card_action_open_mouse)
        val tonal = activity.findViewById<MaterialButton>(R.id.btnPcActionTonal)
        return tonal?.isVisible == true && tonal.isEnabled && tonal.text.toString() == openMouse
    }

    @Test
    fun controllerCards_satisfyNativeBoxModelAcrossFontScales() {
        val streamingRow = sampleStreamingControllerRow()
        val escalatedRow = sampleEscalatedControllerRow()
        val unboundRow = sampleUnboundVirtualControllerRow()

        for (scale in FONT_SCALES) {
            instrumentation.runOnMainSync { assertControllerCardsAtFontScale(scale, streamingRow, escalatedRow, unboundRow) }
        }
    }

    private fun assertControllerCardsAtFontScale(
        scale: Float,
        streamingRow: ControllerRow,
        escalatedRow: ControllerRow,
        unboundRow: ControllerRow,
    ) {
        val themed = themedContextAtFontScale(scale)
        val parent = FrameLayout(themed)
        val density = themed.resources.displayMetrics.density
        val widthPx = (CARD_WIDTH_DP * density).toInt()
        val minTouchPx = (MIN_TOUCH_TARGET_DP * density).toInt()
        val adapter = ControllerAdapter(NoopSlotActionListener())
        adapter.submitList(listOf(streamingRow, escalatedRow, unboundRow))

        val vhStreaming = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(vhStreaming, 0)
        layoutCard(vhStreaming.itemView, widthPx)

        val vhEscalated = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(vhEscalated, 1)
        layoutCard(vhEscalated.itemView, widthPx)

        val vhUnbound = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(vhUnbound, 2)
        layoutCard(vhUnbound.itemView, widthPx)

        listOf(
            "streaming@$scale" to vhStreaming.itemView,
            "escalated@$scale" to vhEscalated.itemView,
            "unbound@$scale" to vhUnbound.itemView,
        ).forEach { (label, card) ->
            assertCardBoxInvariants(label, card, widthPx, minTouchPx, CONTROLLER_FINITE_IDS)
            assertTrue(
                "$label: 40dp glyph tile must stay visible at every font scale",
                card.findViewById<View>(R.id.glyphTile).isVisible,
            )
            assertTrue(
                "$label: glyph icon must stay visible at every font scale",
                card.findViewById<View>(R.id.ivControllerIcon).isVisible,
            )
        }

        assertAbsentControllerViewsCollapsed(scale, vhStreaming.itemView, vhUnbound.itemView)
        assertControllerCardScaleSpecificGeometry(scale, vhStreaming.itemView, vhEscalated.itemView)
    }

    private fun assertAbsentControllerViewsCollapsed(
        scale: Float,
        streamingCard: View,
        unboundCard: View,
    ) {
        assertEquals(
            "absent fix button must collapse with View.GONE at fontScale=$scale",
            View.GONE,
            streamingCard.findViewById<View>(R.id.btnStatusFix).visibility,
        )
        assertEquals(
            "absent configure button must collapse with View.GONE at fontScale=$scale",
            View.GONE,
            unboundCard.findViewById<View>(R.id.btnConfigure).visibility,
        )
        assertEquals(
            "absent battery must collapse with View.GONE at fontScale=$scale",
            View.GONE,
            unboundCard.findViewById<View>(R.id.tvBattery).visibility,
        )
    }

    private fun assertControllerCardScaleSpecificGeometry(
        scale: Float,
        streamingCard: View,
        escalatedCard: View,
    ) {
        val streamingDetail = streamingCard.findViewById<View>(R.id.tvConnectionDetail)
        val streamingBattery = streamingCard.findViewById<View>(R.id.tvBattery)
        val streamingDetailRow = streamingCard.findViewById<View>(R.id.headerDetailRow)
        val escalatedWords = escalatedCard.findViewById<View>(R.id.tvStatusWords)
        val escalatedFix = escalatedCard.findViewById<View>(R.id.btnStatusFix)

        if (scale == 1.0f) {
            assertTrue(
                "at 1.0f battery sits inline to the right of connection detail",
                streamingBattery.left >= streamingDetail.right,
            )
            assertEquals(
                "at 1.0f battery aligns flush end in headerDetailRow",
                streamingDetailRow.width - streamingDetailRow.paddingEnd,
                streamingBattery.right,
            )
        }
        if (scale >= LARGE_FONT_SCALE) {
            assertTrue(
                "at $scale fix button wraps below status words instead of crowding them",
                escalatedFix.top >= escalatedWords.bottom,
            )
            assertTrue(
                "at $scale card without fix collapses shorter than escalated card with wrapped fix",
                streamingCard.measuredHeight < escalatedCard.measuredHeight,
            )
        }
    }

    @Test
    fun controllerCard_reflowsFromNarrowWidthAtDefaultFontScale() {
        val escalatedRow = sampleEscalatedControllerRow()
        instrumentation.runOnMainSync { assertControllerCardNarrowReflow(escalatedRow) }
    }

    private fun assertControllerCardNarrowReflow(escalatedRow: ControllerRow) {
        val themed = themedContextAtFontScale(1.0f)
        val parent = FrameLayout(themed)
        val density = themed.resources.displayMetrics.density
        val narrowWidthPx = (NARROW_REFLOW_WIDTH_DP * density).toInt()
        val minTouchPx = (MIN_TOUCH_TARGET_DP * density).toInt()
        val adapter = ControllerAdapter(NoopSlotActionListener())
        adapter.submitList(listOf(escalatedRow))
        val vh = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(vh, 0)
        layoutCard(vh.itemView, narrowWidthPx)

        assertCardBoxInvariants("narrow@1.0", vh.itemView, narrowWidthPx, minTouchPx, CONTROLLER_FINITE_IDS)
        val words = vh.itemView.findViewById<View>(R.id.tvStatusWords)
        val fix = vh.itemView.findViewById<View>(R.id.btnStatusFix)
        assertTrue(
            "reflow must trigger from narrow width at 1.0f without inspecting fontScale",
            fix.top >= words.bottom,
        )
    }

    @Test
    fun pcCards_satisfyNativeBoxModelAndCollapseActionlessBluetoothBar() {
        val liveSat = sampleLiveSatelliteRow()
        val offlineSat = sampleOfflineSatelliteRow()
        val onlineBt = sampleOnlineBluetoothRow()

        for (scale in FONT_SCALES) {
            instrumentation.runOnMainSync { assertPcCardsAtFontScale(scale, liveSat, offlineSat, onlineBt) }
        }
    }

    private fun assertPcCardsAtFontScale(
        scale: Float,
        liveSat: SatelliteRow.Known,
        offlineSat: SatelliteRow.Known,
        onlineBt: BluetoothRow.Item,
    ) {
        val themed = themedContextAtFontScale(scale)
        val parent = FrameLayout(themed)
        val density = themed.resources.displayMetrics.density
        val widthPx = (CARD_WIDTH_DP * density).toInt()
        val minTouchPx = (MIN_TOUCH_TARGET_DP * density).toInt()

        val satAdapter = SatelliteListAdapter(NoopSatelliteRowListener())
        satAdapter.submitList(listOf(liveSat, offlineSat))

        val vhLive = satAdapter.onCreateViewHolder(parent, satAdapter.getItemViewType(0))
        satAdapter.onBindViewHolder(vhLive, 0)
        layoutCard(vhLive.itemView, widthPx)

        val vhOffline = satAdapter.onCreateViewHolder(parent, satAdapter.getItemViewType(1))
        satAdapter.onBindViewHolder(vhOffline, 1)
        layoutCard(vhOffline.itemView, widthPx)

        val btAdapter = BluetoothListAdapter(NoopBluetoothRowListener())
        btAdapter.submitList(listOf(onlineBt))
        val vhBt = btAdapter.onCreateViewHolder(parent, btAdapter.getItemViewType(0))
        btAdapter.onBindViewHolder(vhBt, 0)
        layoutCard(vhBt.itemView, widthPx)

        listOf(
            "liveSat@$scale" to vhLive.itemView,
            "offlineSat@$scale" to vhOffline.itemView,
            "onlineBt@$scale" to vhBt.itemView,
        ).forEach { (label, card) ->
            assertCardBoxInvariants(label, card, widthPx, minTouchPx, PC_FINITE_IDS)
            assertTrue(
                "$label: 40dp PC glyph tile must stay visible at every font scale",
                card.findViewById<View>(R.id.pcGlyphTile).isVisible,
            )
            assertTrue(
                "$label: PC glyph icon must stay visible at every font scale",
                card.findViewById<View>(R.id.ivRowGlyph).isVisible,
            )
        }

        assertEquals(
            "actionless Bluetooth host must collapse pcActionBar with View.GONE at fontScale=$scale",
            View.GONE,
            vhBt.itemView.findViewById<View>(R.id.pcActionBar).visibility,
        )
        assertTrue(
            "actionless Bluetooth host must be shorter than actioned Satellite card at fontScale=$scale",
            vhBt.itemView.measuredHeight < vhLive.itemView.measuredHeight,
        )
    }

    @Test
    fun emptyControllerCard_satisfiesNativeBoxModelAcrossFontScales() {
        for (scale in FONT_SCALES) {
            instrumentation.runOnMainSync { assertEmptyControllerCardAtFontScale(scale) }
        }
    }

    private fun assertEmptyControllerCardAtFontScale(scale: Float) {
        val themed = themedContextAtFontScale(scale)
        val parent = FrameLayout(themed)
        val density = themed.resources.displayMetrics.density
        val widthPx = (CARD_WIDTH_DP * density).toInt()
        val minTouchPx = (MIN_TOUCH_TARGET_DP * density).toInt()
        val card = LayoutInflater.from(themed).inflate(R.layout.item_controller_add, parent, false)
        layoutCard(card, widthPx)

        assertCardBoxInvariants(
            label = "emptyController@$scale",
            card = card,
            cardWidthPx = widthPx,
            minTouchPx = minTouchPx,
            finiteTextIds = emptySet(),
            checkAllTextViewsForTruncation = true,
        )
    }

    private fun themedContextAtFontScale(fontScale: Float): Context {
        val config = Configuration(context.resources.configuration).apply { this.fontScale = fontScale }
        return ContextThemeWrapper(context.createConfigurationContext(config), R.style.Theme_Dish)
    }

    private fun layoutCard(
        view: View,
        widthPx: Int,
    ) {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun assertCardBoxInvariants(
        label: String,
        card: View,
        cardWidthPx: Int,
        minTouchPx: Int,
        finiteTextIds: Set<Int>,
        checkAllTextViewsForTruncation: Boolean = false,
    ) {
        assertEquals("$label: card width must match parent width", cardWidthPx, card.measuredWidth)
        assertTrue("$label: card height must be positive", card.measuredHeight > 0)
        assertSubtreeInvariants(label, card, minTouchPx, finiteTextIds, checkAllTextViewsForTruncation)
    }

    private fun assertSubtreeInvariants(
        label: String,
        view: View,
        minTouchPx: Int,
        finiteTextIds: Set<Int>,
        checkAllTextViewsForTruncation: Boolean,
    ) {
        if (!view.isVisible || view is Flow) return

        if (view is MaterialButton) {
            assertButtonTouchTarget(label, view, minTouchPx)
        }
        if (view is TextView && (checkAllTextViewsForTruncation || view.id in finiteTextIds)) {
            assertFiniteTextUnclipped(label, view)
        }
        if (view !is ViewGroup) return

        val visibleChildren = mutableListOf<View>()
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            if (!child.isVisible || child is Flow) continue
            assertChildWithinParentBounds(label, view, child)
            visibleChildren.add(child)
            assertSubtreeInvariants(label, child, minTouchPx, finiteTextIds, checkAllTextViewsForTruncation)
        }
        if (view !is FrameLayout) {
            assertNoSiblingOverlap(label, view, visibleChildren)
        }
    }

    private fun assertButtonTouchTarget(
        label: String,
        button: MaterialButton,
        minTouchPx: Int,
    ) {
        assertTrue(
            "$label: button ${viewName(button)} height ${button.height}px < ${minTouchPx}px (48dp)",
            button.height >= minTouchPx,
        )
        assertTrue(
            "$label: button ${viewName(button)} width ${button.width}px < ${minTouchPx}px (48dp)",
            button.width >= minTouchPx,
        )
    }

    private fun assertFiniteTextUnclipped(
        label: String,
        textView: TextView,
    ) {
        val textLayout = textView.layout
        assertNotNull("$label: finite TextView ${viewName(textView)} must have a layout", textLayout)
        if (textLayout == null) return
        for (line in 0 until textLayout.lineCount) {
            assertEquals(
                "$label: finite TextView ${viewName(textView)} ('${textView.text}') truncated on line $line",
                0,
                textLayout.getEllipsisCount(line),
            )
        }
        val availableTextHeight = textView.height - textView.totalPaddingTop - textView.totalPaddingBottom
        assertTrue(
            "$label: TextView ${viewName(textView)} clipped vertically (${textLayout.height}px > ${availableTextHeight}px)",
            textLayout.height <= availableTextHeight + VERTICAL_ROUNDING_SLOP_PX,
        )
    }

    private fun assertChildWithinParentBounds(
        label: String,
        parent: ViewGroup,
        child: View,
    ) {
        assertTrue(
            "$label: ${viewName(child)} spills past left of ${viewName(parent)} (${child.left} < 0)",
            child.left >= 0,
        )
        assertTrue(
            "$label: ${viewName(child)} spills past right of ${viewName(parent)} (${child.right} > ${parent.width})",
            child.right <= parent.width,
        )
        assertTrue(
            "$label: ${viewName(child)} spills past bottom of ${viewName(parent)} (${child.bottom} > ${parent.height})",
            child.bottom <= parent.height,
        )
    }

    private fun assertNoSiblingOverlap(
        label: String,
        parent: ViewGroup,
        visibleChildren: List<View>,
    ) {
        for (i in visibleChildren.indices) {
            val a = visibleChildren[i]
            val rectA = Rect(a.left, a.top, a.right, a.bottom)
            for (j in i + 1 until visibleChildren.size) {
                val b = visibleChildren[j]
                val rectB = Rect(b.left, b.top, b.right, b.bottom)
                assertFalse(
                    "$label: siblings ${viewName(a)} $rectA and ${viewName(b)} $rectB overlap inside ${viewName(parent)}",
                    Rect.intersects(rectA, rectB),
                )
            }
        }
    }

    private fun viewName(view: View): String =
        if (view.id != View.NO_ID) {
            runCatching { view.resources.getResourceEntryName(view.id) }.getOrDefault(view.javaClass.simpleName)
        } else {
            view.javaClass.simpleName
        }

    private fun sampleUnboundVirtualControllerRow(): ControllerRow =
        ControllerRow(
            slot =
                ControllerSlot(
                    id = VIRTUAL_SLOT_ID,
                    inputType = SlotInputType.VIRTUAL,
                    name = "On-screen gamepad",
                    boundConnectionId = null,
                    boundStatus = null,
                    battery = null,
                ),
            connections = emptyList(),
        )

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
        instrumentation.runOnMainSync { activities.set(resumedActivitiesOnMain()) }
        return activities.get()
    }

    private fun resumedActivitiesOnMain(): List<Activity> =
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).toList()

    private fun <A : Activity> finishResumed(clazz: Class<A>) {
        val count = AtomicInteger()
        instrumentation.runOnMainSync { count.set(finishResumedOnMain(clazz)) }
        assertTrue(count.get() > 0)
    }

    private fun <A : Activity> finishResumedOnMain(clazz: Class<A>): Int {
        var finished = 0
        ActivityLifecycleMonitorRegistry
            .getInstance()
            .getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance(clazz)
            .forEach {
                it.finish()
                finished++
            }
        return finished
    }

    private class NoopSlotActionListener : SlotActionListener {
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

    private class NoopSatelliteRowListener : SatelliteRowListener {
        override fun onConnect(row: SatelliteRow) = Unit

        override fun onCancel(id: String) = Unit

        override fun onRepair(id: String) = Unit

        override fun onOpenMouse(row: SatelliteRow.Known) = Unit

        override fun onHowToUpdate(row: SatelliteRow.Known) = Unit

        override fun onUpdateDish(row: SatelliteRow.Known) = Unit

        override fun onOpenMenu(row: SatelliteRow.Known) = Unit
    }

    private class NoopBluetoothRowListener : BluetoothRowListener {
        override fun onConnect(id: String) = Unit

        override fun onCancel(id: String) = Unit

        override fun onRepair(id: String) = Unit

        override fun onOpenMenu(ui: BtRowUi) = Unit
    }

    private companion object {
        const val CARD_WIDTH_DP = 328f
        const val NARROW_REFLOW_WIDTH_DP = 220f
        const val MIN_TOUCH_TARGET_DP = 48f
        const val LARGE_FONT_SCALE = 2.0f
        const val VERTICAL_ROUNDING_SLOP_PX = 2
        val FONT_SCALES = listOf(1.0f, 1.3f, 2.0f)
        val CONTROLLER_FINITE_IDS =
            setOf(
                R.id.tvConnectionDetail,
                R.id.tvBattery,
                R.id.tvStatusWords,
                R.id.btnStatusFix,
                R.id.tvSendsToLabel,
                R.id.tvEmulateLabel,
                R.id.tvEmulateValue,
                R.id.tvRatesLabel,
                R.id.tvRatesEmpty,
                R.id.tvRateInput,
                R.id.tvRateMotion,
                R.id.btnPrimaryFilled,
                R.id.btnPrimaryTonal,
            )
        val PC_FINITE_IDS =
            setOf(
                R.id.tvRowKind,
                R.id.tvPcStatusWords,
                R.id.tvSessionLabel,
                R.id.tvSessionValue,
                R.id.tvPointerLabel,
                R.id.btnPcActionFilled,
                R.id.btnPcActionTonal,
            )
    }
}
