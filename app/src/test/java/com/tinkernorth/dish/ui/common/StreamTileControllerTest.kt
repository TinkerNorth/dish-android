// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.connection.SentInputReader
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.system.BackgroundAskSource
import com.tinkernorth.dish.source.system.PresenceSource
import com.tinkernorth.dish.source.system.TileSupport
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamTileControllerTest {
    private class FakePipWindowHost(
        override val isTelevision: Boolean = false,
        override val support: TileSupport = TileSupport(canFloat = true, floatsOnLeave = true),
        override var isStarted: Boolean = true,
        var enterPipResult: Boolean = true,
        var moveTaskToBackResult: Boolean = true,
    ) : PipWindowHost {
        var hiddenForTv = false
        var installedCallbacks: PipWindowCallbacks? = null
        var lastTileVisible: Boolean? = null
        var settingsOpened = false
        val enteredPlans = mutableListOf<TilePlan>()

        override fun hideForTelevision() {
            hiddenForTv = true
        }

        override fun install(callbacks: PipWindowCallbacks) {
            installedCallbacks = callbacks
        }

        override fun launchWhileStarted(work: suspend () -> Unit) = Unit

        override fun render(update: PipVisualUpdate) {
            if (update is PipVisualUpdate.TileVisibility) lastTileVisible = update.isTile
        }

        override fun updatePipParams(plan: TilePlan) = Unit

        override fun enterPip(plan: TilePlan): Boolean {
            enteredPlans += plan
            return enterPipResult
        }

        override fun moveTaskToBack(): Boolean = moveTaskToBackResult

        override fun scheduleFloatOnceDrawn(onReady: () -> Unit) = onReady()

        override fun openTileSettings() {
            settingsOpened = true
        }

        override fun stringOf(resId: Int): String = "str:$resId"
    }

    private fun buildController(
        host: FakePipWindowHost,
        notifications: DishNotifications = DishNotifications(),
        backgroundAsks: BackgroundAskSource = BackgroundAskSource(),
        presence: PresenceSource = PresenceSource(),
    ): StreamTileController {
        val play =
            mockk<PlayComposer> {
                every { state } returns MutableStateFlow(PlayState())
            }
        val hub =
            mockk<ConnectionCoordinator> {
                every { bindings } returns MutableStateFlow(emptyMap())
                every { connections } returns MutableStateFlow(emptyList())
            }
        val mic =
            mockk<MicIndicatorCoordinator> {
                every { state } returns MutableStateFlow(MicIndicatorState.HIDDEN)
            }
        val sent = mockk<SentInputReader>(relaxed = true)
        return StreamTileController(host, play, presence, hub, mic, sent, notifications, backgroundAsks)
    }

    @Test
    fun `television hides tile chrome and ignores float and background actions`() {
        val host = FakePipWindowHost(isTelevision = true)
        val asks = BackgroundAskSource()
        val controller = buildController(host, backgroundAsks = asks)

        controller.install()
        controller.float()
        controller.keepPlayingInTheBackground()

        assertTrue(host.hiddenForTv)
        assertTrue(host.enteredPlans.isEmpty())
        assertEquals(0, asks.state.value)
    }

    @Test
    fun `refused PiP posts info notification with tile settings action and background move records ask`() =
        runTest {
            val host = FakePipWindowHost(enterPipResult = false, moveTaskToBackResult = true)
            val notifications = DishNotifications()
            val posted = mutableListOf<DishNotification>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { notifications.posts.collect(posted::add) }
            val asks = BackgroundAskSource()
            val presence = PresenceSource()
            val controller = buildController(host, notifications, asks, presence)

            controller.install()
            host.installedCallbacks?.onPipModeChanged(true)
            assertEquals(true, host.lastTileVisible)

            controller.float()
            assertEquals(1, host.enteredPlans.size)
            val notice = posted.single()
            assertEquals("tile-refused", notice.key)
            notice.action?.handler?.invoke()
            assertTrue(host.settingsOpened)

            controller.keepPlayingInTheBackground()
            assertEquals(1, asks.state.value)
            collector.cancel()
        }
}
