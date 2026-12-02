/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import me.zhanghai.android.files.appmanager.AppInfoDetails
import me.zhanghai.android.files.navigation.NavigationTitles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.0.53: any installer name, hide / unhide, renamed side panel entries. */
class InstallerExtrasTest {

    private val staged = listOf("0_base.apk" to 10L)

    @Test
    fun aChosenInstallerNameGoesInTheSession() {
        val galaxy = ApkInstallHelper.buildMultiApkPmSessionScript(
            "/data/local/tmp/x", staged, 35, asPlay = true, installer = "com.sec.android.app.samsungapps"
        )
        assertTrue(galaxy.contains("-i com.sec.android.app.samsungapps"))
        assertFalse(galaxy.contains("com.android.vending"))
        // Not a package name: ignored, nothing reaches the shell; Play still applies when asked.
        val bad = ApkInstallHelper.buildMultiApkPmSessionScript(
            "/data/local/tmp/x", staged, 35, asPlay = true, installer = "x; reboot"
        )
        assertTrue(bad.contains("-i com.android.vending"))
        assertFalse(bad.contains("reboot"))
    }

    @Test
    fun installerNamesAreValidated() {
        assertEquals("com.android.vending", ApkInstallHelper.validInstallerName("  com.android.vending "))
        assertEquals("a.b_c.D9", ApkInstallHelper.validInstallerName("a.b_c.D9"))
        assertNull(ApkInstallHelper.validInstallerName(""))
        assertNull(ApkInstallHelper.validInstallerName("vending"))
        assertNull(ApkInstallHelper.validInstallerName("com.x'y"))
        assertNull(ApkInstallHelper.validInstallerName("com.x \$(id)"))
        assertNull(ApkInstallHelper.validInstallerName("1com.x"))
    }

    @Test
    fun hideCommands() {
        assertEquals("pm hide 'com.a'", AppInfoDetails.hideCommand("'com.a'", true))
        assertEquals("pm unhide 'com.a'", AppInfoDetails.hideCommand("'com.a'", false))
        assertTrue(AppInfoDetails.hideSucceeded("Package com.a new hidden state: true", true))
        assertFalse(AppInfoDetails.hideSucceeded("Package com.a new hidden state: false", true))
        assertFalse(AppInfoDetails.hideSucceeded("Error: java.lang.SecurityException", true))
    }

    @Test
    fun navigationTitlesParse() {
        assertEquals(mapOf("navigation_installed_apps" to "Apps"),
            NavigationTitles.parse("{\"navigation_installed_apps\":\"Apps\",\"x\":\" \"}"))
        assertEquals(emptyMap<String, String>(), NavigationTitles.parse(""))
        assertEquals(emptyMap<String, String>(), NavigationTitles.parse("not json"))
    }
}
