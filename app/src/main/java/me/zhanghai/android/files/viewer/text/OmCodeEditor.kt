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
import io.github.rosemoe.sora.graphics.CharPosDesc
import io.github.rosemoe.sora.graphics.Paint as SoraPaint
import io.github.rosemoe.sora.lang.styling.CodeBlock
import io.github.rosemoe.sora.text.ContentLine
import io.github.rosemoe.sora.text.FunctionCharacters
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.EditorRenderer
import io.github.rosemoe.sora.widget.layout.WordwrapLayout
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme

/**
 * The sora editor with some fixes for big files and very long lines:
 * - accessibility (TalkBack, autofill, screen readers) got a copy of the WHOLE text on every
 *   query; above [A11Y_FULL_TEXT_LIMIT] it gets the lines on screen instead;
 * - [onLayoutReady] tells when the background layout of a long text (word wrap) is done, so a
 *   jump made before it can be scrolled into view again;
 * - a huge line is drawn row by row and not character by character (see [OmTextPaint]), and typing
 *   in it does not cost the square of its rows (see [GapList]).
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
        // Set before anything is measured: the fonts and sizes are applied to it afterwards.
        private val hasExactWidths = try {
            PAINT_FIELD.set(this, OmTextPaint(isRenderFunctionCharacters).apply { isAntiAlias = true })
            paintGeneral is OmTextPaint
        } catch (e: Exception) {
            android.util.Log.w(LOG_TAG, "Exact text widths are not available", e)
            false
        }
        private val offsetBuf = FloatArray(2)
        private val wrapPaints = ThreadLocal<Pair<SoraPaint, OmTextPaint>>()
        private val fastCache = object : ThreadLocal<PaintAsciiCache>() {
            override fun initialValue(): PaintAsciiCache = PaintAsciiCache()
        }

        init {
            (paintGeneral as? OmTextPaint)?.longRuns = object : OmTextPaint.LongRuns {
                override fun width(chars: CharArray, start: Int, end: Int): Float =
                    widthOf(chars, chars.size, start, end)

                override fun offsetAt(line: ContentLine, start: Int, end: Int, advance: Float): Int =
                    findChar(line.backingCharArray, line.length, start, end, advance, false).offset
            }
        }

        private fun measurerFor(paint: SoraPaint): PaintAsciiCache =
            fastCache.get()!!.also { it.bind(paint, tabWidth) }

        private fun widthOf(chars: CharArray, length: Int, start: Int, end: Int): Float {
            val measurer = measurerFor(paintGeneral)
            return measurer.lines.range(chars, length, start, end, text.documentVersion, measurer.metrics)
        }

        private fun findChar(
            chars: CharArray,
            length: Int,
            start: Int,
            end: Int,
            target: Float,
            forLast: Boolean
        ): FastLineMeasurer.OffsetWidth {
            val measurer = measurerFor(paintGeneral)
            return measurer.lines.find(
                chars, length, start, end, target, forLast, text.documentVersion, measurer.metrics
            )
        }

        override fun drawSideBlockLine(canvas: Canvas) {
            super.drawSideBlockLine(canvas)
            drawWordwrapIndentGuides(canvas, paintGeneral, offsetBuf)
        }

        override fun buildMeasureCacheForLines(
            startLine: Int,
            endLine: Int,
            timestamp: Long,
            useCachedContent: Boolean
        ) {
            val text = content ?: return
            val lineCount = text.lineCount
            val last = minOf(endLine, lineCount - 1)
            var hasFast = false
            for (line in startLine..last) {
                val len = text.getColumnCount(line)
                if (FastLineMeasurer.shouldUseFastPath(len, basicDisplayMode)) {
                    hasFast = true
                    break
                }
            }
            if (!hasFast) {
                super.buildMeasureCacheForLines(startLine, endLine, timestamp, useCachedContent)
                return
            }
            val cache = renderContext.cache
            for (line in startLine..last) {
                val len = text.getColumnCount(line)
                if (FastLineMeasurer.shouldUseFastPath(len, basicDisplayMode)) {
                    // Never allocate float[2_000_008] or hash 50k softBreaks on the UI thread.
                    cache.queryMeasureCache(line)?.let { item ->
                        item.widths = null
                        item.updateTimestamp = timestamp
                    }
                } else {
                    super.buildMeasureCacheForLines(line, line, timestamp, useCachedContent)
                }
            }
        }

        override fun findFirstVisibleCharForWordwrap(
            target: Float,
            lineIndex: Int,
            start: Int,
            end: Int,
            contextStart: Int,
            paint: SoraPaint
        ): Long {
            val line = content?.getLine(lineIndex)
            if (line == null || !FastLineMeasurer.shouldUseFastPath(line.length, basicDisplayMode)) {
                return super.findFirstVisibleCharForWordwrap(
                    target, lineIndex, start, end, contextStart,
                    if (basicDisplayMode && hasExactWidths) exactPaintFor(paint) else paint
                )
            }
            val res = FastLineMeasurer.findWrapBreak(
                line.backingCharArray, line.length, start, end, target, measurerFor(paint)
            )
            return CharPosDesc.make(res.offset, res.width)
        }

        override fun findDesiredVisibleChar(
            target: Float,
            lineIndex: Int,
            start: Int,
            end: Int,
            contextStart: Int,
            forLast: Boolean
        ): Long {
            val line = getLine(lineIndex)
            if (!FastLineMeasurer.shouldUseFastPath(line.length, basicDisplayMode)) {
                return super.findDesiredVisibleChar(
                    target, lineIndex, start, end, contextStart, forLast
                )
            }
            val res = findChar(line.backingCharArray, line.length, start, end, target, forLast)
            return CharPosDesc.make(res.offset, res.width)
        }

        /** The background layout measures with its own copy of the paint, which rounds widths up. */
        private fun exactPaintFor(paint: SoraPaint): SoraPaint {
            if (paint is OmTextPaint) return paint
            wrapPaints.get()?.let { (source, exact) -> if (source === paint) return exact }
            val exact = OmTextPaint(paint.isRenderFunctionCharacters)
            exact.set(paint)
            exact.onAttributeUpdate()
            wrapPaints.set(paint to exact)
            return exact
        }

        override fun drawTextRunDirect(
            canvas: Canvas,
            src: CharArray,
            index: Int,
            count: Int,
            contextStart: Int,
            contextCount: Int,
            offX: Float,
            offY: Float,
            isRtl: Boolean
        ) {
            if (!basicDisplayMode || !hasExactWidths) {
                super.drawTextRunDirect(
                    canvas, src, index, count, contextStart, contextCount, offX, offY, isRtl
                )
                return
            }
            val paint = paintGeneral
            val measurer = measurerFor(paint)
            val end = minOf(index + count, src.size)
            var x = offX
            var i = index
            while (i < end) {
                val runEnd = FastLineMeasurer.simpleRunEnd(src, i, end)
                if (runEnd > i) {
                    x += drawSimpleRun(canvas, src, i, runEnd, x, offY, paint, measurer)
                    i = runEnd
                } else {
                    val step = FastLineMeasurer.clusterLength(src, i, end)
                    canvas.drawTextRun(src, i, step, i, step, x, offY, false, paint)
                    x += FastLineMeasurer.clusterWidth(src, i, step, measurer)
                    i += step
                }
            }
        }

        /**
         * Draws characters that do not change shape next to each other with one call when the font
         * puts them where the cursor, the selection and the wrapping expect them (the sum of their
         * widths); where a font does otherwise, in halves.
         */
        private fun drawSimpleRun(
            canvas: Canvas,
            src: CharArray,
            start: Int,
            end: Int,
            x: Float,
            y: Float,
            paint: SoraPaint,
            measurer: PaintAsciiCache
        ): Float {
            val count = end - start
            val width = FastLineMeasurer.measureRange(src, src.size, start, end, measurer)
            if (count == 1 ||
                kotlin.math.abs(paint.measureText(src, start, count) - width) <= MAX_RUN_DRIFT_PX
            ) {
                canvas.drawTextRun(src, start, count, start, count, x, y, false, paint)
                return width
            }
            val middle = start + count / 2
            val left = drawSimpleRun(canvas, src, start, middle, x, y, paint, measurer)
            drawSimpleRun(canvas, src, middle, end, x + left, y, paint, measurer)
            return width
        }

        override fun measureText(text: ContentLine, line: Int, index: Int, count: Int): Float {
            if (!FastLineMeasurer.shouldUseFastPath(text.length, basicDisplayMode)) {
                // Asked several times per colored word and frame: when the widths of the line are
                // up to date, the answer is one subtraction.
                if (index >= 0 && count > 0) {
                    val item = renderContext.cache.queryMeasureCache(line)
                    val widths = item?.widths
                    if (widths != null && item.updateTimestamp >= timestamp && index + count < widths.size) {
                        return widths[index + count] - widths[index]
                    }
                }
                return super.measureText(text, line, index, count)
            }
            if (index < 0 || count <= 0) return 0f
            return widthOf(text.backingCharArray, text.length, index, index + count)
        }
    }

    private class PaintAsciiCache : FastLineMeasurer.CharMeasurer {
        private var paintRef: SoraPaint? = null
        private var typeface: android.graphics.Typeface? = null
        private var textSize = -1f
        private var textScaleX = -1f
        private var letterSpacing = Float.NaN
        private var flags = -1
        private var fontFeatureSettings: String? = null
        private var tabSpaces = -1
        private var renderFuncChars = false
        private val ascii = FloatArray(128) { -1f }
        private val bmpKeys = IntArray(256) { -1 }
        private val bmpVals = FloatArray(256)
        private val single = CharArray(1)

        /** Changes when the widths do. */
        var metrics = 0
            private set
        val lines = HugeLineWidths(this)

        fun bind(paint: SoraPaint, tabWidthSpaces: Int) {
            val tf = paint.typeface
            val ts = paint.textSize
            val tsx = paint.textScaleX
            val ls = paint.letterSpacing
            val fl = paint.flags
            val ffs = paint.fontFeatureSettings
            val rfc = paint.isRenderFunctionCharacters
            paintRef = paint
            if (tf != typeface || ts != textSize || tsx != textScaleX || ls != letterSpacing ||
                fl != flags || ffs != fontFeatureSettings || tabWidthSpaces != tabSpaces ||
                rfc != renderFuncChars
            ) {
                typeface = tf
                textSize = ts
                textScaleX = tsx
                letterSpacing = ls
                flags = fl
                fontFeatureSettings = ffs
                tabSpaces = tabWidthSpaces
                renderFuncChars = rfc
                ascii.fill(-1f)
                bmpKeys.fill(-1)
                metrics++
                // As the library draws them.
                ascii['\t'.code] = paint.measureText(" ") * tabWidthSpaces.coerceAtLeast(1)
            }
        }

        override fun asciiWidth(ch: Char): Float {
            val code = ch.code
            val cached = ascii[code]
            if (cached >= 0f) return cached
            val paint = paintRef ?: return 0f
            val width = if (renderFuncChars && FunctionCharacters.isEditorFunctionChar(ch)) {
                paint.measureText(FunctionCharacters.getNameForFunctionCharacter(ch))
            } else {
                single[0] = ch
                OmTextPaint.exactWidth(paint, single, 0, 1)
            }
            ascii[code] = width
            return width
        }

        override fun measureCluster(chars: CharArray, offset: Int, count: Int): Float {
            val paint = paintRef ?: return 0f
            if (count == 1) {
                val code = chars[offset].code
                val slot = code and 255
                if (bmpKeys[slot] == code) return bmpVals[slot]
                val w = OmTextPaint.exactWidth(paint, chars, offset, 1)
                bmpKeys[slot] = code
                bmpVals[slot] = w
                return w
            }
            return OmTextPaint.exactWidth(paint, chars, offset, count)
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

    override fun setBasicDisplayMode(enabled: Boolean) {
        super.setBasicDisplayMode(enabled)
        if (enabled) setFontFeatureSettings(BASIC_MODE_FONT_FEATURES) else setLigatureEnabled(isLigatureEnabled)
    }

    override fun createLayout(clearWordwrapCache: Boolean) {
        super.createLayout(clearWordwrapCache)
        val wrapped = layout as? WordwrapLayout ?: return
        try {
            val rows = ROWS_FIELD.get(wrapped)
            if (rows !is GapList<*>) ROWS_FIELD.set(wrapped, GapList(rows as? List<*> ?: emptyList<Any?>()))
        } catch (e: Exception) {
            android.util.Log.w(LOG_TAG, "The rows stay in a plain list", e)
        }
    }

    private var exactWidthVersion = -1L
    private var exactWidthTimestamp = -1L
    private var exactWidth = 0f

    /**
     * Without word wrap, the engine adds up rounded widths: on a line of 140 000 characters that
     * left some 70 000 empty pixels to scroll after its end.
     */
    override fun getScrollMaxX(): Int {
        val max = super.getScrollMaxX()
        if (isWordwrap || !isBasicDisplayMode || max == 0) return max
        val exact = exactHugeLineWidth()
        if (exact <= 0f) return max
        return minOf(max, (exact + measureTextRegionOffset() - width / 2f).toInt().coerceAtLeast(0))
    }

    /** At least the width of the widest line, exact for the huge ones; 0 if there are none. */
    private fun exactHugeLineWidth(): Float {
        val content = text
        val version = content.documentVersion
        val timestamp = renderer.timestamp
        if (version == exactWidthVersion && timestamp == exactWidthTimestamp) return exactWidth
        var widest = 0f
        var longestOther = 0
        for (line in 0 until content.lineCount) {
            val length = content.getColumnCount(line)
            if (FastLineMeasurer.shouldUseFastPath(length, true)) {
                widest = maxOf(widest, renderer.measureText(content.getLine(line), line, 0, length))
            } else if (length > longestOther) {
                longestOther = length
            }
        }
        // No character is wider than two times the text size: enough for the other lines.
        if (widest > 0f) widest = maxOf(widest, longestOther * textSizePx * 2f)
        exactWidthVersion = version
        exactWidthTimestamp = timestamp
        exactWidth = widest
        return widest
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
        const val LOG_TAG = "OMEditor"

        /** How far a run drawn at once may end from the sum of the widths of its characters. */
        const val MAX_RUN_DRIFT_PX = 0.5f

        /** Kerning moves a letter depending on the next one: a sum of widths cannot know it. */
        const val BASIC_MODE_FONT_FEATURES =
            "'kern' 0,'liga' 0,'calt' 0,'hlig' 0,'dlig' 0,'clig' 0"

        val PAINT_FIELD: java.lang.reflect.Field by lazy {
            EditorRenderer::class.java.getDeclaredField("paintGeneral").apply { isAccessible = true }
        }
        val ROWS_FIELD: java.lang.reflect.Field by lazy {
            WordwrapLayout::class.java.getDeclaredField("rowTable").apply { isAccessible = true }
        }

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
