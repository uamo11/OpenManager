/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** "Uninstall app" opened nothing on Android 9+ (#a328): the system needs REQUEST_DELETE_PACKAGES. */
class AppUninstallTest {

    private fun file(path: String): File =
        File(path).takeIf { it.isFile } ?: File("app/$path").takeIf { it.isFile }
            ?: error("Could not locate $path from ${File(".").absolutePath}")

    @Test
    fun manifestAsksForTheUninstallPermission() {
        val manifest = file("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.REQUEST_DELETE_PACKAGES"))
    }

    @Test
    fun singleUninstallFallsBackToRootAndRefreshesTheList() {
        val source = file("src/main/java/me/zhanghai/android/files/appmanager/InstalledAppsActivity.kt").readText()
        assertTrue(source.contains("private fun uninstallOne(pkg: String)"))
        assertTrue(source.contains("pm uninstall \${pkg.escapeShellArg()}"))
        assertTrue(source.contains("pendingUninstall = pkg"))
        // No silent catch around the dialog any more.
        assertTrue(!source.contains("startActivity(intent)\n                } catch (_: Exception) {}"))
    }
}
