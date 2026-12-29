// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Android tells an app's notifications apart by tag and id, and a service's own has no tag: two services
// under one id write over each other's notification, as the Moonlight session and the PC's sound did.
class NotificationIdRulesTest {
    private val layout = discoverRepoLayout()
    private val sources = layout.productionKotlinFiles().associate { layout.relativePath(it) to it.readText() }
    private val ids = sources.flatMap { (path, source) -> notificationIdsIn(path, source) }

    @Test
    fun `every notification has an id of its own`() {
        assertTrue("the scan found $ids", ids.size > 1)
        assertEquals(emptyList<List<NotificationId>>(), sharingANumber(ids))
    }

    @Test
    fun `every notification is posted under an id the scan has seen`() {
        val names = ids.map(NotificationId::name).toSet()

        val unseen = sources.flatMap { (path, source) -> postsUnderNoneOf(names, source).map { line -> "$path:$line" } }

        assertEquals("declare the id in $HOME", emptyList<String>(), unseen)
    }

    @Test
    fun `ids with one number are caught, wherever and however each is declared`() {
        val service = "class A {\n    companion object {\n        private const val NOTIFICATION_ID = 0x1D16\n    }\n}\n"
        val notice = "internal const val SOUND_NOTICE_ID: Int = 7_446\n"
        val home = "internal const val LOW_BATTERY = 0x1D16\ninternal const val OTHER = 0x1D17\n"

        val found = notificationIdsIn("A.kt", service) + notificationIdsIn("B.kt", notice) + notificationIdsIn("a/$HOME", home)

        assertEquals(
            listOf(listOf("NOTIFICATION_ID", "SOUND_NOTICE_ID", "LOW_BATTERY")),
            sharingANumber(found).map { it.map(NotificationId::name) },
        )
    }

    @Test
    fun `a post under a bare number, or a name the scan does not know, is caught`() {
        val source =
            """
            import android.app.NotificationManager
            fun post(nm: NotificationManager, notificationId: Int) {
                nm.notify(KNOWN_NOTIFICATION_ID, built())
                ServiceCompat.startForeground(service, notificationId, built(), type)
                nm.notify(7, built())
                nm.notify("a tag", LOW_BATTERY, built())
                startForeground(0x1D16, built())
            }
            """.trimIndent()

        assertEquals(listOf(5, 6, 7), postsUnderNoneOf(setOf("KNOWN_NOTIFICATION_ID"), source))
    }
}

private data class NotificationId(
    val path: String,
    val name: String,
    val number: Int,
)

private const val HOME = "NotificationIds.kt"
private val CONSTANT = Regex("""(?m)^\s*(?:\w+ )?const val (\w+)\b[^=\n]*= *(\w+)""")
private val ID_NAME = Regex("""\w*(?:NOTIFICATION|NOTICE)_ID""")
private val POSTING_CALLS = setOf("notify", "startForeground")

// What StreamingService calls an id its caller chose.
private const val HANDED_ON = "notificationId"

// Every constant of NotificationIds.kt, and any elsewhere that is named like one of them.
private fun notificationIdsIn(
    path: String,
    source: String,
): List<NotificationId> =
    CONSTANT
        .findAll(source)
        .filter { path.endsWith("/$HOME") || ID_NAME.matches(it.groupValues[1]) }
        .map { NotificationId(path, name = it.groupValues[1], number = Integer.decode(it.groupValues[2].replace("_", ""))) }
        .toList()

private fun sharingANumber(ids: List<NotificationId>): List<List<NotificationId>> =
    ids.groupBy(NotificationId::number).values.filter { it.size > 1 }

private fun postsUnderNoneOf(
    names: Set<String>,
    source: String,
): List<Int> {
    val tokens = tokenizeKotlin(source)
    if (tokens.none(::isAndroidsNotificationApi)) return emptyList()
    val closings = matchParens(tokens).entries.associate { (close, open) -> open to close }
    val posts = tokens.indices.filter { tokens[it].text in POSTING_CALLS && it + 1 in closings }
    return posts
        .filter { post -> tokens.subList(post, closings.getValue(post + 1)).none { it.text in names || it.text == HANDED_ON } }
        .map { post -> tokens[post].line }
}

// Dish has a notify() of its own, for what it says on its screens.
private fun isAndroidsNotificationApi(token: Tok): Boolean = token.text.startsWith("NotificationManager") || token.text == "startForeground"
