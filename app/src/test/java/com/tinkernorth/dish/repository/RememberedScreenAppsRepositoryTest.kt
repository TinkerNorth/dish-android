// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.repository

import android.util.Log
import com.tinkernorth.dish.architecture.interfaces.KeyedRepository
import com.tinkernorth.dish.architecture.testing.AbstractKeyedRepositoryContract
import com.tinkernorth.dish.core.model.RememberedScreenApp
import com.tinkernorth.dish.core.model.RememberedScreenApps
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.toScreenApp
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class RememberedScreenAppsRepositoryTest : AbstractKeyedRepositoryContract<String, RememberedScreenApps>() {
    private val json = Json { ignoreUnknownKeys = true }
    private val entry =
        RememberedScreenApps(
            id = "satellite:mid:m1",
            apps =
                listOf(
                    RememberedScreenApp("desktop", "desktop", "Desktop"),
                    RememberedScreenApp("steam", "steamBigPicture", "Steam Big Picture"),
                    RememberedScreenApp("custom", "", "Emulators"),
                ),
        )

    override fun newKeyedRepository(): KeyedRepository<String, RememberedScreenApps> =
        RememberedScreenAppsRepository(mapBackedPrefs().first, json)

    override fun keyFor(index: Int): String = "satellite:mid:$index"

    override fun newValue(key: String): RememberedScreenApps =
        RememberedScreenApps(key, listOf(RememberedScreenApp("desktop", "desktop", "Desktop")))

    @Test
    fun `remembered apps survive restart and convert back to ScreenApp with unknown kinds preserved`() {
        val (context, file) = mapBackedPrefs()
        val first = RememberedScreenAppsRepository(context, json)
        first.put(entry)
        val next = RememberedScreenAppsRepository(mapBackedPrefs(file).first, json)
        assertEquals(mapOf(entry.id to entry), next.entries.value)
        assertEquals(
            listOf(
                ScreenApp("desktop", ScreenAppKind.DESKTOP, "Desktop", running = false),
                ScreenApp("steam", ScreenAppKind.STEAM_BIG_PICTURE, "Steam Big Picture", running = false),
                ScreenApp("custom", ScreenAppKind.OTHER, "Emulators", running = false),
            ),
            next.get(entry.id)?.apps?.map(RememberedScreenApp::toScreenApp),
        )
    }

    @Test
    fun `putting the same apps again emits nothing new`() {
        val repo = RememberedScreenAppsRepository(mapBackedPrefs().first, json)
        repo.put(entry)
        val before = repo.entries.value
        repo.put(entry.copy())
        assertSame(before, repo.entries.value)
    }

    @Test
    fun `moving an id migrates apps without overwriting an existing entry`() {
        val repo = RememberedScreenAppsRepository(mapBackedPrefs().first, json)
        val second = RememberedScreenApps("satellite:mid:m2", listOf(RememberedScreenApp("desktop", "desktop", "Desktop")))
        repo.put(entry)
        repo.put(second)
        repo.move(entry.id, second.id)
        assertEquals(mapOf(second.id to second), repo.entries.value)
    }

    @Test
    fun `corrupt json reads as empty with a warning`() {
        mockkStatic(Log::class)
        try {
            every { Log.w(any<String>(), any<String>()) } returns 0
            val (context, _) = mapBackedPrefs(mutableMapOf("screen_apps" to "{broken"))
            assertEquals(emptyList<RememberedScreenApps>(), RememberedScreenAppsRepository(context, json).all())
            verify(exactly = 1) { Log.w("RememberedScreenApps", any<String>()) }
        } finally {
            unmockkStatic(Log::class)
        }
    }
}
