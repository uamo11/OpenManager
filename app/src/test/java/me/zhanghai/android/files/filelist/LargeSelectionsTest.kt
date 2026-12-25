package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LargeSelectionsTest {
    @Test
    fun aSelectionKeepsItsKeyAndTheOldestLeaves() {
        val first = FileItemSet()
        val second = FileItemSet()
        val third = FileItemSet()
        val firstKey = LargeSelections.keep(first)
        val secondKey = LargeSelections.keep(second)
        assertNotEquals(firstKey, secondKey)
        // Saved again, it is the same one and now the most recent.
        assertEquals(firstKey, LargeSelections.keep(first))
        assertSame(first, LargeSelections.get(firstKey))
        LargeSelections.keep(third)
        assertNull(LargeSelections.get(secondKey))
        assertSame(first, LargeSelections.get(firstKey))
        // A key from a process that died finds nothing.
        assertNull(LargeSelections.get("00000000-0000-0000-0000-000000000000"))
    }
}
