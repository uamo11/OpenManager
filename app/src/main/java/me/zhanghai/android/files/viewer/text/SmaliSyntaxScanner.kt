/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import me.zhanghai.android.files.viewer.text.FastSyntaxScanner.SyntaxToken

/**
 * Smali colored by role, like MT/NP Manager (users found ours flat: one color for directives,
 * modifiers and every opcode). Line based and linear:
 * - `.method`, `.end`, `.registers`… and access modifiers: keyword
 * - the instruction (first word of a line): annotation (blue)
 * - registers `v0`, `p1`: tag
 * - type descriptors `Lpkg/Cls;`, `[I`, the letters of a signature: type
 * - labels `:cond_0`, `->`: operator
 * - strings, numbers (`0x1f`, `-0x2L`, `true`, `null`), `#` comments
 */
object SmaliSyntaxScanner {

    private val MODIFIERS = setOf(
        "public", "private", "protected", "static", "final", "synchronized", "volatile", "bridge",
        "transient", "varargs", "native", "interface", "abstract", "strictfp", "synthetic",
        "annotation", "enum", "constructor", "declared-synchronized",
        // After `.end`, and annotation visibility.
        "method", "field", "subannotation", "param", "parameter", "local", "packed-switch",
        "sparse-switch", "array-data", "build", "runtime", "system"
    )

    private const val PRIMITIVES = "VZBSCIJFD"

    fun scan(text: CharSequence, theme: EditorTheme): List<SyntaxToken> {
        val tokens = ArrayList<SyntaxToken>(kotlin.math.min(text.length / 8, 20_000))
        val len = text.length
        var i = 0
        while (i < len) {
            val lineEnd = indexOfLineEnd(text, i)
            scanLine(text, i, lineEnd, theme, tokens)
            i = lineEnd + 1
        }
        return tokens
    }

    private fun scanLine(text: CharSequence, from: Int, end: Int, theme: EditorTheme, out: MutableList<SyntaxToken>) {
        var i = skipSpaces(text, from, end)
        if (i >= end) return
        // The first word says what the line is.
        when (text[i]) {
            '#' -> {
                out.add(SyntaxToken(i, end, theme.commentColor, isItalic = true))
                return
            }
            '.' -> {
                val w = wordEnd(text, i + 1, end)
                out.add(SyntaxToken(i, w, theme.keywordColor))
                i = w
            }
            ':' -> {
                val w = wordEnd(text, i + 1, end)
                out.add(SyntaxToken(i, w, theme.operatorColor))
                i = w
            }
            else -> {
                // Not array-data values (`0x1t`) nor annotation elements (`value = …`).
                val c = text[i]
                if (isWordChar(c) && !c.isDigit() && c != '-') {
                    val w = wordEnd(text, i, end)
                    val next = skipSpaces(text, w, end)
                    if (next >= end || text[next] != '=') {
                        out.add(SyntaxToken(i, w, theme.annotationColor))
                        i = w
                    }
                }
            }
        }
        // The rest: operands.
        var inParams = false
        var returnTypeNext = false
        var lastStart = -1
        while (i < end) {
            if (i == lastStart) {
                i++
                continue
            }
            lastStart = i
            val c = text[i]
            when {
                c == ' ' || c == '\t' || c == ',' || c == '{' || c == '}' || c == '\r' -> {
                    returnTypeNext = false
                    i++
                }
                c == '#' -> {
                    out.add(SyntaxToken(i, end, theme.commentColor, isItalic = true))
                    return
                }
                c == '"' || c == '\'' -> {
                    val s = i
                    i++
                    while (i < end && text[i] != c) {
                        if (text[i] == '\\' && i + 1 < end) i++
                        i++
                    }
                    if (i < end) i++
                    out.add(SyntaxToken(s, i, theme.stringColor))
                }
                c == '-' && i + 1 < end && text[i + 1] == '>' -> {
                    out.add(SyntaxToken(i, i + 2, theme.operatorColor))
                    i += 2
                }
                c == ':' -> {
                    // A label (`:cond_0`), or the `:` of `name:Type` before a field's type.
                    if (i + 1 < end && isWordChar(text[i + 1]) && (i == from || !isWordChar(text[i - 1]))) {
                        val w = wordEnd(text, i + 1, end)
                        out.add(SyntaxToken(i, w, theme.operatorColor))
                        i = w
                    } else {
                        i++
                        val d = descriptorEnd(text, i, end)
                        if (d > i) {
                            out.add(SyntaxToken(i, d, theme.typeColor))
                            i = d
                        }
                    }
                }
                c == '(' -> {
                    inParams = true
                    i++
                }
                c == ')' -> {
                    inParams = false
                    returnTypeNext = true
                    i++
                }
                inParams || returnTypeNext -> {
                    returnTypeNext = false
                    val d = descriptorEnd(text, i, end)
                    if (d > i) {
                        out.add(SyntaxToken(i, d, theme.typeColor))
                        i = d
                    } else {
                        i++
                    }
                }
                c == '-' || c.isDigit() -> {
                    val s = i
                    if (c == '-') i++
                    if (i < end && text[i].isDigit()) {
                        i = wordEnd(text, i, end)
                        out.add(SyntaxToken(s, i, theme.numberColor))
                    }
                }
                c == 'L' || c == '[' -> {
                    val d = descriptorEnd(text, i, end)
                    if (d > i && (text[d - 1] == ';' || c == '[')) {
                        out.add(SyntaxToken(i, d, theme.typeColor))
                        i = d
                    } else {
                        i = word(text, i, end, theme, out)
                    }
                }
                isWordChar(c) -> i = word(text, i, end, theme, out)
                else -> i++
            }
        }
    }

    /** An operand word: register, modifier, literal or plain name. */
    private fun word(text: CharSequence, start: Int, end: Int, theme: EditorTheme, out: MutableList<SyntaxToken>): Int {
        val w = wordEnd(text, start, end)
        if (w == start) return start + 1
        val color = when {
            isRegister(text, start, w) -> theme.tagColor
            matches(text, start, w, "true") || matches(text, start, w, "false") ||
                matches(text, start, w, "null") -> theme.numberColor
            text.subSequence(start, w).toString() in MODIFIERS -> theme.keywordColor
            else -> 0
        }
        if (color != 0) out.add(SyntaxToken(start, w, color))
        return w
    }

    /** End of one type descriptor at [start]: `[`*, then a primitive letter or `L…;`. */
    private fun descriptorEnd(text: CharSequence, start: Int, end: Int): Int {
        var i = start
        while (i < end && text[i] == '[') i++
        if (i >= end) return start
        val c = text[i]
        if (c == 'L') {
            var j = i + 1
            while (j < end && text[j] != ';' && text[j] != ' ' && text[j] != ',' && text[j] != ')') j++
            return if (j < end && text[j] == ';' && j > i + 1) j + 1 else start
        }
        return if (PRIMITIVES.indexOf(c) >= 0) i + 1 else start
    }

    private fun isRegister(text: CharSequence, start: Int, end: Int): Boolean {
        if (end - start < 2) return false
        val c = text[start]
        if (c != 'v' && c != 'p') return false
        for (k in start + 1 until end) if (!text[k].isDigit()) return false
        return true
    }

    private fun matches(text: CharSequence, start: Int, end: Int, word: String): Boolean {
        if (end - start != word.length) return false
        for (k in word.indices) if (text[start + k] != word[k]) return false
        return true
    }

    private fun isWordChar(c: Char): Boolean =
        c.isLetterOrDigit() || c == '_' || c == '$' || c == '-' || c == '/' || c == '<' || c == '>' || c == '.'

    private fun wordEnd(text: CharSequence, start: Int, end: Int): Int {
        var i = start
        while (i < end) {
            val c = text[i]
            // `->` ends a name (Lcls;->name), so does a field's `:`.
            if (c == '-' && i + 1 < end && text[i + 1] == '>') break
            if (!isWordChar(c)) break
            i++
        }
        return i
    }

    private fun skipSpaces(text: CharSequence, from: Int, end: Int): Int {
        var i = from
        while (i < end && (text[i] == ' ' || text[i] == '\t')) i++
        return i
    }

    private fun indexOfLineEnd(text: CharSequence, from: Int): Int {
        var i = from
        while (i < text.length && text[i] != '\n') i++
        return i
    }
}
