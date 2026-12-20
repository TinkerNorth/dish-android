// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.core.net.moonlight.ServerInfo
import com.tinkernorth.dish.repository.mapBackedPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

// The persist-and-republish stores too small for a file each, plus the two in-memory note stores.
class SmallStoresTest {
    @Test
    fun `crash reporting defaults off and hydrates from prefs`() {
        assertFalse(CrashReportingStore(mapBackedPrefs().first).state.value)
        val (ctx, _) = mapBackedPrefs(mutableMapOf(CRASH_REPORTING_KEY to true))
        assertTrue(CrashReportingStore(ctx).state.value)
    }

    @Test
    fun `crash reporting setEnabled persists and republishes`() {
        val (ctx, backing) = mapBackedPrefs()
        val store = CrashReportingStore(ctx)

        store.setEnabled(true)

        assertEquals(true, backing[CRASH_REPORTING_KEY])
        assertTrue(store.state.value)
        verifyOnlyPrefsFile(ctx, USER_PREFERENCES_FILE)
    }

    @Test
    fun `AndroidManifest disables Firebase Crashlytics collection before Application onCreate`() {
        val manifest =
            generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
                .flatMap { sequenceOf(File(it, "src/main/AndroidManifest.xml"), File(it, "app/src/main/AndroidManifest.xml")) }
                .first { it.exists() }
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest)
        val metaData = doc.getElementsByTagName("meta-data")
        val value =
            (0 until metaData.length)
                .map { metaData.item(it) as Element }
                .firstOrNull { it.getAttribute("android:name") == "firebase_crashlytics_collection_enabled" }
                ?.getAttribute("android:value")
        assertEquals("false", value)

        val providers = doc.getElementsByTagName("provider")
        val firebaseProviderNode =
            (0 until providers.length)
                .map { providers.item(it) as Element }
                .firstOrNull { it.getAttribute("android:name") == "com.google.firebase.provider.FirebaseInitProvider" }
                ?.getAttribute("tools:node")
        assertEquals("remove", firebaseProviderNode)
    }

    @Test
    fun `onboarding starts incomplete and hydrates from prefs`() {
        assertFalse(OnboardingPreferenceStore(mapBackedPrefs().first).state.value.welcomeCompleted)
        val (ctx, _) = mapBackedPrefs(mutableMapOf(WELCOME_COMPLETED_KEY to true))
        assertTrue(OnboardingPreferenceStore(ctx).state.value.welcomeCompleted)
    }

    @Test
    fun `markWelcomeCompleted persists and republishes true`() {
        val (ctx, backing) = mapBackedPrefs()
        val store = OnboardingPreferenceStore(ctx)

        store.markWelcomeCompleted()

        assertEquals(true, backing[WELCOME_COMPLETED_KEY])
        assertTrue(store.state.value.welcomeCompleted)
        verifyOnlyPrefsFile(ctx, USER_PREFERENCES_FILE)
    }

    @Test
    fun `resetWelcome persists and republishes false`() {
        val (ctx, backing) = mapBackedPrefs(mutableMapOf(WELCOME_COMPLETED_KEY to true))
        val store = OnboardingPreferenceStore(ctx)

        store.resetWelcome()

        assertEquals(false, backing[WELCOME_COMPLETED_KEY])
        assertFalse(store.state.value.welcomeCompleted)
    }

    @Test
    fun `the banner store hydrates a dismissal and persists a new one`() {
        assertFalse(BluetoothPermissionBannerStore(mapBackedPrefs().first).state.value)
        val (ctx, backing) = mapBackedPrefs()
        val store = BluetoothPermissionBannerStore(ctx)

        store.markDismissed()

        assertEquals(true, backing[BANNER_DISMISSED_KEY])
        assertTrue(store.state.value)
        assertTrue(BluetoothPermissionBannerStore(ctx).state.value)
        verifyOnlyPrefsFile(ctx, USER_PREFERENCES_FILE)
    }

    private fun serverInfo(
        hostname: String,
        currentGame: Int,
    ) = ServerInfo(
        hostname = hostname,
        uniqueId = "u",
        pairStatus = 1,
        currentGame = currentGame,
        state = "SUNSHINE_SERVER_FREE",
        httpsPort = 47984,
        externalPort = null,
        mac = null,
        localIp = null,
        appVersion = "0.23",
        gfeVersion = null,
    )

    @Test
    fun `host facts are null before a probe and hold the latest note after`() {
        val store = MoonlightHostFactsStore()
        assertNull(store.factsFor("h"))

        store.note("h", serverInfo("PC", currentGame = 0), nowMs = 5L)
        store.note("h", serverInfo("PC", currentGame = 7), nowMs = 9L)

        val facts = store.factsFor("h")
        assertEquals("PC", facts?.hostname)
        assertEquals(7, facts?.currentGame)
        assertEquals(9L, facts?.probedAtMs)
        assertEquals("0.23", facts?.appVersion)
        assertNull(store.factsFor("other"))
    }

    @Test
    fun `forgetting a host drops its facts and keeps every other host's`() {
        val store = MoonlightHostFactsStore()
        store.note("h", serverInfo("PC", currentGame = 0), nowMs = 5L)
        store.note("other", serverInfo("Den", currentGame = 0), nowMs = 6L)

        store.forget("h")

        assertNull(store.factsFor("h"))
        assertEquals("Den", store.factsFor("other")?.hostname)
    }

    @Test
    fun `feedback activity counts per slot and keeps the latest kind`() {
        val store = FeedbackActivityStore()

        store.note("slot-1", FeedbackKind.RUMBLE, nowMs = 1L)
        store.note("slot-1", FeedbackKind.LIGHTBAR, nowMs = 2L)
        store.note("slot-2", FeedbackKind.MIC_LED, nowMs = 3L)

        assertEquals(FeedbackActivity(FeedbackKind.LIGHTBAR, atMs = 2L, count = 2L), store.snapshot()["slot-1"])
        assertEquals(FeedbackActivity(FeedbackKind.MIC_LED, atMs = 3L, count = 1L), store.snapshot()["slot-2"])
    }

    @Test
    fun `each feedback lane keeps its own count, last value and time`() {
        val store = FeedbackActivityStore()

        store.note("slot-1", FeedbackKind.RUMBLE, feedbackPair(32768, 0), nowMs = 1L)
        store.note("slot-1", FeedbackKind.RUMBLE, feedbackPair(100, 200), nowMs = 2L)
        store.note("slot-1", FeedbackKind.LIGHTBAR, feedbackRgb(0, 0, 255), nowMs = 3L)

        val lanes = store.lanes().getValue("slot-1")
        assertEquals(LaneActivity(count = 2L, value = feedbackPair(100, 200), atMs = 2L), lanes[FeedbackKind.RUMBLE])
        assertEquals(LaneActivity(count = 1L, value = feedbackRgb(0, 0, 255), atMs = 3L), lanes[FeedbackKind.LIGHTBAR])
        assertEquals(setOf(FeedbackKind.RUMBLE, FeedbackKind.LIGHTBAR), lanes.keys)
    }

    @Test
    fun `a pair and a colour unpack to the values they were packed from`() {
        val pair = feedbackPair(65535, 1)
        val rgb = feedbackRgb(1, 128, 255)

        assertEquals(65535, pairFirst(pair))
        assertEquals(1, pairSecond(pair))
        assertEquals(listOf(1, 128, 255), listOf(rgbRed(rgb), rgbGreen(rgb), rgbBlue(rgb)))
    }

    @Test
    fun `the latest kind is the last one noted even within one millisecond`() {
        val store = FeedbackActivityStore()

        store.note("slot-1", FeedbackKind.LIGHTBAR, nowMs = 5L)
        store.note("slot-1", FeedbackKind.RUMBLE, nowMs = 5L)

        assertEquals(FeedbackKind.RUMBLE, store.snapshot()["slot-1"]?.lastKind)
    }

    @Test
    fun `feedback activity with an empty slot id records nothing`() {
        val store = FeedbackActivityStore()

        store.note("", FeedbackKind.RUMBLE, nowMs = 1L)

        assertTrue(store.snapshot().isEmpty())
    }

    @Test
    fun `forget drops one slot's feedback activity`() {
        val store = FeedbackActivityStore()
        store.note("slot-1", FeedbackKind.RUMBLE, nowMs = 1L)
        store.note("slot-2", FeedbackKind.RUMBLE, nowMs = 1L)

        store.forget("slot-1")

        assertEquals(setOf("slot-2"), store.snapshot().keys)
    }

    @Test
    fun `a snapshot is a copy that later notes do not change`() {
        val store = FeedbackActivityStore()
        store.note("slot-1", FeedbackKind.RUMBLE, nowMs = 1L)
        val snapshot = store.snapshot()

        store.note("slot-1", FeedbackKind.RUMBLE, nowMs = 2L)

        assertEquals(1L, snapshot["slot-1"]?.count)
    }

    private companion object {
        const val CRASH_REPORTING_KEY = "crashlytics_collection_enabled"
        const val WELCOME_COMPLETED_KEY = "onboarding_welcome_completed"
        const val BANNER_DISMISSED_KEY = "bt_permission_banner_dismissed"
    }
}
