/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.detections

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectionsLogicTest {

    @Test
    fun runtimePermissionsCountOnlyWhenGranted() {
        val requested = arrayOf(
            "android.permission.READ_PHONE_STATE", "android.permission.ACCESS_FINE_LOCATION",
            "com.google.android.gms.permission.AD_ID", "android.permission.INTERNET",
            "android.permission.QUERY_ALL_PACKAGES"
        )
        val flags = intArrayOf(1 or 2, 1, 1, 1 or 2, 1 or 2) // REQUESTED=1, GRANTED=2
        assertEquals(
            listOf(IdentityPermission.PHONE_STATE, IdentityPermission.AD_ID, IdentityPermission.ALL_PACKAGES),
            IdentityPermission.active(requested, flags)
        )
        assertEquals(emptyList<IdentityPermission>(), IdentityPermission.active(null, null))
    }

    @Test
    fun appOpsCommandsAndTheirState() {
        assertEquals("cmd appops set 'com.a;x' READ_PHONE_STATE ignore",
            IdentityPermission.blockCommand("com.a;x", "READ_PHONE_STATE"))
        assertEquals("cmd appops set 'com.a' GET_ACCOUNTS default", IdentityPermission.restoreCommand("com.a", "GET_ACCOUNTS"))
        assertTrue(IdentityPermission.isBlocked("READ_PHONE_STATE: ignore; rejectTime=+2s ago"))
        assertFalse(IdentityPermission.isBlocked("READ_PHONE_STATE: allow; time=+1m ago"))
        assertFalse(IdentityPermission.isBlocked("No operations."))
    }

    @Test
    fun leftoverFoldersAreThoseOfAppsNotInstalled() {
        val found = ResidualFolders.find(
            listOf(
                "/storage/emulated/0/Android/data/com.gone.app",
                "/storage/emulated/0/Android/data/com.still.here",
                "/storage/emulated/0/Android/media/com.gone.app/",
                "/storage/emulated/0/com.leftover.tracker",
                "/storage/emulated/0/Download",
                "/storage/emulated/0/Android/data/com.android.chrome",
                "/storage/emulated/0/.hidden"
            ),
            setOf("com.still.here")
        )
        assertEquals(
            listOf(
                "/storage/emulated/0/Android/data/com.gone.app",
                "/storage/emulated/0/Android/media/com.gone.app",
                "/storage/emulated/0/com.leftover.tracker"
            ),
            found.map { it.path }
        )
        assertEquals("rm -rf '/storage/emulated/0/com.x'", ResidualFolders.deleteCommand(listOf("/storage/emulated/0/com.x", "/data/x")))
    }

    @Test
    fun accountsAreMasked() {
        val dump = """
            Accounts: 2
              Account {name=alice.smith@gmail.com, type=com.google}
              Account {name=bob, type=org.telegram.messenger}
        """.trimIndent()
        assertEquals(
            listOf("al••••••@gmail.com (com.google)", "bo• (org.telegram.messenger)"),
            DeviceSignals.parseAccounts(dump)
        )
    }
}
