/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint as AndroidPaint
import android.text.InputType
import android.util.AttributeSet
import android.view.accessibility.AccessibilityNodeInfo
import io.github.rosemoe.sora.graphics.Paint as SoraPaint
import io.github.rosemoe.sora.lang.styling.CodeBlock
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.EditorRenderer
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme

/**
 * The sora editor with two fixes for big files:
 * - accessibility (TalkBack, autofill, screen readers) got a copy of the WHOLE text on every
 *   query; above [A11Y_FULL_TEXT_LIMIT] it gets the lines on screen instead;
 * - [onLayoutReady] tells when the background layout of a long text (word wrap) is done, so a
 *   jump made before it can be scrolled into view again.
 */
class OmCodeEditor : CodeEditor {
    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) :
        super(context, attrs, defStyleAttr)

    /** Called on the main thread when a background layout pass has finished. */
    var onLayoutReady: (() -> Unit)? = null

    /** Whether the editor is still laying out the text in the background (set from its workers). */
    @Volatile
    var isLayingOut = false
        private set

    override fun onCreateRenderer(): EditorRenderer = object : EditorRenderer(this) {
        private val offsetBuf = FloatArray(2)

        override fun drawSideBlockLine(canvas: Canvas) {
            super.drawSideBlockLine(canvas)
            drawWordwrapIndentGuides(canvas, paintGeneral, offsetBuf)
        }
    }

    /**
     * Sora's default renderer skips [drawBlockLines] when word wrap is enabled; draw nested vertical
     * indentation guides at each block's indent column using visual row bounds.
     */
    private fun drawWordwrapIndentGuides(canvas: Canvas, paint: SoraPaint, offsetBuf: FloatArray) {
        if (!isBlockLineEnabled || !isWordwrap) return
        val blocks = styles?.blocks ?: return
        if (blocks.isEmpty()) return
        val lineCount = text.lineCount
        if (lineCount <= 0) return

        val firstLine = firstVisibleLine
        val lastLine = lastVisibleLine
        val textLeft = measureTextRegionOffset()
        val spaceWidth = paint.spaceWidth
        val halfWidth = (dpUnit * blockLineWidth * 0.5f).coerceAtLeast(0.5f)
        val rowH = rowHeight.toFloat()
        val scrollY = offsetY.toFloat()
        val viewH = height.toFloat()
        val viewW = width.toFloat()
        if (spaceWidth <= 0f || rowH <= 0f || viewW <= textLeft || viewH <= 0f) return

        val cursorIdx = currentCursorBlock
        val normalColor = colorScheme.getColor(EditorColorScheme.BLOCK_LINE)
        val activeColor = colorScheme.getColor(EditorColorScheme.BLOCK_LINE_CURRENT)
        val layoutRef = layout

        canvas.save()
        canvas.clipRect((textLeft - halfWidth).coerceAtLeast(0f), 0f, viewW, viewH)
        val prevStyle = paint.style
        val prevColor = paint.color
        paint.style = AndroidPaint.Style.FILL
        try {
            for (idx in blocks.indices) {
                val block: CodeBlock? = blocks[idx]
                if (block == null) continue
                if (block.endLine < firstLine || block.startLine > lastLine) continue
                if (block.startLine < 0 || block.endLine >= lineCount) continue
                try {
                    val startRows = layoutRef.getRowCountForLine(block.startLine).coerceAtLeast(1)
                    layoutRef.getCharLayoutOffset(block.startLine, 0, offsetBuf)
                    val top = (offsetBuf[0] + (startRows - 1) * rowH - scrollY).coerceAtLeast(0f)
                    layoutRef.getCharLayoutOffset(block.endLine, 0, offsetBuf)
                    val endFirstBottom = offsetBuf[0]
                    val bottomRaw = if (block.toBottomOfEndLine) {
                        val endRows = layoutRef.getRowCountForLine(block.endLine).coerceAtLeast(1)
                        endFirstBottom + (endRows - 1) * rowH
                    } else {
                        endFirstBottom - rowH
                    }
                    val bottom = (bottomRaw - scrollY).coerceAtMost(viewH)
                    if (bottom <= top) continue

                    val indentCols = minOf(block.startColumn, block.endColumn)
                    val centerX = textLeft - offsetX + spaceWidth * indentCols
                    if (centerX + halfWidth < textLeft - halfWidth || centerX - halfWidth > viewW) continue

                    paint.color = if (idx == cursorIdx) activeColor else normalColor
                    canvas.drawRect(centerX - halfWidth, top, centerX + halfWidth, bottom, paint)
                } catch (_: IndexOutOfBoundsException) {
                    // Text/layout changed concurrently; ignore stale block until next analysis.
                }
            }
        } finally {
            paint.style = prevStyle
            paint.color = prevColor
            canvas.restore()
        }
    }

    override fun setLayoutBusy(busy: Boolean) {
        val finished = isLayingOut && !busy
        isLayingOut = busy
        super.setLayoutBusy(busy)
        if (finished) post { onLayoutReady?.invoke() }
    }

    override fun createAccessibilityNodeInfo(): AccessibilityNodeInfo {
        val content = text
        if (content.length <= A11Y_FULL_TEXT_LIMIT) {
            return super.createAccessibilityNodeInfo().also { info ->
                info.text?.let { info.text = readableForAccessibility(it) }
            }
        }
        @Suppress("DEPRECATION")
        val info = AccessibilityNodeInfo.obtain(this)
        onInitializeAccessibilityNodeInfo(info)
        if (isEnabled) {
            info.isEditable = isEditable
            info.inputType = InputType.TYPE_CLASS_TEXT
            info.isMultiLine = true
            val lastLine = content.lineCount - 1
            val first = firstVisibleLine.coerceIn(0, lastLine.coerceAtLeast(0))
            val last = lastVisibleLine.coerceIn(first, lastLine.coerceAtLeast(first))
            val visible = StringBuilder()
            for (line in first..last) {
                if (line > first) visible.append('\n')
                visible.append(content.getLine(line))
                if (visible.length > A11Y_FULL_TEXT_LIMIT) break
            }
            info.text = readableForAccessibility(visible)
            info.isLongClickable = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_COPY)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_PASTE)
            if (scrollMaxY > 0) {
                info.isScrollable = true
                if (offsetY > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
                if (offsetY < scrollMaxY) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            }
        }
        return info
    }

    private companion object {
        const val A11Y_FULL_TEXT_LIMIT = 32 * 1024

        /**
         * Control characters of binary files (NUL, ESC…) are not valid in the XML that screen
         * readers and UI tools exchange: they made those tools fail. They are shown as "·".
         */
        fun readableForAccessibility(text: CharSequence): CharSequence {
            var clean: StringBuilder? = null
            for (i in text.indices) {
                val c = text[i]
                val bad = (c < ' ' && c != '\n' && c != '\t') || c == '\uFFFE' || c == '\uFFFF' ||
                    Character.isSurrogate(c) && !(Character.isHighSurrogate(c) && i + 1 < text.length &&
                        Character.isLowSurrogate(text[i + 1])) && !(Character.isLowSurrogate(c) && i > 0 &&
                        Character.isHighSurrogate(text[i - 1]))
                if (bad && clean == null) clean = StringBuilder(text.length).append(text, 0, i)
                clean?.append(if (bad) '·' else c)
            }
            return clean ?: text
        }
    }
}
