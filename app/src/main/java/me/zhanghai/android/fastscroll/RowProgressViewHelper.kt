/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.fastscroll

import android.graphics.Rect
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Places the thumb by how many rows are above the screen, out of those that can be.
 *
 * [RecyclerViewHelper] takes every row to be as tall as the first one on screen. With names of one
 * and of two lines that height changes while scrolling, and the thumb jumped with it. Here only the
 * rows on screen are looked at, so a folder of thousands of files costs the same as a short one.
 */
internal class RowProgressViewHelper(
    private val view: RecyclerView,
    private val delegate: RecyclerViewHelper = RecyclerViewHelper(view, null)
) : FastScroller.ViewHelper by delegate {
    private val bounds = Rect()

    /** Rows above the screen and rows on it, with their fractions. */
    private var above = 0f
    private var shown = 0f
    private var rowHeight = 1

    private val layoutManager: LinearLayoutManager?
        get() = (view.layoutManager as? LinearLayoutManager)?.takeIf { it.orientation == RecyclerView.VERTICAL }

    private val LinearLayoutManager.span: Int
        get() = (this as? GridLayoutManager)?.spanCount ?: 1

    private val LinearLayoutManager.rowCount: Int
        get() = (itemCount + span - 1) / span

    /** False if there is nothing on screen to measure. */
    private fun measure(): Boolean {
        val layoutManager = layoutManager ?: return false
        val top = view.paddingTop
        val bottom = view.height - view.paddingBottom
        var first = Float.MAX_VALUE
        var last = -1f
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            val position = layoutManager.getPosition(child)
            if (position == RecyclerView.NO_POSITION) continue
            view.getDecoratedBoundsWithMargins(child, bounds)
            if (bounds.height() <= 0) continue
            val row = position / layoutManager.span
            // Where the two edges of the screen cut this row: 0 is its start and 1 its end.
            first = minOf(first, row + fractionAt(top, bounds.top, bounds.bottom))
            last = maxOf(last, row + fractionAt(bottom, bounds.top, bounds.bottom))
            rowHeight = bounds.height()
        }
        if (last < 0) return false
        above = first
        shown = (last - first).coerceAtLeast(0f)
        return true
    }

    override fun getScrollRange(): Int {
        val layoutManager = layoutManager ?: return 0
        if (!measure() || scrollableRows(layoutManager.rowCount, shown) <= 0f) return 0
        return view.height + STEPS
    }

    override fun getScrollOffset(): Int {
        val layoutManager = layoutManager ?: return 0
        if (!measure()) return 0
        return offsetOf(above, scrollableRows(layoutManager.rowCount, shown))
    }

    override fun scrollTo(offset: Int) {
        val layoutManager = layoutManager ?: return
        view.stopScroll()
        if (!measure()) return
        val rows = layoutManager.rowCount
        if (offset >= STEPS) {
            // The list itself does not go past its end.
            layoutManager.scrollToPositionWithOffset(layoutManager.itemCount - 1, 0)
            return
        }
        val target = rowOf(offset, scrollableRows(rows, shown))
        val row = target.toInt().coerceIn(0, rows - 1)
        layoutManager.scrollToPositionWithOffset(row * layoutManager.span, -((target - row) * rowHeight).toInt())
    }

    companion object {
        /** Of the whole way: many more than the pixels of any screen. */
        internal const val STEPS = 1_000_000

        internal fun fractionAt(edge: Int, top: Int, bottom: Int): Float =
            ((edge - top).toFloat() / (bottom - top)).coerceIn(0f, 1f)

        /** How many rows can go above the screen. Less than a hundredth is only rounding. */
        internal fun scrollableRows(rows: Int, shown: Float): Float =
            (rows - shown).takeIf { it > 0.01f } ?: 0f

        internal fun offsetOf(above: Float, scrollable: Float): Int =
            if (scrollable <= 0f) 0 else (above.toDouble() / scrollable * STEPS).toInt().coerceIn(0, STEPS)

        internal fun rowOf(offset: Int, scrollable: Float): Float =
            (offset.coerceIn(0, STEPS).toDouble() / STEPS * scrollable).toFloat()
    }
}
