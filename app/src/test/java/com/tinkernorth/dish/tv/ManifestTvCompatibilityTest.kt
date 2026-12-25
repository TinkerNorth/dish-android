// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ManifestTvCompatibilityTest {
    private val appDir: File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "app"), it) }
            .first { File(it, "src/main/AndroidManifest.xml").isFile }

    @Test
    fun `main manifest keeps mobile bundle TV-free, declares banner, and never requires handheld hardware`() {
        val mainManifest = File(appDir, "src/main/AndroidManifest.xml").readText()
        assertTrue(mainManifest.contains("""android:banner="@drawable/tv_banner""""))
        assertTrue(mainManifest.contains("""android:name="android.hardware.touchscreen" android:required="false""""))
        assertTrue(mainManifest.contains("""android:name="android.hardware.faketouch" android:required="false""""))
        assertTrue(mainManifest.contains("""android:name="android.hardware.gamepad" android:required="false""""))
        assertTrue(mainManifest.contains("""android:name="android.hardware.usb.host" android:required="false""""))
        assertTrue(mainManifest.contains("""android:name="android.hardware.bluetooth" android:required="false""""))
        assertTrue(mainManifest.contains("""android:name="android.hardware.microphone" android:required="false""""))
        assertTrue(mainManifest.contains("""android:name=".ui.web.WebAddressActivity""""))
        assertFalse(
            "Main manifest must leave LEANBACK_LAUNCHER to universalTv/playTv overlays so Play phone bundle stays mobile-only",
            mainManifest.contains("LEANBACK_LAUNCHER"),
        )
        assertFalse(
            "Main manifest must leave android.software.leanback to overlays so Play phone bundle never declares leanback",
            mainManifest.contains("android.software.leanback"),
        )
    }

    @Test
    fun `universalTv overlay supports both phones and TVs while playTv overlay requires leanback`() {
        val universal = File(appDir, "src/universalTv/AndroidManifest.xml").readText()
        assertTrue(universal.contains("""android:name="android.software.leanback""""))
        assertTrue(universal.contains("""android:required="false""""))
        assertTrue(universal.contains("android.intent.category.LEANBACK_LAUNCHER"))

        val playTv = File(appDir, "src/playTv/AndroidManifest.xml").readText()
        assertTrue(playTv.contains("""android:name="android.software.leanback""""))
        assertTrue(playTv.contains("""android:required="true""""))
        assertTrue(playTv.contains("android.intent.category.LEANBACK_LAUNCHER"))
    }

    @Test
    fun `build gradle wires non-colliding Play TV versionCode and distinct manifests per distribution`() {
        val gradle = File(appDir, "build.gradle.kts").readText()
        assertTrue(gradle.contains("""providers.gradleProperty("dish.playFormFactor")"""))
        assertTrue(gradle.contains("val playTvVersionCodeOffset = 100_000_000"))
        assertTrue(gradle.contains("""manifest.srcFile("src/universalTv/AndroidManifest.xml")"""))
        assertTrue(gradle.contains("""manifest.srcFile("src/playTv/AndroidManifest.xml")"""))
    }

    @Test
    fun `xhdpi TV banner asset is a 320x180 opaque RGB PNG`() {
        val banner = File(appDir, "src/main/res/drawable-xhdpi/tv_banner.png")
        assertTrue("Expected xhdpi tv_banner.png at ${banner.absolutePath}", banner.isFile)
        val bytes = banner.readBytes()
        assertTrue("Banner must be a valid PNG", bytes.size >= 26)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        assertEquals(320, buf.getInt(16))
        assertEquals(180, buf.getInt(20))
        val colorType = bytes[25].toInt() and 0xFF
        assertFalse("TV banner must be opaque (no alpha channel)", colorType == 4 || colorType == 6)
    }
}
