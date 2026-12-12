/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Granting and revoking permissions from the components viewer (App Manager style). */
class PermissionToggleTest {

    private val wifi = PermissionToggle.Info(
        "android.permission.CHANGE_WIFI_STATE", PermissionToggle.Kind.APP_OP, "android:change_wifi_state"
    )
    private val overlay = PermissionToggle.Info(
        "android.permission.SYSTEM_ALERT_WINDOW", PermissionToggle.Kind.APP_OP, "android:system_alert_window",
        specialAccess = true
    )
    private val camera = PermissionToggle.Info("android.permission.CAMERA", PermissionToggle.Kind.RUNTIME, null)
    private val internet = PermissionToggle.Info("android.permission.INTERNET", PermissionToggle.Kind.FIXED, null)

    @Test
    fun theCommandsAreTheOnesAppManagerRuns() {
        assertEquals(
            "pm revoke 'com.example.app' 'android.permission.CAMERA'",
            PermissionToggle.command("com.example.app", camera, grant = false)
        )
        assertEquals(
            "pm grant 'com.example.app' 'android.permission.CAMERA'",
            PermissionToggle.command("com.example.app", camera, grant = true)
        )
        // Taking Wi-Fi control away: the op of CHANGE_WIFI_STATE, as with App Manager.
        assertEquals(
            "appops set 'com.example.app' 'android:change_wifi_state' ignore",
            PermissionToggle.command("com.example.app", wifi, grant = false)
        )
        assertEquals(
            "appops set 'com.example.app' 'android:change_wifi_state' allow",
            PermissionToggle.command("com.example.app", wifi, grant = true)
        )
        // Usage access: its op, not pm grant (the permission is also "development").
        val usage = PermissionToggle.Info(
            "android.permission.PACKAGE_USAGE_STATS", PermissionToggle.Kind.APP_OP, "android:get_usage_stats",
            specialAccess = true
        )
        assertEquals(
            "appops set 'com.example.app' 'android:get_usage_stats' allow",
            PermissionToggle.command("com.example.app", usage, grant = true)
        )
        assertEquals("android:get_usage_stats", PermissionToggle.knownOp(usage.permission))
        // permissionToOp gives null for these on Android 10+, but they have an op to change.
        assertEquals("android:change_wifi_state", PermissionToggle.knownOp(wifi.permission))
        assertEquals("android:wake_lock", PermissionToggle.knownOp("android.permission.WAKE_LOCK"))
        assertNull(PermissionToggle.knownOp(internet.permission))
        assertNull(PermissionToggle.command("com.example.app", internet, grant = false))
        assertEquals("appops get 'com.example.app'", PermissionToggle.readOpsCommand("com.example.app"))
    }

    @Test
    fun appOpsOutputIsReadByOpName() {
        // `appops get` on Android 10–14: the uid's modes first, then the package's.
        val output = """
            Uid mode: COARSE_LOCATION: foreground
            Uid mode: RUN_ANY_IN_BACKGROUND: ignore
            CHANGE_WIFI_STATE: ignore; time=+2m3s ago
            WAKE_LOCK: allow; time=+10s ago; duration=+1s
            RUN_ANY_IN_BACKGROUND: allow
            SYSTEM_ALERT_WINDOW: default
        """.trimIndent()
        val modes = PermissionToggle.parseOps(output)
        assertEquals("ignore", modes["CHANGE_WIFI_STATE"])
        assertEquals("allow", modes["WAKE_LOCK"])
        assertEquals("foreground", modes["COARSE_LOCATION"])
        // The uid denies it: the package's allow does not lift that.
        assertEquals("ignore", modes["RUN_ANY_IN_BACKGROUND"])
        assertEquals("default", modes["SYSTEM_ALERT_WINDOW"])
        assertTrue(PermissionToggle.parseOps("No operations.").isEmpty())
        assertEquals("CHANGE_WIFI_STATE", PermissionToggle.opName(wifi.op!!))
    }

    @Test
    fun aDefaultModeAllowsANormalPermissionAndDeniesSpecialAccess() {
        assertFalse(PermissionToggle.isAllowed("ignore", wifi))
        assertFalse(PermissionToggle.isAllowed("deny", wifi))
        assertTrue(PermissionToggle.isAllowed("allow", wifi))
        assertTrue(PermissionToggle.isAllowed(null, wifi))
        assertTrue(PermissionToggle.isAllowed("default", wifi))
        assertFalse(PermissionToggle.isAllowed(null, overlay))
        assertFalse(PermissionToggle.isAllowed("default", overlay))
        assertTrue(PermissionToggle.isAllowed("allow", overlay))
    }
}
