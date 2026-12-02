/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import me.zhanghai.android.files.appmanager.debloat.DebloatList
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DebloaterTest {

    private fun asset(): File =
        File("src/main/assets/${DebloatList.ASSET}").takeIf { it.isFile }
            ?: File("app/src/main/assets/${DebloatList.ASSET}").takeIf { it.isFile }
            ?: error("bundled bloatware list not found")

    @Test
    fun `the bundled UAD list has every level and only known ones`() {
        val json = JSONObject(asset().readText())
        assertTrue("about 5,400 packages expected, got ${json.length()}", json.length() > 5000)
        val levels = HashMap<String, Int>()
        for (pkg in json.keys()) {
            val entry = json.getJSONObject(pkg)
            val removal = entry.getString("removal")
            assertTrue("$pkg has an unknown level $removal", DebloatList.Removal.of(removal) != null)
            levels[removal] = (levels[removal] ?: 0) + 1
            assertTrue("$pkg has no list", entry.getString("list").isNotEmpty())
        }
        assertEquals(setOf("Recommended", "Advanced", "Expert", "Unsafe"), levels.keys)
        // The package the E2E removes and restores on the emulator.
        assertEquals("Recommended", json.getJSONObject("com.android.egg").getString("removal"))
    }

    @Test
    fun `levels map from UAD names and are ordered from safest`() {
        assertEquals(DebloatList.Removal.RECOMMENDED, DebloatList.Removal.of("Recommended"))
        assertEquals(DebloatList.Removal.UNSAFE, DebloatList.Removal.of("Unsafe"))
        assertEquals(null, DebloatList.Removal.of("Delete"))
        assertTrue(DebloatList.Removal.RECOMMENDED.ordinal < DebloatList.Removal.UNSAFE.ordinal)
    }

    @Test
    fun `remove for this user keeps the APK and restore brings it back`() {
        assertEquals("pm uninstall -k --user 0 'com.a'", DebloatList.uninstallCommand("'com.a'"))
        assertEquals("cmd package install-existing --user 0 'com.a'", DebloatList.restoreCommand("'com.a'"))
    }

    @Test
    fun `an app removed for the user survives the list cache`() {
        val app = AppModel("A", "com.a", "1", 1, "/a.apk", emptyList(), "/d", 30, 23, 1, true, true, 1, 2,
            isInstalled = false)
        assertFalse(AppModel.fromJson(app.toJson()).isInstalled)
        assertTrue(AppModel.fromJson(app.copy(isInstalled = true).toJson()).isInstalled)
        // Caches written before the field existed: installed.
        assertTrue(AppModel.fromJson(JSONObject().put("pkg", "com.b")).isInstalled)
    }

    @Test
    fun `native code ABIs are read from the APKs lib folders`() {
        val dir = java.nio.file.Files.createTempDirectory("om_abi").toFile()
        try {
            val base = File(dir, "base.apk")
            ZipOutputStream(base.outputStream()).use { zip ->
                for (name in listOf("classes.dex", "lib/arm64-v8a/libfoo.so", "lib/arm64-v8a/libbar.so", "lib/x86_64/libfoo.so", "lib/readme.txt")) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(1); zip.closeEntry()
                }
            }
            val split = File(dir, "split_config.armeabi_v7a.apk")
            ZipOutputStream(split.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("lib/armeabi-v7a/libfoo.so")); zip.write(1); zip.closeEntry()
            }
            assertEquals(listOf("arm64-v8a", "x86_64", "armeabi-v7a"),
                AppInfoDetails.abisInApks(listOf(base.path, split.path, File(dir, "missing.apk").path, "")))
        } finally {
            dir.deleteRecursively()
        }
    }
}
