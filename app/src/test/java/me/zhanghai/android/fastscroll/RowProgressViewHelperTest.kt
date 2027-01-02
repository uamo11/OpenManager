/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.fastscroll

import me.zhanghai.android.fastscroll.RowProgressViewHelper.Companion.STEPS
import me.zhanghai.android.fastscroll.RowProgressViewHelper.Companion.fractionAt
import me.zhanghai.android.fastscroll.RowProgressViewHelper.Companion.offsetOf
import me.zhanghai.android.fastscroll.RowProgressViewHelper.Companion.rowOf
import me.zhanghai.android.fastscroll.RowProgressViewHelper.Companion.scrollableRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RowProgressViewHelperTest {
    /** Where the thumb is with a screen of [screen] pixels that starts at pixel [y] of the rows. */
    private fun offsetAt(heights: List<Int>, screen: Int, y: Int): Int {
        fun rowsAt(edge: Int): Float {
            var top = 0
            heights.forEachIndexed { row, height ->
                if (edge <= top + height) return row + fractionAt(edge, top, top + height)
                top += height
            }
            return heights.size.toFloat()
        }
        val above = rowsAt(y)
        return offsetOf(above, scrollableRows(heights.size, rowsAt(y + screen) - above))
    }

    @Test
    fun theThumbNeverGoesBackWithRowsOfTwoHeights() {
        val heights = List(300) { if (it % 7 == 0 || it in 250..270) 96 else 56 }
        val last = heights.sum() - 900
        val offsets = (0..last).map { offsetAt(heights, 900, it) }
        assertEquals(0, offsets.first())
        assertEquals(STEPS, offsets.last())
        // By no more than what float rounds; before, it jumped by half of the screen.
        offsets.zipWithNext { a, b -> assertTrue("$a then $b", b >= a - STEPS / 10_000) }
        assertTrue(offsets.zipWithNext { a, b -> b - a }.max() < STEPS / 1_000)
    }

    @Test
    fun whatFitsIsNotScrolled() {
        assertEquals(0f, scrollableRows(5, 5f), 0f)
        assertEquals(0, offsetOf(0f, 0f))
    }

    @Test
    fun theThumbGoesWhereItIsDragged() {
        val scrollable = scrollableRows(5_000, 12.5f)
        for (offset in listOf(0, 1, 123_456, STEPS / 2, STEPS)) {
            assertEquals(offset.toFloat(), offsetOf(rowOf(offset, scrollable), scrollable).toFloat(), 2f)
        }
    }
}
