// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.AutoBoundSlot
import com.tinkernorth.dish.composer.AwayNumbers
import com.tinkernorth.dish.composer.PlayAutoBindUndoToken
import com.tinkernorth.dish.composer.PlayDomainEvent
import com.tinkernorth.dish.composer.PlayDomainNotice
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.SoundEndedMessage
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.system.StoppedInBackground
import com.tinkernorth.dish.ui.screens.DishPlace
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MainActivityEventRouterTest {
    private class FakeEventCopy : MainEventCopy {
        val postedMoonlightEvents = mutableListOf<MoonlightConnectionEvent>()

        override fun string(resId: Int): String = "str:$resId"

        override fun string(
            resId: Int,
            vararg args: Any,
        ): String = "str:$resId:${args.joinToString(":")}"

        override fun quantityString(
            resId: Int,
            quantity: Int,
            vararg args: Any,
        ): String = "plural:$resId:$quantity:${args.joinToString(":")}"

        override fun connectionErrorBody(error: ConnectionError): String = "err:$error"

        override fun formatPlayNotice(notice: PlayDomainNotice): String = "notice:$notice"

        override fun postMoonlightEvent(
            notifications: DishNotifications,
            event: MoonlightConnectionEvent,
        ) {
            postedMoonlightEvents.add(event)
        }
    }

    private class FakeFeedbackSink : MainUiFeedbackSink {
        val snackbars = mutableListOf<String>()
        val undoTokens = mutableListOf<PlayAutoBindUndoToken>()
        val playSurfaces = mutableListOf<Pair<String, PlayLayer>>()
        val openedPairings = mutableListOf<DiscoveredServer>()
        val openedPairingIds = mutableListOf<String>()
        val pairingErrors = mutableListOf<Pair<String, ConnectionError?>>()
        val selectedPlaces = mutableListOf<DishPlace>()
        var appSettingsOpened = 0

        override fun showSnackbar(message: String) {
            snackbars.add(message)
        }

        override fun showAutoBindUndo(token: PlayAutoBindUndoToken) {
            undoTokens.add(token)
        }

        override fun openPlaySurface(
            connectionId: String,
            initialLayer: PlayLayer,
        ) {
            playSurfaces.add(connectionId to initialLayer)
        }

        override fun openPairing(server: DiscoveredServer) {
            openedPairings.add(server)
        }

        override fun openPairingById(connectionId: String) {
            openedPairingIds.add(connectionId)
        }

        override fun onPairingError(
            message: String,
            error: ConnectionError?,
        ) {
            pairingErrors.add(message to error)
        }

        override fun selectPlace(place: DishPlace) {
            selectedPlaces.add(place)
        }

        override fun openAppSettings() {
            appSettingsOpened += 1
        }
    }

    private class RouterFlags {
        var bindings: Map<String, String> = emptyMap()
        var bgAckCount = 0
        var awayAckCount = 0
        var dismissApplyCount = 0

        fun readBindings(): Map<String, String> = bindings

        fun ackBg() {
            bgAckCount += 1
        }

        fun ackAway() {
            awayAckCount += 1
        }

        fun dismissApply() {
            dismissApplyCount += 1
        }
    }

    private fun buildRouter(
        isTelevision: Boolean = false,
        flags: RouterFlags = RouterFlags(),
        copy: FakeEventCopy = FakeEventCopy(),
        notifications: DishNotifications = DishNotifications(),
        sink: FakeFeedbackSink = FakeFeedbackSink(),
    ): MainActivityEventRouter =
        MainActivityEventRouter(
            copy = copy,
            notifications = notifications,
            sink = sink,
            isTelevision = isTelevision,
            currentBindings = flags::readBindings,
            acknowledgeBackgroundStop = flags::ackBg,
            acknowledgeAwayNumbers = flags::ackAway,
            dismissBindingApplyResult = flags::dismissApply,
        )

    @Test
    fun `MainEvent and ConnectionEvent route errors, pairing dialogs, and BLE permission banner`() =
        runTest(UnconfinedTestDispatcher()) {
            val notifications = DishNotifications()
            val posted = mutableListOf<DishNotification>()
            val job = backgroundScope.launch { notifications.posts.collect(posted::add) }
            val sink = FakeFeedbackSink()
            val router = buildRouter(notifications = notifications, sink = sink)
            val server = DiscoveredServer(name = "Desk", ip = "10.0.0.2", machineId = "sat-1")

            router.handleMainEvent(MainEvent.ShowPairingDialog("sat-1"))
            assertEquals(listOf("sat-1"), sink.openedPairingIds)

            router.handleMainEvent(MainEvent.ShowConnectionError(ConnectionError.ApprovalTimedOut))
            assertEquals(1, sink.pairingErrors.size)
            assertEquals(DishNotification.Severity.WARN, posted.last().severity)

            router.handleMainEvent(MainEvent.ShowSteamBlePermissionNeeded)
            val bleAction = requireNotNull(posted.last().action)
            bleAction.handler()
            assertEquals(listOf(DishPlace.CONNECTIONS), sink.selectedPlaces)

            router.handleSatelliteEvent(ConnectionEvent.PairingRequired(server))
            assertEquals(listOf(server), sink.openedPairings)
            job.cancel()
        }

    @Test
    fun `PlayDomainEvent opens PlaySurface with TV NONE layer vs phone initial layer and filters TV sound-ended`() {
        val phoneSink = FakeFeedbackSink()
        val phoneFlags = RouterFlags().apply { bindings = mapOf("1" to "sat:1") }
        val phoneRouter = buildRouter(isTelevision = false, flags = phoneFlags, sink = phoneSink)

        phoneRouter.handlePlayDomainEvent(PlayDomainEvent.OpenPlaySurface("sat:1"))
        assertEquals(listOf("sat:1" to PlayLayer.NONE), phoneSink.playSurfaces)

        val undoToken =
            PlayAutoBindUndoToken(
                connectionId = "sat:1",
                pcName = "Desk",
                boundSlots = listOf(AutoBoundSlot(slotId = "1", name = "DualSense", controllerType = 0)),
            )
        phoneRouter.handlePlayDomainEvent(PlayDomainEvent.AutoBoundControllers(undoToken))
        assertEquals(listOf(undoToken), phoneSink.undoTokens)

        phoneRouter.handlePlayDomainEvent(PlayDomainEvent.ShowSoundEnded(SoundEndedMessage.SOUND_STOPPED))
        assertEquals(1, phoneSink.snackbars.size)

        val tvSink = FakeFeedbackSink()
        val tvRouter = buildRouter(isTelevision = true, sink = tvSink)
        tvRouter.handlePlayDomainEvent(PlayDomainEvent.ShowSoundEnded(SoundEndedMessage.SOUND_STOPPED))
        assertTrue(tvSink.snackbars.isEmpty())
    }

    @Test
    fun `ApplyState Finished posts snackbar on success, dismisses on warning, and ignores errors`() {
        val notifications = DishNotifications()
        val sink = FakeFeedbackSink()
        val flags = RouterFlags()
        val router = buildRouter(flags = flags, notifications = notifications, sink = sink)

        router.handleBindingApplyState(
            ApplyState.Finished(errorMessage = "boom", warningMessage = null, hostName = "PC", controllerName = "Pad"),
        )
        assertEquals(0, flags.dismissApplyCount)

        router.handleBindingApplyState(
            ApplyState.Finished(errorMessage = null, warningMessage = null, hostName = "PC", controllerName = "Pad"),
        )
        assertEquals(1, flags.dismissApplyCount)
        assertEquals(listOf("str:${R.string.binding_apply_success_detail}:Pad:PC"), sink.snackbars)

        router.handleBindingApplyState(
            ApplyState.Finished(errorMessage = null, warningMessage = "Partial", hostName = "PC", controllerName = "Pad"),
        )
        assertEquals(2, flags.dismissApplyCount)
        assertEquals(1, sink.snackbars.size)
    }

    @Test
    fun `background stop, away numbers, and local network denial notify and acknowledge`() =
        runTest(UnconfinedTestDispatcher()) {
            val notifications = DishNotifications()
            val posted = mutableListOf<DishNotification>()
            val job = backgroundScope.launch { notifications.posts.collect(posted::add) }
            val sink = FakeFeedbackSink()
            val flags = RouterFlags()
            val router = buildRouter(flags = flags, notifications = notifications, sink = sink)

            router.handleBackgroundStop(StoppedInBackground.BY_ANDROID)
            assertEquals(1, flags.bgAckCount)
            requireNotNull(posted.last().action).handler()
            assertEquals(1, sink.appSettingsOpened)

            router.handleTimeAway(AwayNumbers(minutes = 12, checksAnswered = 4, checksSent = 5, drops = 1))
            assertEquals(1, flags.awayAckCount)
            assertEquals(DishNotification.Severity.INFO, posted.last().severity)

            router.handleLocalNetworkPermissionDenied()
            requireNotNull(posted.last().action).handler()
            assertEquals(2, sink.appSettingsOpened)
            job.cancel()
        }
}
