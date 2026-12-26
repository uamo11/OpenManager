/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import io.github.rosemoe.sora.graphics.Paint as SoraPaint

/**
 * The paint of the editor's text, with exact character widths.
 *
 * [android.graphics.Paint.measureText] rounds up to whole pixels. The basic display mode (files
 * with a huge line) adds up widths measured one character at a time, so its rows were wider than
 * the same text drawn at once, and every character had to be drawn on its own: about 2000 drawing
 * calls per frame, 100 ms on a modest phone.
 */
class OmTextPaint(renderFunctionCharacters: Boolean) : SoraPaint(renderFunctionCharacters) {
    // Only the char[] variant, the one characters are measured with: the widths of a space and a
    // tab in the normal mode stay as they were.
    override fun measureText(text: CharArray, index: Int, count: Int): Float =
        if (count <= 0) 0f else exactWidth(this, text, index, count)

    companion object {
        fun exactWidth(paint: android.graphics.Paint, text: CharArray, index: Int, count: Int): Float {
            val end = index + count
            return paint.getRunAdvance(text, index, end, index, end, false, end)
        }
    }
}
