package me.zhanghai.android.files.app

import org.junit.Assert.assertEquals
import org.junit.Test

class CacheTrimTest {
    @Test
    fun leavingTheScreenIsNotLackOfMemory() {
        assertEquals(CacheTrim.NONE, cacheTrimFor(5)) // RUNNING_MODERATE
        assertEquals(CacheTrim.ALL, cacheTrimFor(10)) // RUNNING_LOW
        assertEquals(CacheTrim.ALL, cacheTrimFor(15)) // RUNNING_CRITICAL
        assertEquals(CacheTrim.HALF, cacheTrimFor(20)) // UI_HIDDEN
        assertEquals(CacheTrim.ALL, cacheTrimFor(40)) // BACKGROUND
        assertEquals(CacheTrim.ALL, cacheTrimFor(60)) // MODERATE
        assertEquals(CacheTrim.ALL, cacheTrimFor(80)) // COMPLETE
    }
}
