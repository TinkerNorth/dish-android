// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.repository

import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadControl
import com.tinkernorth.dish.core.model.RememberedScreenApp
import com.tinkernorth.dish.core.model.RememberedScreenApps
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.net.moonlight.RememberedMoonlight
import com.tinkernorth.dish.source.store.GlobalStreamSettingsStore
import com.tinkernorth.dish.source.store.StickTestHistoryStore
import com.tinkernorth.dish.source.store.UsbPathPreferenceStore
import com.tinkernorth.dish.source.usb.PathChoice
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * X-15 regression guard: when a persisted JSON preference cannot be decoded (corrupt file,
 * interrupted write, or unknown future schema), reading must not crash AND subsequent mutations
 * must refuse to silently overwrite the unreadable stored payload until an explicit reset/clear.
 */
class CorruptStoreOverwriteProtectionTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `RememberedSatelliteRepository refuses to overwrite corrupt list until explicit clear`() {
        val corrupt = "{corrupt satellite list"
        val (ctx, backing) = mapBackedPrefs(mutableMapOf("satellite_list" to corrupt))
        val repo = RememberedSatelliteRepository(ctx, json)
        val sat =
            RememberedSatellite(
                id = "satellite:mid:new",
                name = "New PC",
                ip = "10.0.0.5",
                udpPort = 9876,
                pairPort = 9443,
                httpPort = 9443,
                machineId = "new",
            )

        repo.put(sat)
        repo.remove("satellite:mid:other")
        assertEquals("corrupt satellite_list must not be silently overwritten", corrupt, backing["satellite_list"])
        assertTrue(repo.all().isEmpty())

        repo.clear()
        assertFalse(backing.containsKey("satellite_list"))
        repo.put(sat)
        assertEquals(listOf(sat), repo.all())
    }

    @Test
    fun `RememberedMoonlightRepository refuses to overwrite corrupt host list until clear`() {
        val corrupt = "{corrupt moonlight list"
        val (ctx, backing) = mapBackedPrefs(mutableMapOf("moonlight_host_list" to corrupt))
        val repo = RememberedMoonlightRepository(ctx, json)
        val host =
            RememberedMoonlight(
                id = "moonlight:uid:1",
                name = "PC",
                address = "10.0.0.9",
                uniqueId = "1",
                paired = true,
            )

        repo.put(host)
        repo.remove("moonlight:uid:other")
        assertEquals(corrupt, backing["moonlight_host_list"])
        assertTrue(repo.all().isEmpty())

        repo.clear()
        repo.put(host)
        assertEquals(listOf(host), repo.all())
    }

    @Test
    fun `RememberedBtRepository refuses to overwrite corrupt list until clear`() {
        val corrupt = "{corrupt bt list"
        val (ctx, backing) = mapBackedPrefs(mutableMapOf("bt_list" to corrupt))
        val repo = RememberedBtRepository(ctx, json)
        val bt = RememberedBt(id = "bt:AA:BB", name = "Pad", mac = "AA:BB", profileName = "XBOX")

        repo.put(bt)
        repo.remove("bt:other")
        assertEquals(corrupt, backing["bt_list"])
        assertTrue(repo.all().isEmpty())

        repo.clear()
        repo.put(bt)
        assertEquals(listOf(bt), repo.all())
    }

    @Test
    fun `MoonlightBindingRepository refuses to overwrite corrupt binding list until clear`() {
        val corrupt = "{corrupt binding list"
        val (ctx, backing) = mapBackedPrefs(mutableMapOf("moonlight_binding_list" to corrupt))
        val repo = MoonlightBindingRepository(ctx, json)
        val binding = RememberedBinding("usb:1", "moonlight:uid:1", CONTROLLER_TYPE_PLAYSTATION)

        repo.put(binding)
        repo.remove("usb:other")
        assertEquals(corrupt, backing["moonlight_binding_list"])
        assertTrue(repo.all().isEmpty())

        repo.clear()
        repo.put(binding)
        assertEquals(listOf(binding), repo.all())
    }

    @Test
    fun `RememberedScreenAppsRepository refuses to overwrite corrupt list until clear`() {
        val corrupt = "{corrupt screen apps"
        val (ctx, backing) = mapBackedPrefs(mutableMapOf("screen_apps" to corrupt))
        val repo = RememberedScreenAppsRepository(ctx, json)
        val apps = RememberedScreenApps("satellite:mid:1", listOf(RememberedScreenApp("desktop", "desktop", "Desktop")))

        repo.put(apps)
        repo.remove("satellite:mid:other")
        assertEquals(corrupt, backing["screen_apps"])
        assertTrue(repo.all().isEmpty())

        repo.clear()
        repo.put(apps)
        assertEquals(listOf(apps), repo.all())
    }

    @Test
    fun `RememberedScreenGrantRepository refuses to overwrite corrupt list until clear`() {
        val corrupt = "{corrupt screen grants"
        val (ctx, backing) = mapBackedPrefs(mutableMapOf("screen_grants" to corrupt))
        val repo = RememberedScreenGrantRepository(ctx, json)
        val grant = RememberedScreenGrant("satellite:mid:1", granted = true)

        repo.put(grant)
        repo.remove("satellite:mid:other")
        assertEquals(corrupt, backing["screen_grants"])
        assertTrue(repo.all().isEmpty())

        repo.clear()
        repo.put(grant)
        assertEquals(listOf(grant), repo.all())
    }

    @Test
    fun `MotionPreferenceRepository and TrackpadPickRepository refuse to overwrite corrupt lists until clear`() {
        val corruptMotion = "{corrupt motion"
        val (motionCtx, motionBacking) = mapBackedPrefs(mutableMapOf("preferences" to corruptMotion))
        val motion = MotionPreferenceRepository(motionCtx, json)
        motion.put(MotionPreference("virtual", enabled = true))
        motion.remove("other")
        assertEquals(corruptMotion, motionBacking["preferences"])
        motion.clear()
        motion.put(MotionPreference("virtual", enabled = true))
        assertEquals(true, motion.get("virtual")?.enabled)

        val corruptTrackpad = "{corrupt trackpad"
        val (tpCtx, tpBacking) = mapBackedPrefs(mutableMapOf("preferences" to corruptTrackpad))
        val trackpad = TrackpadPickRepository(tpCtx, json)
        trackpad.put(TrackpadPickPreference("slot-1", "MOUSE"))
        trackpad.remove("other")
        assertEquals(corruptTrackpad, tpBacking["preferences"])
        trackpad.clear()
        trackpad.put(TrackpadPickPreference("slot-1", "MOUSE"))
        assertEquals("MOUSE", trackpad.get("slot-1")?.pick)
    }

    @Test
    fun `StickTestHistoryStore and UsbPathPreferenceStore refuse to overwrite corrupt maps`() {
        val corruptHistory = "{corrupt history"
        val (histCtx, histBacking) = mapBackedPrefs(mutableMapOf("records" to corruptHistory))
        val history = StickTestHistoryStore(histCtx, json)
        history.noteDrift("k", left = 0.1f, right = 0.2f, suggestedDeadzone = 0.15f, nowMs = 5L)
        assertEquals(corruptHistory, histBacking["records"])
        assertNull(history.recordFor("k"))

        val corruptUsb = "{corrupt usb choices"
        val (usbCtx, usbBacking) = mapBackedPrefs(mutableMapOf("usb_path_choices" to corruptUsb))
        val usb = UsbPathPreferenceStore(usbCtx)
        usb.setChoice(0x045E, 0x028E, PathChoice.Direct)
        assertEquals(corruptUsb, usbBacking["usb_path_choices"])
        assertNull(usb.choiceFor(0x045E, 0x028E))
    }

    @Test
    fun `PadArrangementRepository protects corrupt skin key while healthy skins remain writable`() {
        val corrupt = "{corrupt xbox arrangement"
        val (ctx, backing) = mapBackedPrefs(mutableMapOf("arrangement_xbox" to corrupt))
        val repo = PadArrangementRepository(ctx, json)
        val arrangement = PadArrangement().withSize(PadControl.HOME, 120)

        repo.put(GamepadSkin.Xbox, arrangement)
        assertEquals(corrupt, backing["arrangement_xbox"])

        repo.put(GamepadSkin.Switch, arrangement)
        assertEquals(arrangement, repo.all()[GamepadSkin.Switch])

        repo.remove(GamepadSkin.Xbox)
        repo.put(GamepadSkin.Xbox, arrangement)
        assertEquals(arrangement, repo.all()[GamepadSkin.Xbox])
    }

    @Test
    fun `GlobalStreamSettingsStore refuses to overwrite corrupt defaults until explicit reset`() {
        val corrupt = "{corrupt stream defaults"
        val (ctx, backing) = mapBackedPrefs(mutableMapOf(GlobalStreamSettingsStore.PREF_DEFAULTS to corrupt))
        val store = GlobalStreamSettingsStore(ctx)

        store.update(StreamQuickSettings(bitrateMbps = 40))
        assertEquals(corrupt, backing[GlobalStreamSettingsStore.PREF_DEFAULTS])

        store.reset()
        store.update(StreamQuickSettings(bitrateMbps = 40))
        assertEquals(40, store.state.value.bitrateMbps)
    }
}
