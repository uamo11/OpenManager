/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Test

class FileMenuOrderTest {
    private val usual = FileMenuOrder.entries.toList()

    @Test
    fun theUsualOrderIsNotStored() {
        assertEquals("", FileMenuOrder.format(usual))
        assertEquals(usual, FileMenuOrder.parse(""))
    }

    @Test
    fun anOrderIsReadAsItWasStored() {
        val order = usual.reversed()
        assertEquals(order, FileMenuOrder.parse(FileMenuOrder.format(order)))
    }

    /** Of another version, or changed by hand in a copy of the settings. */
    @Test
    fun noPlaceIsLostOrRepeated() {
        val order = FileMenuOrder.parse("SHARE,GONE,,SHARE,COPY")
        assertEquals(listOf(FileMenuOrder.SHARE, FileMenuOrder.COPY), order.take(2))
        assertEquals(usual.toSet(), order.toSet())
        assertEquals(usual.size, order.size)
    }

    @Test
    fun theUsersOfAndroidAreRead() {
        val users = InstallForUsers.parseUsers(
            "Users:\n\tUserInfo{0:Owner:4c13} running\n\tUserInfo{10:Work: mine:1030} running\n\tUserInfo{999:分身:801010}\n"
        )
        assertEquals(listOf(0 to "Owner", 10 to "Work: mine", 999 to "分身"), users.map { it.id to it.name })
        assertEquals(emptyList<Int>(), InstallForUsers.parseUsers("Error: java.lang.SecurityException").map { it.id })
    }
}
