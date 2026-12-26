/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import org.junit.Assert.assertEquals
import org.junit.Test

class DualAppStoragesTest {
    @Test
    fun `the answer of the root shell leaves out the own user and what is not a storage`() {
        val lines = listOf(
            "0 /storage/emulated/0", "10 /data/media/10", "999 /storage/emulated/999", "", "sh: not found",
            "95 /data/media/999", "11", "12 /data/user/12"
        )
        assertEquals(
            listOf(DualAppStorage(10, "/data/media/10"), DualAppStorage(999, "/storage/emulated/999")),
            DualAppStorages.parse(lines, 0)
        )
    }
}
