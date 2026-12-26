/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import io.github.rosemoe.sora.graphics.Paint as SoraPaint
import io.github.rosemoe.sora.text.ContentLine

/**
 * The paint of the editor's text, with exact character widths.
 *
 * [android.graphics.Paint.measureText] rounds up to whole pixels. The basic display mode (files
 * with a huge line) adds up widths measured one character at a time, so its rows were wider than
 * the same text drawn at once, and every character had to be drawn on its own: about 2000 drawing
 * calls per frame, 100 ms on a modest phone.
 */
class OmTextPaint(renderFunctionCharacters: Boolean) : SoraPaint(renderFunctionCharacters) {
    /** Answers for long pieces of a line without adding them up; null: not available. */
    interface LongRuns {
        fun width(chars: CharArray, start: Int, end: Int): Float
        fun offsetAt(line: ContentLine, start: Int, end: Int, advance: Float): Int
    }

    var longRuns: LongRuns? = null

    // Only the char[] variant, the one characters are measured with: the width of a space stays as
    // it was.
    override fun measureText(text: CharArray, index: Int, count: Int): Float =
        if (count <= 0) 0f else exactWidth(this, text, index, count)

    // The library takes the tabs out of the text it measures and adds "tab size - this" for each.
    override fun measureText(text: String): Float = if (text == "\t") 0f else super.measureText(text)

    override fun myGetTextRunAdvances(
        chars: CharArray,
        index: Int,
        count: Int,
        contextIndex: Int,
        contextCount: Int,
        isRtl: Boolean,
        advances: FloatArray?,
        advancesIndex: Int,
        fast: Boolean
    ): Float {
        val longRuns = longRuns
        if (fast && advances == null && count > LONG_RUN && longRuns != null) {
            return longRuns.width(chars, index, index + count)
        }
        return super.myGetTextRunAdvances(
            chars, index, count, contextIndex, contextCount, isRtl, advances, advancesIndex, fast
        )
    }

    /**
     * The character at [advance], as in the normal mode. In the basic one the library gave the
     * character before it, so a tap put the cursor one letter to the left.
     */
    override fun findOffsetByRunAdvance(
        text: ContentLine,
        start: Int,
        end: Int,
        advance: Float,
        fast: Boolean
    ): Int {
        if (!fast) return super.findOffsetByRunAdvance(text, start, end, advance, false)
        val longRuns = longRuns
        if (end - start > LONG_RUN && longRuns != null) return longRuns.offsetAt(text, start, end, advance)
        val chars = text.backingCharArray
        var width = 0f
        var i = start
        while (i < end) {
            val step = FastLineMeasurer.clusterLength(chars, i, end)
            width += super.myGetTextRunAdvances(chars, i, step, i, step, false, null, 0, true)
            if (width > advance) return i
            i += step
        }
        return end
    }

    companion object {
        private const val LONG_RUN = 2 * HugeLineWidths.BLOCK

        fun exactWidth(paint: android.graphics.Paint, text: CharArray, index: Int, count: Int): Float {
            val end = index + count
            return paint.getRunAdvance(text, index, end, index, end, false, end)
        }
    }
}
