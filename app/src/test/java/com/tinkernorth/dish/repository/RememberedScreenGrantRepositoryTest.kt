// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.repository

import android.util.Log
import com.tinkernorth.dish.architecture.interfaces.KeyedRepository
import com.tinkernorth.dish.architecture.testing.AbstractKeyedRepositoryContract
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class RememberedScreenGrantRepositoryTest : AbstractKeyedRepositoryContract<String, RememberedScreenGrant>() {
    private val json = Json { ignoreUnknownKeys = true }
    private val granted = RememberedScreenGrant("satellite:mid:m1", granted = true)
    private val denied = RememberedScreenGrant("satellite:mid:m2", granted = false, denyReason = "disabledByHost")

    override fun newKeyedRepository(): KeyedRepository<String, RememberedScreenGrant> =
        RememberedScreenGrantRepository(mapBackedPrefs().first, json)

    override fun keyFor(index: Int): String = "satellite:mid:$index"

    override fun newValue(key: String): RememberedScreenGrant = RememberedScreenGrant(key, granted = false, denyReason = "for $key")

    @Test
    fun `an answer is there at the next start, and only that one fact is stored`() {
        val (context, file) = mapBackedPrefs()
        val first = RememberedScreenGrantRepository(context, json)
        first.put(granted)
        first.put(denied)
        assertEquals(
            """[{"id":"satellite:mid:m1","granted":true},{"id":"satellite:mid:m2","granted":false,"denyReason":"disabledByHost"}]""",
            file["screen_grants"],
        )
        val next = RememberedScreenGrantRepository(mapBackedPrefs(file).first, json)
        assertEquals(mapOf(granted.id to granted, denied.id to denied), next.entries.value)
    }

    @Test
    fun `the last answer stands, and the same one again changes nothing`() {
        val repo = RememberedScreenGrantRepository(mapBackedPrefs().first, json)
        repo.put(granted)
        val before = repo.entries.value
        repo.put(granted.copy())
        assertSame(before, repo.entries.value)
        repo.put(granted.copy(granted = false, denyReason = "backendUnavailable"))
        assertEquals("backendUnavailable", repo.get(granted.id)?.denyReason)
    }

    @Test
    fun `a new id keeps the answer it already has`() {
        val repo = RememberedScreenGrantRepository(mapBackedPrefs().first, json)
        repo.put(granted)
        repo.put(denied)
        repo.move(granted.id, denied.id)
        assertEquals(mapOf(denied.id to denied), repo.entries.value)
        repo.move("unknown", "satellite:mid:m3")
        assertEquals(mapOf(denied.id to denied), repo.entries.value)
    }

    @Test
    fun `a file that does not read is an empty one, with a trace`() {
        mockkStatic(Log::class)
        try {
            every { Log.w(any<String>(), any<String>()) } returns 0
            val (context, _) = mapBackedPrefs(mutableMapOf("screen_grants" to "{not json"))
            assertEquals(emptyList<RememberedScreenGrant>(), RememberedScreenGrantRepository(context, json).all())
            verify(exactly = 1) { Log.w("RememberedScreenGrants", any<String>()) }
        } finally {
            unmockkStatic(Log::class)
        }
    }
}
