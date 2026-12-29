// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// What a backup carries to another phone. Some files describe this phone alone: the satellite keys,
// and what Android here has been asked about notifications, which a restore would claim was asked
// on the new phone too.
class BackupRulesTest {
    private val xmlDir: File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main/res/xml"), File(it, "app/src/main/res/xml")) }
            .first { File(it, "backup_rules.xml").exists() }

    private fun excludes(
        rules: String,
        file: String,
    ): Boolean = rules.contains("<exclude domain=\"sharedpref\" path=\"$file.xml\" />")

    private fun section(
        rules: String,
        tag: String,
    ): String = rules.substringAfter("<$tag>").substringBefore("</$tag>")

    @Test
    fun `the notification asks stay out of the backups of older Androids`() {
        val legacy = File(xmlDir, "backup_rules.xml").readText()

        assertTrue(excludes(legacy, NOTIFICATION_ASKS_FILE))
    }

    @Test
    fun `the notification asks stay out of cloud backup and device transfer`() {
        val rules = File(xmlDir, "data_extraction_rules.xml").readText()

        assertTrue(excludes(section(rules, "cloud-backup"), NOTIFICATION_ASKS_FILE))
        assertTrue(excludes(section(rules, "device-transfer"), NOTIFICATION_ASKS_FILE))
    }

    @Test
    fun `the satellite keys stay out of every backup`() {
        val legacy = File(xmlDir, "backup_rules.xml").readText()
        val rules = File(xmlDir, "data_extraction_rules.xml").readText()

        assertTrue(excludes(legacy, CONNECTION_STORE_FILE))
        assertTrue(excludes(section(rules, "cloud-backup"), CONNECTION_STORE_FILE))
        assertTrue(excludes(section(rules, "device-transfer"), CONNECTION_STORE_FILE))
    }

    @Test
    fun `universalTv manifest does not force allowBackup false on phone and tablet installs`() {
        val universalTvManifest =
            xmlDir.parentFile
                ?.parentFile
                ?.parentFile
                ?.resolve("universalTv/AndroidManifest.xml")
                ?.readText()
                .orEmpty()

        assertTrue("expected universalTv/AndroidManifest.xml to exist", universalTvManifest.isNotEmpty())
        assertFalse(universalTvManifest.contains("android:allowBackup=\"false\""))
        assertFalse(universalTvManifest.contains("tools:replace=\"android:allowBackup\""))
    }

    private companion object {
        const val CONNECTION_STORE_FILE = "connection_store"
    }
}
