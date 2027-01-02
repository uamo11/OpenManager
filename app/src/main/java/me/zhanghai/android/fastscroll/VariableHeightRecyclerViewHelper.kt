/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.fastscroll

import android.graphics.Canvas
import android.graphics.Rect
import android.util.SparseIntArray
import android.view.MotionEvent
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Fast scroller helper for lists with variable-height rows.
 *
 * The library's [RecyclerViewHelper] estimates the whole list's height as
 * `itemCount * heightOfChild(0)`. File rows can be taller when a name wraps onto two lines
 * (`MAX_LINES_FILE_NAME = 2` uses `WRAP_CONTENT` with a minimum height), so as rows recycle
 * near the bottom the estimate jumps whenever a different-height row becomes child 0. The thumb
 * twitches and cannot reach the true bottom of the list, leaving blank space below the last row.
 *
 * This helper caches the measured height of each attached row and uses those heights to map
 * between the thumb and the real scroll offset. Rows that have not been laid out yet use the
 * average of the measured heights; the cache is refreshed on every pre-draw and cleared when
 * the adapter data changes, so the mapping converges to exact as the list is scrolled.
 */
class VariableHeightRecyclerViewHelper(
    private val view: RecyclerView
) : FastScroller.ViewHelper {

    private val rowHeights = SparseIntArray()
    private val bounds = Rect()
    private var itemCount = 0
    private var averageHeight = 1
    private var observedAdapter: RecyclerView.Adapter<*>? = null

    private val dataObserver = object : RecyclerView.AdapterDataObserver() {
        override fun onChanged() {
            rowHeights.clear()
        }

        override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
            rowHeights.clear()
        }

        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
            rowHeights.clear()
        }

        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
            rowHeights.clear()
        }

        override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) {
            rowHeights.clear()
        }
    }

    override fun addOnPreDrawListener(onPreDraw: Runnable) {
        view.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
                refresh()
                onPreDraw.run()
            }
        })
    }

    override fun addOnScrollChangedListener(onScrollChanged: Runnable) {
        view.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                onScrollChanged.run()
            }
        })
    }

    override fun addOnTouchEventListener(onTouchEvent: Predicate<MotionEvent>) {
        view.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(
                recyclerView: RecyclerView,
                event: MotionEvent
            ): Boolean = onTouchEvent.test(event)

            override fun onTouchEvent(recyclerView: RecyclerView, event: MotionEvent) {
                onTouchEvent.test(event)
            }
        })
    }

    override fun getScrollRange(): Int {
        val layoutManager = view.layoutManager as? LinearLayoutManager ?: return 0
        if (isMultiSpanGrid()) {
            // Rows contain multiple items, so a per-position height sum does not apply. Use the
            // RecyclerView's own smooth-scrollbar metrics, which are consistent with getScrollOffset.
            val extent = view.computeVerticalScrollExtent()
            if (extent == 0) return 0
            return (view.computeVerticalScrollRange() - extent + view.height).coerceAtLeast(0)
        }
        val count = layoutManager.itemCount
        if (count == 0) return 0
        val contentHeight = view.paddingTop + sumRowHeights(0, count) + view.paddingBottom
        return contentHeight.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    override fun getScrollOffset(): Int {
        if (isMultiSpanGrid()) {
            return view.computeVerticalScrollOffset().coerceAtLeast(0)
        }
        val first = firstVisibleChild() ?: return 0
        val offset = view.paddingTop + sumRowHeights(0, first.first) - first.second
        val maxOffset = (getScrollRange() - view.height).coerceAtLeast(0)
        return offset.coerceIn(0L, maxOffset.toLong()).toInt()
    }

    override fun scrollTo(offset: Int) {
        view.stopScroll()
        val delta = offset - getScrollOffset()
        if (delta != 0) {
            // LinearLayoutManager clamps scrolling at the real layout bottom, so dragging the
            // thumb all the way down always aligns the last row with the bottom of the list.
            view.scrollBy(0, delta)
        }
    }

    override fun getPopupText(): CharSequence? {
        val provider = view.adapter as? PopupTextProvider ?: return null
        val first = firstVisibleChild()?.first ?: RecyclerView.NO_POSITION
        return if (first == RecyclerView.NO_POSITION) null else provider.getPopupText(view, first)
    }

    private fun refresh() {
        val adapter = view.adapter
        if (adapter !== observedAdapter) {
            observedAdapter?.unregisterAdapterDataObserver(dataObserver)
            observedAdapter = adapter
            adapter?.registerAdapterDataObserver(dataObserver)
            rowHeights.clear()
        }
        val layoutManager = view.layoutManager as? LinearLayoutManager ?: return
        val count = layoutManager.itemCount
        if (count != itemCount) {
            rowHeights.clear()
            itemCount = count
        }
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i) ?: continue
            val position = layoutManager.getPosition(child)
            if (position == RecyclerView.NO_POSITION) continue
            view.getDecoratedBoundsWithMargins(child, bounds)
            if (bounds.height() > 0) {
                rowHeights.put(position, bounds.height())
            }
        }
        if (rowHeights.size() > 0) {
            var sum = 0L
            for (i in 0 until rowHeights.size()) sum += rowHeights.valueAt(i)
            averageHeight = (sum / rowHeights.size()).toInt().coerceAtLeast(1)
        }
    }

    private fun firstVisibleChild(): Pair<Int, Int>? {
        val layoutManager = view.layoutManager as? LinearLayoutManager ?: return null
        var position = RecyclerView.NO_POSITION
        var top = Int.MAX_VALUE
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i) ?: continue
            val childPosition = layoutManager.getPosition(child)
            if (childPosition == RecyclerView.NO_POSITION) continue
            view.getDecoratedBoundsWithMargins(child, bounds)
            if (bounds.top < top) {
                top = bounds.top
                position = childPosition
            }
        }
        return if (position == RecyclerView.NO_POSITION) null else position to top
    }

    private fun sumRowHeights(from: Int, to: Int): Long {
        var sum = 0L
        for (position in from until to) sum += rowHeights.get(position, averageHeight)
        return sum
    }

    private fun isMultiSpanGrid(): Boolean {
        val layoutManager = view.layoutManager
        return layoutManager is GridLayoutManager && layoutManager.spanCount > 1
    }
}
