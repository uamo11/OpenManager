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

    /** The part of the list on screen (item positions); shows the thumb for a moment. */
    fun setWindow(firstVisible: Int, visibleCount: Int) {
        if (firstVisible == first && visibleCount == visible && thumbAlpha == 1f) return
        first = firstVisible
        visible = visibleCount
        showThumb()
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
                val position = ((event.y / height.coerceAtLeast(1)) * n).toInt().coerceIn(0, n - 1)
                // The thumb's middle follows the finger.
                onSeek?.invoke((position - visible / 2).coerceAtLeast(0))
                showThumb()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                showThumb()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()
}
