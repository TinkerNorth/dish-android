// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.repository

import android.content.Context
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.MAX_SIZE_PERCENT
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadArrangementKey
import com.tinkernorth.dish.core.model.PadControl
import com.tinkernorth.dish.core.model.PadOrientation
import com.tinkernorth.dish.core.model.PadPoint
import com.tinkernorth.dish.di.AppModule
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

// A person's arrangement of the on-screen pad (#225) outlives the app's own names for things: it
// is read back by later builds, and from a backup onto another phone.
class PadArrangementRepositoryTest {
    private val json = AppModule.provideJson()

    private val arranged =
        PadArrangement()
            .withCentre(PadControl.LEFT_STICK, PadPoint(0.2f, 0.7f))
            .withSize(PadControl.LEFT_STICK, 130)
            .withSize(PadControl.FACE_BUTTONS, 80)
            .withHidden(PadControl.MIC_MUTE, hidden = true)

    private fun repositoryOver(backing: MutableMap<String, Any?>): Pair<PadArrangementRepository, Context> {
        val (context, _) = mapBackedPrefs(backing)
        return PadArrangementRepository(context, json) to context
    }

    @Test
    fun `an arrangement reads back as it was put`() {
        val backing = mutableMapOf<String, Any?>()
        val (writer, _) = repositoryOver(backing)

        writer.put(GamepadSkin.DualSense, arranged)
        val (reader, _) = repositoryOver(backing)

        assertEquals(mapOf(GamepadSkin.DualSense to arranged), reader.all())
    }

    @Test
    fun `a skin nobody arranged is not listed`() {
        val (repository, _) = repositoryOver(mutableMapOf())

        assertEquals(emptyMap<GamepadSkin, PadArrangement>(), repository.all())
    }

    @Test
    fun `a removed skin reads as untouched`() {
        val backing = mutableMapOf<String, Any?>()
        val (repository, _) = repositoryOver(backing)
        repository.put(GamepadSkin.Xbox360, arranged)

        repository.remove(GamepadSkin.Xbox360)

        assertFalse(GamepadSkin.Xbox360 in repository.all())
    }

    @Test
    fun `each skin keeps its arrangement under its own key in its own file`() {
        val backing = mutableMapOf<String, Any?>()
        val (repository, context) = repositoryOver(backing)

        repository.put(GamepadSkin.Switch, arranged)
        repository.all()

        assertEquals(setOf("arrangement_switch"), backing.keys)
        verify { context.getSharedPreferences("pad_arrangements", Context.MODE_PRIVATE) }
        verify(exactly = 0) { context.getSharedPreferences(neq("pad_arrangements"), any()) }
    }

    @Test
    fun `every skin and every control reads back from the value it is stored under`() {
        for (control in PadControl.entries) {
            assertEquals(control, padControlFromStorage(control.toStorageValue()))
        }
        for (skin in GamepadSkin.entries) {
            assertEquals(skin, gamepadSkinFromStorage(skin.toStorageValue()))
        }
    }

    @Test
    fun `the storage values are the schema every backup carries`() {
        val controls = PadControl.entries.associateWith { it.toStorageValue() }
        val skins = GamepadSkin.entries.associateWith { it.toStorageValue() }

        assertEquals(
            mapOf(
                PadControl.LEFT_STICK to "left_stick",
                PadControl.RIGHT_STICK to "right_stick",
                PadControl.L3 to "l3",
                PadControl.R3 to "r3",
                PadControl.DPAD to "dpad",
                PadControl.FACE_BUTTONS to "face_buttons",
                PadControl.LB to "lb",
                PadControl.RB to "rb",
                PadControl.LT to "lt",
                PadControl.RT to "rt",
                PadControl.SELECT to "select",
                PadControl.START to "start",
                PadControl.HOME to "home",
                PadControl.TRACKPAD to "trackpad",
                PadControl.MIC_MUTE to "mic_mute",
            ),
            controls,
        )
        assertEquals(
            mapOf(
                GamepadSkin.Xbox to "xbox",
                GamepadSkin.Xbox360 to "xbox_360",
                GamepadSkin.PlayStation to "playstation",
                GamepadSkin.DualSense to "dualsense",
                GamepadSkin.Switch to "switch",
            ),
            skins,
        )
    }

    @Test
    fun `a control this build does not know is skipped and the rest are kept`() {
        val stored =
            """{"controls":[{"control":"back_paddle","x":0.1,"y":0.1},""" +
                """{"control":"home","size":150}]}"""
        val (repository, _) = repositoryOver(mutableMapOf("arrangement_xbox" to stored))

        val read = repository.all().getValue(GamepadSkin.Xbox)

        assertEquals(PadArrangement().withSize(PadControl.HOME, 150), read)
    }

    @Test
    fun `stored values out of range are held to the range`() {
        val stored = """{"controls":[{"control":"home","x":1.5,"y":-1.0,"size":500}]}"""
        val (repository, _) = repositoryOver(mutableMapOf("arrangement_xbox" to stored))

        val home = repository.all().getValue(GamepadSkin.Xbox).placementOf(PadControl.HOME)

        assertEquals(PadPoint(1f, 0f), home.centre)
        assertEquals(MAX_SIZE_PERCENT, home.sizePercent)
    }

    @Test
    fun `a centre stored with one coordinate is no centre`() {
        val stored = """{"controls":[{"control":"dpad","x":0.5,"size":120}]}"""
        val (repository, _) = repositoryOver(mutableMapOf("arrangement_xbox" to stored))

        val dpad = repository.all().getValue(GamepadSkin.Xbox).placementOf(PadControl.DPAD)

        assertNull(dpad.centre)
        assertEquals(120, dpad.sizePercent)
    }

    @Test
    fun `a document that cannot be read leaves that skin untouched and the others as they were`() {
        val readable = """{"controls":[{"control":"lb","hidden":true}]}"""
        val backing = mutableMapOf<String, Any?>("arrangement_xbox" to "not json", "arrangement_switch" to readable)
        val (repository, _) = repositoryOver(backing)

        val all = repository.all()

        assertEquals(mapOf(GamepadSkin.Switch to PadArrangement().withHidden(PadControl.LB, hidden = true)), all)
    }

    @Test
    fun `upright arrangements store under an orientation-qualified key without colliding with legacy landscape keys`() {
        val backing = mutableMapOf<String, Any?>()
        val (writer, _) = repositoryOver(backing)
        val uprightArrangement = PadArrangement().withSize(PadControl.DPAD, 120)

        writer.put(GamepadSkin.Switch, arranged, PadOrientation.LANDSCAPE)
        writer.put(GamepadSkin.Switch, uprightArrangement, PadOrientation.UPRIGHT)
        val (reader, _) = repositoryOver(backing)

        assertEquals(setOf("arrangement_switch", "arrangement_switch_upright"), backing.keys)
        assertEquals(
            mapOf(
                PadArrangementKey(GamepadSkin.Switch, PadOrientation.LANDSCAPE) to arranged,
                PadArrangementKey(GamepadSkin.Switch, PadOrientation.UPRIGHT) to uprightArrangement,
            ),
            reader.allByOrientation(),
        )
        assertEquals(mapOf(GamepadSkin.Switch to arranged), reader.all())
    }
}
