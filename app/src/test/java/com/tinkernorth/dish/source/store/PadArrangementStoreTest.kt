// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import app.cash.turbine.test
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadArrangementKey
import com.tinkernorth.dish.core.model.PadControl
import com.tinkernorth.dish.core.model.PadOrientation
import com.tinkernorth.dish.core.model.PadPoint
import com.tinkernorth.dish.di.AppModule
import com.tinkernorth.dish.repository.PadArrangementRepository
import com.tinkernorth.dish.repository.mapBackedPrefs
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PadArrangementStoreTest {
    private val backing = mutableMapOf<String, Any?>()

    private val arranged = PadArrangement().withCentre(PadControl.DPAD, PadPoint(0.3f, 0.3f))

    private fun newStore(): PadArrangementStore {
        val (context, _) = mapBackedPrefs(backing)
        return PadArrangementStore(PadArrangementRepository(context, AppModule.provideJson()))
    }

    @Test
    fun `a skin nobody arranged is laid out as the skin has it`() {
        assertEquals(PadArrangement(), newStore().arrangementFor(GamepadSkin.PlayStation))
    }

    @Test
    fun `a saved arrangement is published and outlives the store`() {
        val store = newStore()

        store.save(GamepadSkin.PlayStation, arranged)

        assertEquals(arranged, store.state.value[PadArrangementKey(GamepadSkin.PlayStation, PadOrientation.LANDSCAPE)])
        assertEquals(arranged, newStore().arrangementFor(GamepadSkin.PlayStation))
    }

    @Test
    fun `saving an arrangement nobody changed forgets the skin`() {
        val store = newStore()
        store.save(GamepadSkin.Xbox, arranged)

        store.save(GamepadSkin.Xbox, PadArrangement())

        assertFalse(PadArrangementKey(GamepadSkin.Xbox, PadOrientation.LANDSCAPE) in store.state.value)
        assertEquals(emptyMap<String, Any?>(), backing)
    }

    // The overlay redraws the pad from this, so another skin's saves must not reach it.
    @Test
    fun `a skin's arrangement follows that skin's saves and resets, and no other skin's`() =
        runTest {
            val store = newStore()

            store.arrangementOf(GamepadSkin.DualSense).test {
                assertEquals(PadArrangement(), awaitItem())
                store.save(GamepadSkin.Xbox, arranged)
                store.save(GamepadSkin.DualSense, arranged)
                assertEquals(arranged, awaitItem())
                store.reset(GamepadSkin.DualSense)
                assertEquals(PadArrangement(), awaitItem())
                expectNoEvents()
            }
        }

    @Test
    fun `a reset puts one skin back and leaves the others arranged`() {
        val store = newStore()
        store.save(GamepadSkin.Xbox, arranged)
        store.save(GamepadSkin.Switch, arranged)

        store.reset(GamepadSkin.Xbox)

        val expected = mapOf(PadArrangementKey(GamepadSkin.Switch, PadOrientation.LANDSCAPE) to arranged)
        assertEquals(expected, store.state.value)
        assertEquals(expected, newStore().state.value)
    }

    @Test
    fun `landscape and upright arrangements stay isolated per skin`() {
        val store = newStore()
        val upright = PadArrangement().withSize(PadControl.FACE_BUTTONS, 130)

        store.save(GamepadSkin.DualSense, arranged, PadOrientation.LANDSCAPE)
        store.save(GamepadSkin.DualSense, upright, PadOrientation.UPRIGHT)

        assertEquals(arranged, store.arrangementFor(GamepadSkin.DualSense, PadOrientation.LANDSCAPE))
        assertEquals(upright, store.arrangementFor(GamepadSkin.DualSense, PadOrientation.UPRIGHT))

        store.reset(GamepadSkin.DualSense, PadOrientation.UPRIGHT)

        assertEquals(arranged, store.arrangementFor(GamepadSkin.DualSense, PadOrientation.LANDSCAPE))
        assertEquals(PadArrangement(), store.arrangementFor(GamepadSkin.DualSense, PadOrientation.UPRIGHT))
    }
}
