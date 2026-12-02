/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.running

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundControlTest {

    @Test
    fun restrictAndAllowSetBothAppOps() {
        assertEquals(
            "cmd appops set 'com.a' RUN_ANY_IN_BACKGROUND ignore; cmd appops set 'com.a' RUN_IN_BACKGROUND ignore",
            BackgroundControl.restrictCommand("com.a", true)
        )
        assertEquals(
            "cmd appops set 'com.a' RUN_ANY_IN_BACKGROUND allow; cmd appops set 'com.a' RUN_IN_BACKGROUND allow",
            BackgroundControl.restrictCommand("com.a", false)
        )
        assertEquals("cmd appops get 'com.a' RUN_ANY_IN_BACKGROUND", BackgroundControl.queryCommand("com.a"))
    }

    @Test
    fun packageNamesAreQuoted() {
        val cmd = BackgroundControl.hibernateCommand("a;reboot")
        assertEquals("am kill 'a;reboot'; am set-inactive 'a;reboot' true", cmd)
        assertEquals("am kill 'x'; am kill 'y'", BackgroundControl.closeCommand(listOf("x", "y")))
    }

    @Test
    fun parsesAppOpsOutput() {
        assertTrue(BackgroundControl.parseRestricted("RUN_ANY_IN_BACKGROUND: ignore; time=+2m3s ago"))
        assertTrue(BackgroundControl.parseRestricted("Uid mode: X\nRUN_ANY_IN_BACKGROUND: deny"))
        assertFalse(BackgroundControl.parseRestricted("RUN_ANY_IN_BACKGROUND: allow; time=+1s ago"))
        assertFalse(BackgroundControl.parseRestricted("No operations."))
        assertFalse(BackgroundControl.parseRestricted(""))
    }

    @Test
    fun closeCandidatesSkipSystemExcludedAndProtectedApps() {
        val list = listOf(
            RunningAppModel(pid = 10, uid = 10100, processName = "com.game", packageName = "com.game", label = "Game"),
            RunningAppModel(pid = 11, uid = 10100, processName = "com.game:push", packageName = "com.game", label = "Game"),
            RunningAppModel(pid = 12, uid = 10101, processName = "com.music", packageName = "com.music", label = "Music"),
            RunningAppModel(pid = 13, uid = 10102, processName = "com.launcher", packageName = "com.launcher", label = "Home"),
            RunningAppModel(pid = 14, uid = 1000, processName = "system", packageName = "android", label = "System", isSystem = true),
            RunningAppModel(pid = 15, uid = 10103, processName = "com.phone", packageName = "com.phone", label = "Phone", isSystem = true),
            RunningAppModel(pid = -1, uid = 10104, processName = "com.recent", packageName = "com.recent", label = "Recent"),
            RunningAppModel(pid = 16, uid = 0, processName = "sh", label = "sh", isApp = false)
        )
        assertEquals(
            listOf("com.game"),
            BackgroundControl.closeCandidates(list, excluded = setOf("com.music"), protectedPackages = setOf("com.launcher"))
        )
    }
}
