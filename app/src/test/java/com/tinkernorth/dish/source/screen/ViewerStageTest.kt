// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.view.Surface
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerSalt
import com.tinkernorth.dish.core.model.ViewerStatus
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ViewerStageTest {
    private class SlowViewer(
        private val onSurface: () -> Unit = {},
        private val onClose: () -> Unit = {},
    ) : ScreenViewer {
        @Volatile var shownOn: Surface? = null

        @Volatile var isClosed = false
        override val port = 1
        override val tag = "a"

        override fun saltForThePc(): ViewerSalt? = null

        override fun open(offer: ViewerOffer) = true

        override fun setSound(on: Boolean) = Unit

        override fun setSurface(surface: Surface?) {
            onSurface()
            shownOn = surface
        }

        override fun status() = ViewerStatus(ViewerPhase.OPENING)

        override fun close() {
            onClose()
            isClosed = true
        }
    }

    private val stage = ViewerStage()

    // The surface goes while a new viewer is on its way in, at the moment it is given the old one.
    @Test
    fun `a surface taken away while a viewer is bound is never left with it`() {
        stage.show(mockk())
        val isGivingIt = CountDownLatch(1)
        val viewer = SlowViewer(onSurface = isGivingIt::countDown)
        val binder = thread { stage.hold(viewer) }
        isGivingIt.await()
        stage.show(null)
        binder.join()
        assertNull(viewer.shownOn)
        assertSame(viewer, stage.held?.viewer)
    }

    @Test
    fun `taking the surface away does not wait on a closing viewer`() {
        val isClosing = CountDownLatch(1)
        val mayFinish = CountDownLatch(1)
        val surfaceTaken = CountDownLatch(1)

        fun closeSlowly() {
            isClosing.countDown()
            mayFinish.await()
        }
        val viewer = SlowViewer(onClose = ::closeSlowly)
        stage.hold(viewer)
        val closer = thread { stage.letGo() }
        try {
            isClosing.await()
            val taker =
                thread {
                    stage.show(null)
                    surfaceTaken.countDown()
                }
            assertEquals(true, surfaceTaken.await(1, TimeUnit.SECONDS))
            assertNull(stage.held)
            taker.join()
        } finally {
            mayFinish.countDown()
            closer.join()
        }
        assertEquals(true, viewer.isClosed)
    }

    @Test
    fun `a closing viewer does not block holding the next viewer`() {
        val isClosing = CountDownLatch(1)
        val mayFinish = CountDownLatch(1)
        val heldNext = CountDownLatch(1)

        fun closeSlowly() {
            isClosing.countDown()
            mayFinish.await()
        }
        val surface = mockk<Surface>()
        stage.show(surface)
        stage.hold(SlowViewer(onClose = ::closeSlowly))
        val closer = thread { stage.letGo() }
        val next = SlowViewer()
        try {
            isClosing.await()
            val binder =
                thread {
                    stage.hold(next)
                    heldNext.countDown()
                }
            assertEquals(true, heldNext.await(1, TimeUnit.SECONDS))
            assertSame(next, stage.held?.viewer)
            assertSame(surface, next.shownOn)
            binder.join()
        } finally {
            mayFinish.countDown()
            closer.join()
        }
    }

    @Test
    fun `the surface outlives a viewer and is there for the next`() {
        val surface = mockk<Surface>()
        stage.show(surface)
        stage.hold(SlowViewer())
        stage.letGo()
        val next = SlowViewer()
        stage.hold(next)
        assertSame(surface, next.shownOn)
    }
}
