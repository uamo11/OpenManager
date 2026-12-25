/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.graphics.Typeface
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import me.zhanghai.android.files.settings.PerformanceModeManager

/**
 * Ultra-fast linear O(N) syntax tokenizer.
 * Eliminates regex recompilation, backtracking, and overlapping span operations.
 * Capable of tokenizing >100,000 lines of code per second.
 */
object FastSyntaxScanner {

    // Modern High-Contrast Code Theme (One Dark / MT Manager Palette)
    const val COLOR_KEYWORD = 0xFFC678DD.toInt()     // Vibrant Magenta/Purple
    const val COLOR_TYPE = 0xFFE5C07B.toInt()        // Warm Gold
    const val COLOR_STRING = 0xFF98C379.toInt()      // Spring Green
    const val COLOR_NUMBER = 0xFFD19A66.toInt()      // Light Orange
    const val COLOR_COMMENT = 0xFF7F848E.toInt()     // Slate Gray
    const val COLOR_ANNOTATION = 0xFF61AFEF.toInt()  // Dodger Blue
    const val COLOR_TAG = 0xFFE06C75.toInt()         // Coral Red
    const val COLOR_ATTRIBUTE = 0xFFD19A66.toInt()   // Orange
    const val COLOR_OPERATOR = 0xFF56B6C2.toInt()    // Cyan

    data class SyntaxToken(
        val start: Int,
        val end: Int,
        val color: Int,
        val isItalic: Boolean = false
    )

    class SyntaxColorSpan(val colorVal: Int) : ForegroundColorSpan(colorVal)
    class SyntaxItalicSpan : StyleSpan(Typeface.ITALIC)

    var currentTheme: EditorTheme = EditorTheme.ONE_DARK

    fun isWithinHighlightLimit(length: Int, isLive: Boolean = false): Boolean {
        val budget = PerformanceModeManager.currentBudget
        val maxChars = if (isLive) budget.editorLiveHighlightChars else budget.editorMaxHighlightChars
        return length <= maxChars
    }

    /**
     * Builds a pre-highlighted SpannableStringBuilder completely off the main thread.
     */
    fun highlightToSpannable(text: CharSequence, language: SyntaxLanguage, theme: EditorTheme = currentTheme): SpannableStringBuilder {
        val builder = SpannableStringBuilder(text)
        if (language == SyntaxLanguage.PLAIN_TEXT || !isWithinHighlightLimit(text.length, isLive = false)) {
            return builder
        }

        val tokens = scan(text, language, theme)
        for (i in tokens.indices) {
            val token = tokens[i]
            builder.setSpan(
                SyntaxColorSpan(token.color),
                token.start,
                token.end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            if (token.isItalic) {
                builder.setSpan(
                    SyntaxItalicSpan(),
                    token.start,
                    token.end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
        return builder
    }

    /**
     * In-place span application for live editing on main thread.
     */
    fun applyHighlightTo(editable: Editable?, language: SyntaxLanguage, theme: EditorTheme = currentTheme) {
        if (editable == null || language == SyntaxLanguage.PLAIN_TEXT || !isWithinHighlightLimit(editable.length, isLive = true)) {
            clearSpans(editable)
            return
        }
        val tokens = scan(editable, language, theme)
        applyTokens(editable, tokens)
    }

    /**
     * Direct application of pre-scanned tokens from background thread.
     */
    fun applyTokens(editable: Editable?, tokens: List<SyntaxToken>) {
        if (editable == null) return
        val existingColorSpans = editable.getSpans(0, editable.length, SyntaxColorSpan::class.java)
        for (span in existingColorSpans) {
            editable.removeSpan(span)
        }
        val existingItalicSpans = editable.getSpans(0, editable.length, SyntaxItalicSpan::class.java)
        for (span in existingItalicSpans) {
            editable.removeSpan(span)
        }

        val len = editable.length
        for (i in tokens.indices) {
            val token = tokens[i]
            if (token.start < 0 || token.end > len || token.start >= token.end) continue
            editable.setSpan(
                SyntaxColorSpan(token.color),
                token.start,
                token.end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            if (token.isItalic) {
                editable.setSpan(
                    SyntaxItalicSpan(),
                    token.start,
                    token.end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
    }

    /**
     * Recolors only [from]..[to] of [editable]: spans there are replaced by the [tokens] that fall
     * inside, the rest of the text keeps its spans.
     */
    fun applyTokens(editable: Editable?, tokens: List<SyntaxToken>, from: Int, to: Int) {
        if (editable == null) return
        val len = editable.length
        val start = from.coerceIn(0, len)
        val end = to.coerceIn(start, len)
        for (span in editable.getSpans(start, end, SyntaxColorSpan::class.java)) {
            if (editable.getSpanStart(span) >= start && editable.getSpanEnd(span) <= end) editable.removeSpan(span)
        }
        for (span in editable.getSpans(start, end, SyntaxItalicSpan::class.java)) {
            if (editable.getSpanStart(span) >= start && editable.getSpanEnd(span) <= end) editable.removeSpan(span)
        }
        for (i in tokens.indices) {
            val token = tokens[i]
            if (token.start < start || token.end > end || token.end > len || token.start >= token.end) continue
            editable.setSpan(SyntaxColorSpan(token.color), token.start, token.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (token.isItalic) {
                editable.setSpan(SyntaxItalicSpan(), token.start, token.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    fun clearSpans(editable: Editable?) {
        if (editable == null) return
        val existingColorSpans = editable.getSpans(0, editable.length, SyntaxColorSpan::class.java)
        for (span in existingColorSpans) {
            editable.removeSpan(span)
        }
        val existingItalicSpans = editable.getSpans(0, editable.length, SyntaxItalicSpan::class.java)
        for (span in existingItalicSpans) {
            editable.removeSpan(span)
        }
    }

    /**
     * Linear O(N) tokenizer across any supported language.
     */
    fun scan(text: CharSequence, language: SyntaxLanguage, theme: EditorTheme = currentTheme): List<SyntaxToken> {
        if (language == SyntaxLanguage.PLAIN_TEXT || !isWithinHighlightLimit(text.length, isLive = false)) {
            return emptyList()
        }
        return scanPart(text, language, theme)
    }

    /**
     * The tokens of [text], whatever its length: a part of a larger document cut where no token
     * spans the cut (see [safeParts], which tells what language it is [inside] of), so it scans as
     * it would within the whole text.
     */
    fun scanPart(
        text: CharSequence, language: SyntaxLanguage, theme: EditorTheme = currentTheme,
        inside: SyntaxLanguage? = null, isPart: Boolean = false
    ): List<SyntaxToken> {
        if (language == SyntaxLanguage.PLAIN_TEXT) return emptyList()
        if (language == SyntaxLanguage.SMALI) return SmaliSyntaxScanner.scan(text, theme)
        if (language == SyntaxLanguage.JAVA_BYTECODE) return JavaBytecodeSyntaxScanner.scan(text, theme)
        val tokens = ArrayList<SyntaxToken>(minOf(text.length / 5, 15_000))
        scanInto(text, language, theme, tokens, null, inside, isPart)
        return tokens
    }

    /**
     * Lines longer than this (an inline base64 image, a minified script inside an HTML page) are
     * left in the text color: tokenizing them gave one line thousands of spans that the editor
     * redrew on every scroll. Before, one such line turned off the colors of the whole file (a861).
     */
    const val HUGE_LINE_CHARS = 10_000

    /**
     * The lines of [text] longer than [maxLineChars], as start/end offset pairs (line breaks
     * excluded), in order. Lines end as the editor counts them: '\n', "\r\n" or a lone '\r'.
     * Empty when there is none, the usual case; one pass, no copy of the text.
     */
    fun hugeLineRanges(text: CharSequence, maxLineChars: Int = HUGE_LINE_CHARS): IntArray {
        var out = IntArray(0)
        var size = 0
        var lineStart = 0
        val n = text.length
        var i = 0
        while (i <= n) {
            val c = if (i < n) text[i] else '\n'
            if (c == '\n' || c == '\r') {
                if (i - lineStart > maxLineChars) {
                    if (size + 2 > out.size) out = out.copyOf(maxOf(8, out.size * 2))
                    out[size++] = lineStart
                    out[size++] = i
                }
                if (c == '\r' && i + 1 < n && text[i + 1] == '\n') i++
                lineStart = i + 1
            }
            i++
        }
        return out.copyOf(size)
    }

    /**
     * [text] with the characters of [ranges] (see [hugeLineRanges]) read as spaces: same length and
     * line breaks, so token offsets stay those of [text], but the scanner skips a huge line as
     * whitespace instead of tokenizing it.
     */
    class HugeLineMask(internal val source: CharSequence, private val ranges: IntArray) : CharSequence {
        // The scan reads forward: the range last hit is checked first.
        private var hint = 0

        override val length: Int get() = source.length

        override fun get(index: Int): Char {
            if (ranges.isEmpty()) return source[index]
            var r = hint
            if (r >= ranges.size || (r > 0 && index < ranges[r - 1])) {
                // Read backwards past the range before: find the first range ending after index.
                var lo = 0
                var hi = ranges.size / 2 - 1
                while (lo < hi) {
                    val mid = (lo + hi) ushr 1
                    if (ranges[mid * 2 + 1] <= index) lo = mid + 1 else hi = mid
                }
                r = lo * 2
            }
            while (r + 2 < ranges.size && ranges[r + 1] <= index) r += 2
            hint = r
            return if (index >= ranges[r] && index < ranges[r + 1]) ' ' else source[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence {
            val sb = StringBuilder(endIndex - startIndex)
            for (i in startIndex until endIndex) sb.append(get(i))
            return sb
        }

        override fun toString(): String = subSequence(0, length).toString()
    }

    /**
     * [tokens] with no part inside [ranges]: a token running into a huge line (a block comment
     * left open) is cut there and resumes after it, so those lines stay in the text color.
     */
    fun withoutRanges(tokens: List<SyntaxToken>, ranges: IntArray): List<SyntaxToken> {
        if (ranges.isEmpty()) return tokens
        val out = ArrayList<SyntaxToken>(tokens.size)
        var r = 0
        var inOrder = true
        for (i in 1 until tokens.size) if (tokens[i].start < tokens[i - 1].start) { inOrder = false; break }
        val sorted = if (inOrder) tokens else tokens.sortedBy { it.start }
        for (token in sorted) {
            var start = token.start
            val end = token.end
            while (r < ranges.size && ranges[r + 1] <= start) r += 2
            var k = r
            while (start < end) {
                if (k >= ranges.size || end <= ranges[k]) {
                    out.add(if (start == token.start) token else token.copy(start = start))
                    break
                }
                if (start < ranges[k]) out.add(token.copy(start = start, end = ranges[k]))
                start = maxOf(start, ranges[k + 1])
                k += 2
            }
        }
        return out
    }

    /**
     * [scanPart] of [text] where lines longer than [maxLineChars] get no tokens and cost no
     * tokenizing (they read as spaces); every other line is colored as usual.
     */
    fun scanSkippingHugeLines(
        text: CharSequence, language: SyntaxLanguage, theme: EditorTheme = currentTheme,
        maxLineChars: Int = HUGE_LINE_CHARS
    ): List<SyntaxToken> {
        val ranges = hugeLineRanges(text, maxLineChars)
        if (ranges.isEmpty()) return scanPart(text, language, theme)
        return withoutRanges(scanPart(HugeLineMask(text, ranges), language, theme), ranges)
    }

    /**
     * Lines (counted as the editor does: '\n', "\r\n" or a lone '\r' end one) where the scan is
     * between tokens, about every [everyChars] characters, the first being line 0. A document too
     * large to color at once is colored a part at a time from these lines (see ChunkedSpans);
     * this pass keeps no tokens, so it costs no memory whatever the size.
     */
    fun safeLineStarts(text: CharSequence, language: SyntaxLanguage, everyChars: Int): IntArray =
        safeParts(text, language, everyChars).lines

    /** [lines] where parts of a document start, and the script or style sheet each one is [inside] of. */
    class Parts(val lines: IntArray, val inside: Array<SyntaxLanguage?>)

    /** [safeLineStarts], also within the scripts and style sheets of a page. */
    fun safeParts(text: CharSequence, language: SyntaxLanguage, everyChars: Int): Parts {
        val starts = LineStarts(text, everyChars)
        // Smali and Java bytecode have no token over two lines: every line start is between tokens.
        if (language == SyntaxLanguage.SMALI || language == SyntaxLanguage.JAVA_BYTECODE ||
            language == SyntaxLanguage.PLAIN_TEXT
        ) {
            for (i in 1 until text.length) {
                val c = text[i - 1]
                if (c == '\n' || (c == '\r' && text[i] != '\n')) starts.offer(i, null)
            }
        } else {
            scanInto(text, language, EditorTheme.ONE_DARK, null, starts)
        }
        return starts.toParts()
    }

    /** Collects [safeLineStarts]: offers are at increasing offsets, each between two tokens. */
    private class LineStarts(private val text: CharSequence, private val everyChars: Int) : SyntaxLexer.Starts {
        private var lines = IntArray(16).also { it[0] = 0 }
        private var insides = arrayOfNulls<SyntaxLanguage>(16)
        private var size = 1
        private var next = everyChars
        private var countedTo = 0
        private var line = 0

        override fun offer(offset: Int, inside: SyntaxLanguage?) {
            if (offset == 0) insides[0] = inside
            if (offset < next || offset <= 0 || offset >= text.length) return
            val before = text[offset - 1]
            val atLineStart = before == '\n' || (before == '\r' && text[offset] != '\n')
            if (!atLineStart) return
            // Count the line breaks up to here (each character once over the whole pass).
            var i = countedTo
            while (i < offset) {
                val c = text[i]
                if (c == '\n' || (c == '\r' && (i + 1 >= text.length || text[i + 1] != '\n'))) line++
                i++
            }
            countedTo = offset
            if (size == lines.size) {
                lines = lines.copyOf(size * 2)
                insides = insides.copyOf(size * 2)
            }
            insides[size] = inside
            lines[size++] = line
            next = offset + everyChars
        }

        fun toParts() = Parts(lines.copyOf(size), insides.copyOf(size))
    }

    /**
     * The tokenizer: adds tokens to [sink] (none when null) and, with [starts], offers it each
     * offset where it stands between two tokens.
     */
    private fun scanInto(
        text: CharSequence, language: SyntaxLanguage, theme: EditorTheme,
        sink: MutableList<SyntaxToken>?, starts: LineStarts?, inside: SyntaxLanguage? = null, isPart: Boolean = false
    ) {
        SyntaxLexer(text, language, theme, sink, starts).run(inside, isPart)
    }
}
