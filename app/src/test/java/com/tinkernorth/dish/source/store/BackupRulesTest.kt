// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.architecture.discoverRepoLayout
import com.tinkernorth.dish.architecture.productionKotlinFiles
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.connection.SatelliteDeviceIdentity
import com.tinkernorth.dish.source.connection.moonlight.MoonlightDeviceIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// What a backup carries to another phone. Some files describe this phone alone: the satellite keys,
// what Android here has been asked about notifications and the local network, which a restore would
// claim was asked on the new phone too, and the ids a PC knows this phone by.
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
    fun `the ids a PC knows this phone by stay out of every backup`() {
        val legacy = File(xmlDir, "backup_rules.xml").readText()
        val rules = File(xmlDir, "data_extraction_rules.xml").readText()

        for (file in listOf(SATELLITE_IDENTITY_FILE, MOONLIGHT_IDENTITY_FILE)) {
            assertTrue("$file on older Androids", excludes(legacy, file))
            assertTrue("$file in cloud backup", excludes(section(rules, "cloud-backup"), file))
            assertTrue("$file in device transfer", excludes(section(rules, "device-transfer"), file))
        }
    }

    @Test
    fun `a satellite knows this phone by an id in the file backups leave out`() {
        val (ctx, backing) = mapBackedPrefs()

        val id = SatelliteDeviceIdentity(ctx).deviceId

        assertEquals(mapOf<String, Any?>("deviceId" to id), backing)
        verifyOnlyPrefsFile(ctx, SATELLITE_IDENTITY_FILE)
    }

    @Test
    fun `a Moonlight host knows this phone by an id in the file backups leave out`() {
        val (ctx, backing) = mapBackedPrefs()

        val id = MoonlightDeviceIdentity(ctx).deviceId

        assertEquals(mapOf<String, Any?>("uniqueid" to id), backing)
        verifyOnlyPrefsFile(ctx, MOONLIGHT_IDENTITY_FILE)
    }

    // Android backs up every file the rules do not name, so a new one goes to a person's next phone
    // unless somebody decides that it should not.
    @Test
    fun `every preferences file is known to travel or to stay on this phone`() {
        val files = discoverRepoLayout().productionKotlinFiles()
        val shared = constantsIn(files.single { it.name == "AppModule.kt" }.readText())

        val opened = files.flatMap { prefsFilesOpenedIn(it.readText(), shared) }.toSet()

        assertEquals((TRAVELS + STAYS).sorted(), opened.sorted())
    }

    @Test
    fun `what stays on this phone is out of every backup and nothing else is`() {
        val legacy = File(xmlDir, "backup_rules.xml").readText()
        val rules = File(xmlDir, "data_extraction_rules.xml").readText()

        for (backup in listOf(legacy, section(rules, "cloud-backup"), section(rules, "device-transfer"))) {
            assertEquals(STAYS, (TRAVELS + STAYS).filter { excludes(backup, it) }.toSet())
        }
    }

    @Test
    fun `the scan follows a name to its file, and names what it cannot follow`() {
        val source =
            """
            const val PREFS_NAME = "one"
            private const val OTHER_NAME = USER_PREFERENCES_NAME
            fun open(context: Context, handedIn: String) {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                context.getSharedPreferences(Store.OTHER_NAME, Context.MODE_PRIVATE)
                context.getSharedPreferences("three", Context.MODE_PRIVATE)
                context.getSharedPreferences(handedIn, Context.MODE_PRIVATE)
            }
            """.trimIndent()

        val opened = prefsFilesOpenedIn(source, shared = mapOf("USER_PREFERENCES_NAME" to "\"two\""))

        assertEquals(listOf("one", "two", "three", "handedIn"), opened)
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

    @Test
    fun `PRIVACY_md names every SharedPreferences file and persistent disk cache`() {
        val privacyText = File(discoverRepoLayout().repoDir, "PRIVACY.md").readText()
        val missingPrefs = (TRAVELS + STAYS).sorted().filterNot { "$it.xml" in privacyText }
        assertEquals("SharedPreferences files missing from PRIVACY.md", emptyList<String>(), missingPrefs)
        assertTrue("PRIVACY.md should document cache/app_art/", "cache/app_art/" in privacyText)
    }

    private companion object {
        const val CONNECTION_STORE_FILE = "connection_store"

        // How a person set Dish up, and what it learned about their PCs and controllers.
        val TRAVELS =
            setOf(
                USER_PREFERENCES_FILE,
                "dish_global_stream_settings",
                "dish_host_network_prefs",
                "dish_per_game_stream_settings",
                "dish_play_control_mode",
                "dish_stream_quick_settings",
                "motion_preferences",
                "pad_arrangements",
                "stick_test_history",
                "trackpad_pick_preferences",
            )

        // What is true of this phone alone.
        val STAYS =
            setOf(
                CONNECTION_STORE_FILE,
                NOTIFICATION_ASKS_FILE,
                LOCAL_NETWORK_ASKS_FILE,
                SATELLITE_IDENTITY_FILE,
                MOONLIGHT_IDENTITY_FILE,
            )
    }
}

private val OPENING = Regex("""getSharedPreferences\(\s*(?:\w+\.)*(\w+|"\w+")""")
private val CONSTANT = Regex("""const val (\w+) = (\w+|"\w+")""")

private fun constantsIn(source: String): Map<String, String> = CONSTANT.findAll(source).associate { it.groupValues[1] to it.groupValues[2] }

private fun prefsFilesOpenedIn(
    source: String,
    shared: Map<String, String>,
): List<String> {
    val constants = shared + constantsIn(source)
    return OPENING.findAll(source).map { fileBehind(it.groupValues[1], constants) }.toList()
}

private fun fileBehind(
    name: String,
    constants: Map<String, String>,
): String {
    val value = constants[name] ?: return name.trim('"')
    return fileBehind(value, constants - name)
}
