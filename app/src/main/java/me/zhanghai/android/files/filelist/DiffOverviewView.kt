/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import me.zhanghai.android.files.BuildConfig

/**
 * The strip on the right of the compare screen, like MT Manager's: every change of the whole file
 * as a colored mark at its place (green added, red removed, amber changed), and a thumb for the
 * part on screen. The thumb shows while the list scrolls and hides itself after a moment; dragging
 * anywhere on the strip scrolls a long file fast, and a tap on a mark goes to it.
 */
class DiffOverviewView(context: Context) : View(context) {

    companion object {
        const val NONE = 0
        const val ADDED = 1
        const val REMOVED = 2
        const val CHANGED = 3

        private const val COLOR_ADDED = 0xFF43A047.toInt()
        private const val COLOR_REMOVED = 0xFFE53935.toInt()
        private const val COLOR_CHANGED = 0xFFFFB300.toInt()
        private const val HIDE_DELAY_MS = 1500L

        /**
         * The first item to show for the finger at [y] on a strip [height] tall: the thumb's
         * middle under the finger. Past the last screenful the list itself stops at the end (a cap
         * here from a stale visible count stopped short of it).
         */
        fun seekTarget(y: Float, height: Int, count: Int, visible: Int): Int {
            if (count <= 0) return 0
            // The ends of the strip are the ends of the file, whatever the visible count says
            // (a stale one left the list a few lines short of the top).
            val h = height.coerceAtLeast(1)
            if (y <= h * 0.02f) return 0
            if (y >= h * 0.98f) return count - 1
            val position = ((y / height.coerceAtLeast(1)) * count).toInt().coerceIn(0, count - 1)
            return (position - visible / 2).coerceIn(0, count - 1)
        }

        /** Runs of equal marks, as (kind, first index, last index), for drawing and tests. */
        fun runs(marks: IntArray): List<IntArray> {
            val out = ArrayList<IntArray>()
            var i = 0
            while (i < marks.size) {
                val kind = marks[i]
                var j = i
                while (j + 1 < marks.size && marks[j + 1] == kind) j++
                if (kind != NONE) out += intArrayOf(kind, i, j)
                i = j + 1
            }
            return out
        }
    }

    /** Called with the item to show when the strip is dragged or tapped. */
    var onSeek: ((Int) -> Unit)? = null

    private var marks = IntArray(0)
    private var runs: List<IntArray> = emptyList()
    private var first = 0
    private var visible = 0
    private var thumbAlpha = 0f
    private var dragging = false

    val isDragging: Boolean get() = dragging
    private val density = resources.displayMetrics.density
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val hide = Runnable { fadeThumb() }

    init {
        isClickable = true
    }

    fun setMarks(newMarks: IntArray) {
        marks = newMarks
        runs = runs(newMarks)
        invalidate()
    }

    val markCount: Int get() = runs.size

    /**
     * The part of the list on screen (item positions). With [show] the thumb shows for a moment;
     * without it (the list laid out, not scrolled) it only moves.
     */
    fun setWindow(firstVisible: Int, visibleCount: Int, show: Boolean = true) {
        if (firstVisible == first && visibleCount == visible && (!show || thumbAlpha == 1f)) return
        first = firstVisible
        visible = visibleCount
        if (show) showThumb() else invalidate()
    }

    private fun showThumb() {
        animate().cancel()
        thumbAlpha = 1f
        invalidate()
        removeCallbacks(hide)
        if (!dragging) postDelayed(hide, HIDE_DELAY_MS)
    }

    private fun fadeThumb() {
        if (dragging) return
        val start = thumbAlpha
        val steps = 8
        for (s in 1..steps) {
            postDelayed({
                if (!dragging) {
                    thumbAlpha = start * (steps - s) / steps
                    invalidate()
                }
            }, s * 25L)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val n = marks.size
        if (n == 0) return
        val h = height.toFloat()
        val right = width.toFloat()
        val markLeft = right - 6 * density
        val minH = 2 * density
        for (run in runs) {
            markPaint.color = when (run[0]) {
                ADDED -> COLOR_ADDED
                REMOVED -> COLOR_REMOVED
                else -> COLOR_CHANGED
            }
            val top = h * run[1] / n
            val bottom = maxOf(h * (run[2] + 1) / n, top + minH)
            rect.set(markLeft, top, right, bottom)
            canvas.drawRect(rect, markPaint)
        }
        if (thumbAlpha > 0f && visible in 1 until n) {
            val top = h * first / n
            val bottom = maxOf(h * (first + visible) / n, top + 32 * density)
            val w = if (dragging) 10 * density else 6 * density
            rect.set(right - w - 8 * density, top, right - 8 * density, minOf(bottom, h))
            thumbPaint.color = 0x99888888.toInt()
            thumbPaint.alpha = (0x99 * thumbAlpha).toInt()
            canvas.drawRoundRect(rect, 4 * density, 4 * density, thumbPaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val n = marks.size
        if (n == 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                // The thumb's middle follows the finger, at once (the list catches up when laid out).
                val target = seekTarget(event.y, height, n, visible)
                first = target
                onSeek?.invoke(target)
                showThumb()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // Where the finger leaves counts too: the last move may come before the end of the
                // drag, and the list then stopped a screenful short of the bottom.
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    val target = seekTarget(event.y, height, n, visible)
                    first = target
                    onSeek?.invoke(target)
                }
                dragging = false
                if (BuildConfig.DEBUG) android.util.Log.d("OMCompare", "thumb first=$first visible=$visible items=$n")
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                showThumb()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()
}
