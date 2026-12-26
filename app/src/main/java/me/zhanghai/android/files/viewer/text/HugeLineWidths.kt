/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import java.lang.ref.WeakReference
import kotlin.math.max
import kotlin.math.min

/**
 * Where every block of [BLOCK] characters of a huge line starts, in pixels.
 *
 * Without word wrap, each frame asks many times how wide the line is up to the screen and up to
 * the cursor: near the end of a line of 140 000 characters, that added up the whole line every
 * time. With the blocks, an answer reads two blocks at most. They are measured only as far as
 * asked, and again after an edit ([version]) or a change of font ([metrics]).
 *
 * Not thread safe: one per thread.
 */
class HugeLineWidths(private val measurer: FastLineMeasurer.CharMeasurer) {
    private class Line(chars: CharArray, val version: Long, val metrics: Int) {
        val chars = WeakReference(chars)
        /** [sums]`[k]` is the width of the characters before [blockStart]`(k)`, for k <= [built]. */
        val sums = DoubleArray(chars.size / BLOCK + 1)
        var built = 0
    }

    private val lines = arrayOfNulls<Line>(MAX_LINES)
    private var nextSlot = 0

    /** Width of `chars[start until end)`. */
    fun range(chars: CharArray, totalLen: Int, start: Int, end: Int, version: Long, metrics: Int): Float {
        val length = min(totalLen, chars.size)
        val s = start.coerceIn(0, length)
        val e = end.coerceIn(s, length)
        if (e - s <= 2 * BLOCK) return FastLineMeasurer.measureRange(chars, length, s, e, measurer)
        val line = lineOf(chars, version, metrics)
        return (widthTo(line, chars, e) - widthTo(line, chars, s)).toFloat()
    }

    /** The same answer as [FastLineMeasurer.findDesiredVisibleChar]. */
    fun find(
        chars: CharArray,
        totalLen: Int,
        start: Int,
        end: Int,
        target: Float,
        forLast: Boolean,
        version: Long,
        metrics: Int
    ): FastLineMeasurer.OffsetWidth {
        val length = min(totalLen, chars.size)
        val s = start.coerceIn(0, length)
        val e = end.coerceIn(s, length)
        if (e - s <= 2 * BLOCK || target <= 0f) {
            return FastLineMeasurer.findDesiredVisibleChar(chars, length, s, e, target, forLast, measurer)
        }
        val line = lineOf(chars, version, metrics)
        val base = widthTo(line, chars, s)
        val goal = base + target
        val lastBlock = e / BLOCK
        while (line.built < lastBlock && line.sums[line.built] <= goal) build(line, chars, line.built + 1)
        // The last block that starts at or before the goal.
        var low = 0
        var high = min(line.built, lastBlock)
        while (low < high) {
            val middle = (low + high + 1) ushr 1
            if (line.sums[middle] <= goal) low = middle else high = middle - 1
        }
        val blockStart = blockStart(chars, low)
        val from = min(max(blockStart, s), e)
        val before = if (blockStart > s) line.sums[low] - base else 0.0
        val found = FastLineMeasurer.findDesiredVisibleChar(
            chars, length, from, e, (target - before).toFloat(), forLast, measurer
        )
        return FastLineMeasurer.OffsetWidth(found.offset, (before + found.width).toFloat())
    }

    private fun lineOf(chars: CharArray, version: Long, metrics: Int): Line {
        for (i in lines.indices) {
            val line = lines[i] ?: continue
            if (line.chars.get() !== chars) continue
            if (line.version == version && line.metrics == metrics) return line
            return Line(chars, version, metrics).also { lines[i] = it }
        }
        return Line(chars, version, metrics).also {
            lines[nextSlot] = it
            nextSlot = (nextSlot + 1) % MAX_LINES
        }
    }

    private fun widthTo(line: Line, chars: CharArray, offset: Int): Double {
        var block = offset / BLOCK
        if (blockStart(chars, block) > offset) block--
        build(line, chars, block)
        val from = blockStart(chars, block)
        return line.sums[block] + FastLineMeasurer.measureRange(chars, chars.size, from, offset, measurer)
    }

    private fun build(line: Line, chars: CharArray, block: Int) {
        while (line.built < block) {
            val k = line.built
            line.sums[k + 1] = line.sums[k] + FastLineMeasurer.measureRange(
                chars, chars.size, blockStart(chars, k), blockStart(chars, k + 1), measurer
            )
            line.built = k + 1
        }
    }

    /** A block never starts between the two halves of a character (an emoji). */
    private fun blockStart(chars: CharArray, block: Int): Int {
        val at = block * BLOCK
        return if (at in 1 until chars.size && Character.isLowSurrogate(chars[at]) &&
            Character.isHighSurrogate(chars[at - 1])
        ) {
            at + 1
        } else {
            at
        }
    }

    companion object {
        const val BLOCK = 1024
        private const val MAX_LINES = 4
    }
}
