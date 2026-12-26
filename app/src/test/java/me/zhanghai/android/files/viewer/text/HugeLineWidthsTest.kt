/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class HugeLineWidthsTest {
    private var measured = 0

    // Halves of pixels, so that the sums are exact and both ways must agree to the last bit.
    private val measurer = object : FastLineMeasurer.CharMeasurer {
        override fun asciiWidth(ch: Char): Float { measured++; return 4f + (ch.code % 13) * 0.5f }
        override fun measureCluster(chars: CharArray, offset: Int, count: Int): Float {
            measured++
            return if (count == 2) 21f else 12.5f
        }
    }

    private fun randomLine(random: Random, length: Int): CharArray {
        val text = StringBuilder()
        while (text.length < length) {
            when (random.nextInt(12)) {
                0 -> text.append("\uD83D\uDE00")
                1 -> text.append('ñ')
                else -> text.append((32 + random.nextInt(95)).toChar())
            }
        }
        return text.toString().toCharArray()
    }

    @Test
    fun givesTheSameAnswersAsAddingUpTheLine() {
        val random = Random(20261226)
        val chars = randomLine(random, 60_000)
        val widths = HugeLineWidths(measurer)
        val total = FastLineMeasurer.measureRange(chars, chars.size, 0, chars.size, measurer)
        // From the end first: the blocks are measured only as far as asked.
        repeat(400) { step ->
            var start = if (step % 2 == 0) 0 else random.nextInt(chars.size)
            if (start > 0 && Character.isLowSurrogate(chars[start])) start--
            var end = start + random.nextInt(chars.size - start + 1)
            if (end < chars.size && Character.isLowSurrogate(chars[end])) end++
            assertEquals(
                FastLineMeasurer.measureRange(chars, chars.size, start, end, measurer),
                widths.range(chars, chars.size, start, end, 1, 1), 0f
            )
            val target = random.nextFloat() * total
            for (forLast in booleanArrayOf(false, true)) {
                assertEquals(
                    FastLineMeasurer.findDesiredVisibleChar(
                        chars, chars.size, start, end, target, forLast, measurer
                    ),
                    widths.find(chars, chars.size, start, end, target, forLast, 1, 1)
                )
            }
        }
    }

    @Test
    fun anEditOrANewFontMeasuresAgain() {
        val chars = CharArray(20_000) { 'a' }
        val widths = HugeLineWidths(measurer)
        val before = widths.range(chars, chars.size, 0, chars.size, 1, 1)
        chars.fill('b', 100, 200)
        val after = widths.range(chars, chars.size, 0, chars.size, 2, 1)
        assertEquals(before + 50f, after, 0f)
        measured = 0
        widths.range(chars, chars.size, 0, chars.size, 2, 2)
        assertTrue(measured >= chars.size)
    }

    /** What a frame asks near the end of a line of a million characters. */
    @Test
    fun aFrameNearTheEndReadsOnlySomeBlocks() {
        val chars = CharArray(1_000_000) { 'a' + it % 26 }
        val widths = HugeLineWidths(measurer)
        val width = widths.range(chars, chars.size, 0, chars.size, 1, 1)
        measured = 0
        repeat(10) {
            widths.find(chars, chars.size, 0, chars.size, width - 700f, false, 1, 1)
            widths.find(chars, chars.size, 0, chars.size, width - 10f, true, 1, 1)
            widths.range(chars, chars.size, 0, chars.size - 50 - it, 1, 1)
        }
        assertTrue("measured $measured characters", measured < 30 * 2 * HugeLineWidths.BLOCK)
    }
}
