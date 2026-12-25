/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import me.zhanghai.android.files.viewer.text.FastSyntaxScanner.SyntaxToken

/**
 * One pass over a document, from left to right and without going back, that adds its tokens to
 * [sink] (none when null: only the cuts of [starts] are wanted).
 *
 * What a character means depends on where it is: code inside a string (`"${name}"`), a script or a
 * style sheet inside a page, PHP inside HTML. Those are followed by calling into each other, and a
 * cut is only offered outside of all of them, or inside a script, a style sheet or PHP, which is
 * then told with the cut so that the scan can go on from there.
 *
 * Whatever is remembered from one token to the next (is this `/` a division?) is forgotten at each
 * line, so a part of a document gets the same colors as within the whole.
 */
internal class SyntaxLexer(
    private val text: CharSequence,
    private val language: SyntaxLanguage,
    private val theme: EditorTheme,
    private val sink: MutableList<SyntaxToken>?,
    private val starts: Starts?
) {
    interface Starts {
        fun offer(offset: Int, inside: SyntaxLanguage?)
    }

    private var i = 0
    private var end = text.length

    /** How deep inside strings, tags… this is: no cuts there, and no endless recursion. */
    private var nest = 0
    private var inside: SyntaxLanguage? = null
    private val php = language == SyntaxLanguage.PHP

    // Only within a line.
    /** The last character that was not a space; [WORD] after a name and [EXPRESSION] after `return`. */
    private var prev = NOTHING
    private var naming = 0
    private var lineStart = true

    /** The word that ends the text started by `<<WORD`, read when the line ends. */
    private var heredoc: String? = null

    /** From the start of [text], within [startInside]; [isPart] of a document or all of it. */
    fun run(startInside: SyntaxLanguage?, isPart: Boolean) {
        // #!/bin/sh, but not #![allow(…)] of Rust.
        if (text.length > 2 && text[0] == '#' && text[1] == '!' && text[2] != '[' &&
            language != SyntaxLanguage.MARKDOWN
        ) {
            comment(lineEnd(0))
        }
        val first = startInside ?: if (php && !isPart && indexOf("<?", 0) < 0) SyntaxLanguage.PHP else null
        if (first != null) {
            starts?.offer(0, first)
            region(first)
        }
        when (language) {
            SyntaxLanguage.PHP, SyntaxLanguage.HTML, SyntaxLanguage.XML -> markup()
            SyntaxLanguage.CSS -> css()
            SyntaxLanguage.SHELL -> shell()
            SyntaxLanguage.JSON -> json()
            else -> if (!SyntaxLineLexer.scan(language, text, theme, sink, starts, i)) code(SyntaxRules.of(language))
        }
    }

    // ---- Shared ----

    private fun emit(from: Int, to: Int, color: Int, italic: Boolean = false) {
        if (sink != null && to > from) sink.add(SyntaxToken(from, to, color, italic))
    }

    private fun offer() {
        if (nest == 0 && heredoc == null) starts?.offer(i, inside)
    }

    private fun comment(to: Int) {
        val from = i
        i = to
        emit(from, to, theme.commentColor, italic = true)
    }

    private fun at(offset: Int): Char = if (offset in 0 until end) text[offset] else NOTHING

    private fun startsWith(prefix: String, offset: Int = i): Boolean {
        if (offset + prefix.length > end) return false
        for (j in prefix.indices) if (text[offset + j] != prefix[j]) return false
        return true
    }

    private fun lineEnd(from: Int): Int {
        var j = from
        while (j < end && text[j] != '\n' && text[j] != '\r') j++
        return j
    }

    private fun indexOf(word: String, from: Int, to: Int = end, source: CharSequence = text): Int {
        val first = word[0]
        var j = from
        val last = to - word.length
        while (j <= last) {
            if (source[j].lowercaseChar() == first) {
                var k = 1
                while (k < word.length && source[j + k].lowercaseChar() == word[k]) k++
                if (k == word.length) return j
            }
            j++
        }
        return -1
    }

    /** After the end of a line: what was known of it is forgotten, and `<<WORD` texts start. */
    private fun newLine() {
        if (text[i] == '\r' && at(i + 1) == '\n') i++
        i++
        prev = NOTHING
        naming = 0
        lineStart = true
        val word = heredoc ?: return
        heredoc = null
        val from = i
        while (i < end) {
            val to = lineEnd(i)
            var j = i
            while (j < to && (text[j] == ' ' || text[j] == '\t')) j++
            if (startsWith(word, j)) {
                val after = j + word.length
                if (after >= to || !(text[after].isLetterOrDigit() || text[after] == '_')) {
                    emit(from, i, theme.stringColor)
                    i = after
                    emit(j, i, theme.keywordColor)
                    return
                }
            }
            i = to
            if (i < end) i += if (text[i] == '\r' && at(i + 1) == '\n') 2 else 1
        }
        emit(from, i, theme.stringColor)
    }

    // ---- Languages inside another ----

    /** From here to the end of a script, a style sheet or PHP code inside a page. */
    private fun region(which: SyntaxLanguage) {
        inside = which
        prev = NOTHING
        when (which) {
            SyntaxLanguage.PHP -> phpCode()
            else -> {
                val outerEnd = end
                // In the text itself: the end of a script may be on a line too long to color.
                val raw = (text as? FastSyntaxScanner.HugeLineMask)?.source ?: text
                val close = indexOf(if (which == SyntaxLanguage.CSS) "</style" else "</script", i, end, raw)
                if (close >= 0) end = close
                if (which == SyntaxLanguage.CSS) css() else code(SyntaxRules.of(which))
                i = maxOf(i, end)
                end = outerEnd
            }
        }
        inside = null
    }

    private fun phpCode() {
        val rules = SyntaxRules.of(SyntaxLanguage.PHP)
        while (i < end) {
            offer()
            if (text[i] == '?' && at(i + 1) == '>') {
                emit(i, i + 2, theme.annotationColor)
                i += 2
                return
            }
            step(rules)
        }
    }

    /** `<?php … ?>` within something else. */
    private fun phpTag() {
        val from = i
        i += 2
        if (startsWith("php")) i += 3 else if (at(i) == '=') i++
        emit(from, i, theme.annotationColor)
        val outer = inside
        val outerPrev = prev
        inside = SyntaxLanguage.PHP
        prev = NOTHING
        phpCode()
        inside = outer
        prev = outerPrev
    }

    // ---- Markup ----

    private fun markup() {
        while (i < end) {
            offer()
            val c = text[i]
            if (c == '&') {
                val from = i++
                while (i < end && i - from < 12 && (text[i].isLetterOrDigit() || text[i] == '#')) i++
                if (at(i) == ';' && i - from > 1) emit(from, ++i, theme.numberColor) else i = from + 1
            } else if (c != '<') {
                i++
            } else if (startsWith("<!--")) {
                val close = indexOf("-->", i + 4)
                comment(if (close < 0) end else close + 3)
            } else if (startsWith("<![CDATA[")) {
                val close = indexOf("]]>", i)
                val to = if (close < 0) end else close + 3
                emit(i, to, theme.stringColor)
                i = to
            } else if (at(i + 1) == '!') {
                val from = i
                while (i < end && text[i] != '>') i++
                if (i < end) i++
                emit(from, i, theme.annotationColor)
            } else if (at(i + 1) == '?' && !startsWith("<?xml") && language != SyntaxLanguage.XML) {
                phpTag()
            } else if (at(i + 1) == '/' || at(i + 1) == '?' || at(i + 1).isLetter() || at(i + 1) == '_') {
                tag()
            } else {
                i++
            }
        }
    }

    private fun tag() {
        val from = i
        nest++
        i++
        val closing = at(i) == '/'
        if (closing || at(i) == '?') i++
        val nameStart = i
        while (i < end && isTagName(text[i])) i++
        val name = if (language == SyntaxLanguage.XML || closing || i - nameStart !in 5..6) "" else
            text.subSequence(nameStart, i).toString().lowercase(java.util.Locale.ROOT)
        emit(from, i, theme.tagColor)
        var closed = false
        while (i < end) {
            val c = text[i]
            if (c == '>') {
                emit(i, ++i, theme.tagColor)
                closed = true
                break
            } else if ((c == '/' || c == '?') && at(i + 1) == '>') {
                emit(i, i + 2, theme.tagColor)
                i += 2
                break
            } else if (c == '<') {
                // A tag without its end, being written: the next one starts here.
                if (php && at(i + 1) == '?') phpTag() else break
            } else if (c == '"' || c == '\'') {
                attributeValue(c)
            } else if (c == '=') {
                emit(i, ++i, theme.operatorColor)
                while (i < end && text[i] <= ' ') i++
                val valueStart = i
                while (i < end && text[i] > ' ' && text[i] !in "\"'<>") i++
                emit(valueStart, i, theme.stringColor)
            } else if (c <= ' ' || c == '/') {
                i++
            } else {
                val attributeStart = i++
                while (i < end && text[i] > ' ' && text[i] !in "=/<>\"'") i++
                emit(attributeStart, i, theme.attributeColor)
            }
        }
        val tagEnd = i
        nest--
        if (!closed) return
        if (name == "style") {
            region(SyntaxLanguage.CSS)
        } else if (name == "script") {
            when {
                indexOf("template", from, tagEnd) >= 0 || indexOf("text/html", from, tagEnd) >= 0 -> Unit
                indexOf("lang=\"ts", from, tagEnd) >= 0 -> region(SyntaxLanguage.TYPESCRIPT)
                else -> region(SyntaxLanguage.JAVASCRIPT)
            }
        }
    }

    private fun isTagName(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '-' || c == ':' || c == '.'

    private fun attributeValue(quote: Char) {
        val start = i
        var j = i + 1
        var firstLineEnd = -1
        while (j < end && text[j] != quote) {
            val c = text[j]
            if (c == '<' && php && at(j + 1) == '?') {
                emit(i, j, theme.stringColor)
                i = j
                phpTag()
                j = i
                continue
            }
            if (c == '\n' || c == '\r') {
                if (firstLineEnd < 0) firstLineEnd = j
            } else if (c == '<' && firstLineEnd >= 0) {
                break
            }
            j++
        }
        if (j < end && text[j] == quote) {
            j++
        } else if (firstLineEnd > i) {
            // Its end is missing: only the line where it starts looks like a value.
            j = firstLineEnd
        }
        emit(i, j, theme.stringColor)
        i = maxOf(j, start + 1)
    }

    // ---- CSS, SCSS and Less ----

    private fun css() {
        while (i < end) {
            offer()
            val c = text[i]
            if (c <= ' ' || c == '{' || c == '}' || c == ';' || c == ',') {
                i++
            } else if (!cssComment()) {
                nest++
                cssStatement()
                nest--
            }
        }
    }

    private fun cssComment(): Boolean {
        if (text[i] != '/') return false
        if (at(i + 1) == '*') {
            val close = indexOf("*/", i + 2)
            comment(if (close < 0) end else close + 2)
            return true
        }
        if (at(i + 1) == '/' && (i == 0 || text[i - 1] != ':')) {
            comment(lineEnd(i))
            return true
        }
        return false
    }

    /** Where this statement ends, at a `{`, a `;` or a `}` of its own. */
    private fun cssStatementEnd(): Int {
        var j = i
        var parens = 0
        while (j < end) {
            val c = text[j]
            if (c in 'a'..'z' || c == ' ' || c in '0'..'9') {
                j++
                continue
            }
            when (c) {
                '"', '\'' -> {
                    j++
                    while (j < end && text[j] != c && text[j] != '\n') j += if (text[j] == '\\') 2 else 1
                }
                '/' -> if (at(j + 1) == '*') {
                    val close = indexOf("*/", j + 2)
                    j = if (close < 0) end else close + 1
                } else if (at(j + 1) == '/' && parens == 0 && text[maxOf(j - 1, 0)] != ':') {
                    j = lineEnd(j)
                }
                '#', '@' -> if (at(j + 1) == '{') while (j < end && text[j] != '}') j++
                '(' -> parens++
                ')' -> if (parens > 0) parens--
                // Of url(data:…;base64,…) unless a parenthesis was left open.
                ';' -> if (parens == 0) return j
                '{', '}' -> return j
            }
            j++
        }
        return end
    }

    private fun cssStatement() {
        val stop = cssStatementEnd()
        val outerEnd = end
        end = stop
        val opens = stop < outerEnd && text[stop] == '{'
        if (text[i] == '@') {
            val from = i++
            while (i < end && isCssName(text[i])) i++
            // `@name: value` is a variable of Less.
            emit(from, i, if (at(i) == ':') theme.tagColor else theme.keywordColor)
            cssValue()
        } else if (opens && at(i) != '$' && !startsWith("--")) {
            cssSelector()
        } else {
            val from = i
            while (i < end && (isCssName(text[i]) || text[i] == '$' || text[i] == '*')) i++
            val variable = text[from] == '$' || startsWith("--", from)
            emit(from, i, if (variable) theme.tagColor else theme.operatorColor)
            cssValue()
        }
        i = maxOf(i, end)
        end = outerEnd
    }

    private fun isCssName(c: Char): Boolean =
        c in 'a'..'z' || c == '-' || c in '0'..'9' || c in 'A'..'Z' || c == '_' || (c.code > 127 && c.isLetterOrDigit())

    private fun cssSelector() {
        while (i < end) {
            val from = i
            when (val c = text[i]) {
                '.', '#', ':' -> {
                    while (at(i) == c) i++
                    if (c == '#' && at(i) == '{') {
                        cssValuePart()
                    } else {
                        while (i < end && isCssName(text[i])) i++
                        emit(from, i, when (c) {
                            '.' -> theme.typeColor
                            '#' -> theme.functionColor
                            else -> theme.keywordColor
                        })
                    }
                }
                '[' -> {
                    i++
                    val name = i
                    while (i < end && isCssName(text[i])) i++
                    emit(name, i, theme.attributeColor)
                }
                '"', '\'' -> cssString(c)
                '&', '>', '+', '~', '*', '=' -> emit(i, ++i, theme.operatorColor)
                '/' -> if (!cssComment()) i++
                else -> if (isCssName(c)) {
                    while (i < end && (isCssName(text[i]) || text[i] == '%' || (text[i] == '.' && c.isDigit()))) i++
                    emit(from, i, if (c.isDigit()) theme.numberColor else theme.tagColor)
                } else {
                    i++
                }
            }
        }
    }

    private fun cssValue() {
        while (i < end) cssValuePart()
    }

    private fun cssString(quote: Char) {
        val from = i++
        while (i < end && text[i] != quote && text[i] != '\n') i += if (text[i] == '\\') 2 else 1
        i = minOf(i, end)
        if (at(i) == quote) i++
        emit(from, i, theme.stringColor)
    }

    private fun cssValuePart() {
        val from = i
        val c = text[i]
        when {
            c == '"' || c == '\'' -> cssString(c)
            c == '/' && cssComment() -> Unit
            c == '#' && at(i + 1) != '{' -> {
                i++
                while (i < end && text[i].isLetterOrDigit()) i++
                emit(from, i, theme.numberColor)
            }
            c.isDigit() || ((c == '.' || c == '-' || c == '+') && (at(i + 1).isDigit() || (at(i + 1) == '.' && at(i + 2).isDigit()))) -> {
                i++
                while (i < end && (text[i].isLetterOrDigit() || text[i] == '.' || text[i] == '%')) i++
                emit(from, i, theme.numberColor)
            }
            c == '$' || (c == '@' && at(i + 1) != '{') || startsWith("--") -> {
                i++
                while (i < end && isCssName(text[i])) i++
                emit(from, i, theme.tagColor)
            }
            c == '!' -> {
                i++
                while (i < end && isCssName(text[i])) i++
                emit(from, i, theme.keywordColor)
            }
            isCssName(c) -> {
                while (i < end && isCssName(text[i])) i++
                if (at(i) == '(') {
                    emit(from, i, theme.functionColor)
                    if (i - from == 3 && indexOf("url", from, i) == from && at(i + 1) != '"' && at(i + 1) != '\'') {
                        val address = ++i
                        while (i < end && text[i] != ')') i++
                        emit(address, i, theme.stringColor)
                    }
                } else if (at(i) == ':') {
                    emit(from, i, theme.operatorColor)
                } else {
                    emit(from, i, theme.stringColor)
                }
            }
            else -> i++
        }
        if (i == from) i++
    }

    // ---- JSON ----

    private fun json() {
        while (i < end) {
            offer()
            val from = i
            val c = text[i]
            if (c == '"' || c == '\'') {
                i++
                while (i < end && text[i] != c && text[i] != '\n' && text[i] != '\r') i += if (text[i] == '\\') 2 else 1
                i = minOf(i, end)
                if (at(i) == c) i++
                emit(from, i, if (isKeyEnd()) theme.tagColor else theme.stringColor)
            } else if (c.isDigit() || ((c == '-' || c == '+' || c == '.') && (at(i + 1).isDigit() || at(i + 1) == '.'))) {
                i++
                while (i < end && (text[i].isLetterOrDigit() || text[i] == '.' ||
                        ((text[i] == '-' || text[i] == '+') && text[i - 1].lowercaseChar() == 'e'))) i++
                emit(from, i, theme.numberColor)
            } else if (c.isLetter() || c == '_' || c == '$') {
                while (i < end && (text[i].isLetterOrDigit() || text[i] == '_' || text[i] == '$')) i++
                emit(from, i, if (isKeyEnd()) theme.tagColor else theme.keywordColor)
            } else if (c == '/' && at(i + 1) == '/') {
                comment(lineEnd(i))
            } else if (c == '/' && at(i + 1) == '*') {
                val close = indexOf("*/", i + 2)
                comment(if (close < 0) end else close + 2)
            } else if (c == ':' || c == ',') {
                emit(i, ++i, theme.operatorColor)
            } else {
                i++
            }
        }
    }

    private fun isKeyEnd(): Boolean {
        var j = i
        while (at(j) == ' ' || at(j) == '\t') j++
        return at(j) == ':'
    }

    // ---- Code ----

    private fun code(rules: SyntaxRules) {
        while (i < end) {
            offer()
            step(rules)
        }
    }

    /** Reads one token, and always moves forward. */
    private fun step(r: SyntaxRules) {
        val before = i
        val c = text[i]
        if (c <= ' ') {
            if (c == '\n' || c == '\r') newLine() else i++
            return
        }
        val kind = r.kindOf(c)
        if (kind and SyntaxRules.COMMENT != 0 && codeComment(r)) return
        when ((kind and SyntaxRules.KIND_MASK).toByte()) {
            SyntaxRules.NAME -> word(r)
            SyntaxRules.DIGIT -> number(r)
            SyntaxRules.OPERATOR -> operators(r)
            SyntaxRules.SPECIAL -> if (!special(r, c)) {
                if (c in OPERATORS) emit(i, i + 1, theme.operatorColor)
                i++
                prev = c
            }
            else -> if (c == '.' && at(i + 1).isDigit()) {
                number(r)
            } else {
                i++
                prev = if (c == '.' && prev == '.') ':' else c
            }
        }
        lineStart = false
        if (i == before) i++
    }

    private fun codeComment(r: SyntaxRules): Boolean {
        val start = r.blockStart
        if (start != null && startsWith(start) && (start != "=begin" || lineStart)) {
            val close = r.blockEnd!!
            var j = i + start.length
            var depth = 1
            while (j < end) {
                if (startsWith(close, j)) {
                    j += close.length
                    if (--depth == 0) break
                } else if (r.nestedComments && startsWith(start, j)) {
                    j += start.length
                    depth++
                } else {
                    j++
                }
            }
            comment(minOf(j, end))
            return true
        }
        for (prefix in r.lineComments) {
            if (!startsWith(prefix)) continue
            if (language == SyntaxLanguage.LUA && at(i + 2) == '[') {
                val to = luaLongEnd(i + 2)
                if (to > 0) {
                    comment(to)
                    return true
                }
            }
            // An attribute of PHP.
            if (prefix == "#" && at(i + 1) == '[' && r.arrowMember) continue
            var to = lineEnd(i)
            if (inside == SyntaxLanguage.PHP) {
                val close = indexOf("?>", i, to)
                if (close >= 0) to = close
            }
            comment(to)
            return true
        }
        return false
    }

    private fun operators(r: SyntaxRules) {
        val from = i
        while (i < end) {
            val kind = r.kindOf(text[i])
            if ((kind and SyntaxRules.KIND_MASK).toByte() != SyntaxRules.OPERATOR) break
            if (i > from && kind and SyntaxRules.COMMENT != 0) break
            if (inside == SyntaxLanguage.PHP && text[i] == '?' && at(i + 1) == '>') break
            i++
        }
        if (i == from) i++
        emit(from, i, theme.operatorColor)
        val last = text[i - 1]
        prev = if (r.arrowMember && i - from >= 2 && ((last == '>' && text[i - 2] == '-') || (last == ':' && text[i - 2] == ':'))) '.' else last
        naming = 0
    }

    private fun number(r: SyntaxRules) {
        val from = i
        val c = text[i++]
        val based = c == '0' && at(i).lowercaseChar().let { it == 'x' || it == 'b' || it == 'o' }
        var dot = c == '.'
        while (i < end) {
            val ch = text[i]
            if (ch.isDigit() || ch == '_') {
                i++
            } else if (ch == '\'' && r.quoteInNumbers && at(i + 1).isLetterOrDigit()) {
                i += 2
            } else if (ch == '.' && !dot && !based && at(i + 1).isDigit()) {
                dot = true
                i += 2
            } else if ((ch == 'e' || ch == 'E') && !based && (at(i + 1) == '+' || at(i + 1) == '-') && at(i + 2).isDigit()) {
                i += 3
            } else if (ch.isLetter()) {
                // Hexadecimal digits, or what follows a number: `10L`, `1.5f`, `3u32`, `.4em`.
                i++
            } else {
                break
            }
        }
        emit(from, i, theme.numberColor)
        prev = WORD
        naming = 0
    }

    private fun word(r: SyntaxRules) {
        val from = i
        var hash = 0
        while (i < end) {
            val c = text[i]
            // Get-ChildItem
            if (!r.isNamePart(c) && !(c == '-' && language == SyntaxLanguage.POWERSHELL && at(i + 1).isLetter())) break
            hash = hash * 31 + r.words.fold(c).code
            i++
        }
        if (i == from) {
            i++
            return
        }
        if (r.prefixes != SyntaxRules.PREFIX_NONE && i - from <= 3 && (at(i) == '"' || at(i) == '\'' || at(i) == '#') &&
            prefixedString(r, from)
        ) {
            prev = WORD
            return
        }
        if (language == SyntaxLanguage.RUBY && (at(i) == '?' || at(i) == '!') && at(i + 1) != '=' && at(i + 1) != '?') i++
        // Without colors only a regular expression depends on the words.
        if (sink == null && !r.regex) {
            prev = WORD
            return
        }
        val member = prev == '.'
        val known = r.words.find(text, from, i, hash)
        if (known != 0 && !(member && known and WordTable.KIND != WordTable.TYPE)) {
            naming = known and (WordTable.NAMES_TYPE or WordTable.NAMES_FUNCTION)
            prev = if (known and WordTable.EXPRESSION != 0) EXPRESSION else WORD
            emit(from, i, when (known and WordTable.KIND) {
                WordTable.KEYWORD -> theme.keywordColor
                WordTable.TYPE -> theme.typeColor
                WordTable.CONSTANT -> theme.numberColor
                WordTable.VARIABLE -> theme.tagColor
                else -> theme.functionColor
            })
            return
        }
        val named = naming
        naming = 0
        prev = WORD
        if (sink == null) return
        val color = when {
            r.cFamily && isReserved(from, i) -> theme.annotationColor
            named and WordTable.NAMES_TYPE != 0 && at(i) != '.' -> theme.typeColor
            named and WordTable.NAMES_FUNCTION != 0 && at(i) != '.' -> theme.functionColor
            else -> colorByLook(r, from, i, member)
        }
        if (color != 0) emit(from, i, color)
        if (color == theme.annotationColor && r.cFamily) attributeArguments(r)
    }

    /** `__attribute__`, `__declspec`… */
    private fun isReserved(from: Int, to: Int): Boolean =
        startsWith("__attribute__", from) && to - from == 13 || startsWith("__declspec", from) && to - from == 10 ||
            startsWith("__asm__", from) && to - from == 7

    /** The names within `((constructor, visibility("default")))`. */
    private fun attributeArguments(r: SyntaxRules) {
        while (at(i) == ' ') i++
        if (at(i) != '(') return
        var depth = 0
        while (i < end && text[i] != '\n' && text[i] != '\r') {
            val c = text[i]
            if (c == '(') {
                depth++
                i++
            } else if (c == ')') {
                i++
                if (--depth == 0) return
            } else if (c.isLetter() || c == '_') {
                val from = i
                while (i < end && r.isNamePart(text[i])) i++
                emit(from, i, theme.annotationColor)
            } else {
                step(r)
            }
        }
    }

    /** A name the language does not know: a call, a type or a constant by how it is written; or 0. */
    private fun colorByLook(r: SyntaxRules, from: Int, to: Int, member: Boolean): Int {
        var next = to
        if (r.cFamily || language == SyntaxLanguage.RUST) while (at(next) == ' ') next++
        if (language == SyntaxLanguage.RUST && at(to) == '!' && at(to + 1) != '=') {
            i = to + 1
            return theme.functionColor
        }
        if (language == SyntaxLanguage.POWERSHELL) {
            for (j in from until to) if (text[j] == '-') return theme.functionColor
        }
        val after = at(next)
        val call = after == '(' || (after == '<' && r.genericCalls && isGenericCall(next)) ||
            (r.lambdaCalls && at(to) == ' ' && at(to + 1) == '{' && text[from].isLowerCase()) ||
            (r.commandCalls && lineStart && at(to) == ' ' && (at(to + 1) == '"' || at(to + 1) == '\''))
        var upper = false
        var lower = false
        for (j in from until to) {
            val c = text[j]
            if (c in 'a'..'z' || c.isLowerCase()) {
                lower = true
                if (upper) break
            } else if (c in 'A'..'Z' || c.isUpperCase()) {
                upper = true
            }
        }
        var first = from
        while (first < to - 1 && (text[first] == '_' || text[first] == '$')) first++
        val startsUpper = text[first].isUpperCase()
        // Every public field starts with a capital letter there.
        if (member && !call && (language == SyntaxLanguage.GO || language == SyntaxLanguage.CSHARP)) return 0
        if (call) return if (startsUpper && lower && r.callsMakeTypes) theme.typeColor else theme.functionColor
        if (upper && !lower) {
            if (to - from == 1) return if (r.typesByCase) theme.typeColor else 0
            return if (r.constantsByCase && after != '<') theme.numberColor else if (r.typesByCase) theme.typeColor else 0
        }
        if (startsUpper && r.typesByCase) return theme.typeColor
        if (r.cFamily && to - from > 2 && text[to - 1] == 't' && text[to - 2] == '_') return theme.typeColor
        return 0
    }

    /** `<String, List<Int>>(` right after a name. */
    private fun isGenericCall(from: Int): Boolean {
        var depth = 0
        for (j in from until minOf(from + 80, end)) {
            when (val c = text[j]) {
                '<' -> depth++
                '>' -> if (--depth == 0) return at(j + 1) == '('
                ' ', ',', '.', '?', '*', '_', ':', '&', '[', ']' -> Unit
                else -> if (!c.isLetterOrDigit()) return false
            }
        }
        return false
    }

    // ---- What a quote, `@`, `#`, `$`… starts ----

    /** Whether [c] started something, already read. */
    private fun special(r: SyntaxRules, c: Char): Boolean {
        val from = i
        when (c) {
            '"' -> doubleQuote(r, from)
            '\'' -> if (!singleQuote(r, from)) return false
            '`' -> if (!backtick(r)) return false
            '@' -> if (!atSign(r)) return false
            '#' -> if (!hashSign(r)) return false
            '$' -> if (!dollar(r)) return false
            '/' -> return regex()
            '<' -> if (!lessThan(r)) return false
            '[' -> if (!bracket(r)) return false
            '\\' -> {
                // Zig: a line of a string.
                if (at(i + 1) != '\\') return false
                i = lineEnd(i)
                emit(from, i, theme.stringColor)
            }
            ':' -> {
                // Ruby: `:name`, unlike `a ? b : c` and `A::B`.
                if (at(i + 1) == ':') {
                    i += 2
                    emit(from, i, theme.operatorColor)
                    prev = ':'
                    return true
                }
                if (!(at(i + 1).isLetter() || at(i + 1) == '_') || (i > 0 && text[i - 1].isLetterOrDigit())) return false
                i++
                while (i < end && r.isNamePart(text[i])) i++
                emit(from, i, theme.annotationColor)
            }
            '-' -> {
                // PowerShell: -Parameter and -eq.
                if (!at(i + 1).isLetter() || (i > 0 && text[i - 1] > ' ' && text[i - 1] != '(')) return false
                i++
                while (i < end && r.isNamePart(text[i])) i++
                emit(from, i, theme.attributeColor)
            }
            else -> return false
        }
        prev = WORD
        naming = 0
        return true
    }

    private fun doubleQuote(r: SyntaxRules, from: Int) {
        if (r.triple && startsWith("\"\"\"")) {
            i += 3
            // Kotlin has no escapes there.
            string(r, from, '"', 3, multiline = true, raw = language == SyntaxLanguage.KOTLIN, holes = r.holes)
        } else {
            i++
            string(r, from, '"', 1, r.multiline, raw = !r.backslash, holes = r.holes, doubled = r.doubled)
        }
    }

    private fun singleQuote(r: SyntaxRules, from: Int): Boolean {
        when (r.single) {
            SyntaxRules.SINGLE_NONE -> return false
            SyntaxRules.SINGLE_CHAR -> {
                var j = i + 1
                while (j < end && text[j] != '\'' && text[j] != '\n' && text[j] != '\r') j += if (text[j] == '\\') 2 else 1
                // An apostrophe on its own, not a character.
                if (at(j) != '\'' || j - i > 14) return false
                i++
                string(r, from, '\'', 1, multiline = false)
            }
            SyntaxRules.SINGLE_LIFETIME -> {
                val size = if (at(i + 1).isHighSurrogate()) 2 else 1
                if (at(i + 1) == '\\' || at(i + 1 + size) == '\'') {
                    i++
                    string(r, from, '\'', 1, multiline = false)
                } else {
                    i++
                    while (i < end && r.isNamePart(text[i])) i++
                    emit(from, i, theme.annotationColor)
                }
            }
            SyntaxRules.SINGLE_RAW -> {
                i++
                string(r, from, '\'', 1, multiline = true, raw = true, doubled = true)
            }
            SyntaxRules.SINGLE_NIX -> {
                if (at(i + 1) != '\'') return false
                i += 2
                nixString(r, from)
            }
            SyntaxRules.SINGLE_SQL -> {
                i++
                sqlString(from)
            }
            else -> if (r.triple && startsWith("'''")) {
                i += 3
                string(r, from, '\'', 3, multiline = true)
            } else {
                i++
                string(
                    r, from, '\'', 1, r.single == SyntaxRules.SINGLE_MULTILINE,
                    holes = if (language == SyntaxLanguage.DART) r.holes else SyntaxRules.NO_HOLES
                )
            }
        }
        return true
    }

    /** `\'` is a quote in MySQL and the end of the string elsewhere: what follows tells which. */
    private fun sqlString(from: Int) {
        while (i < end) {
            val c = text[i++]
            if (c == '\\' && at(i) == '\'' && at(i + 1) !in ",); \n\r\u0000") {
                i++
            } else if (c == '\'') {
                if (at(i) != '\'') break
                i++
            }
        }
        emit(from, i, theme.stringColor)
    }

    private fun nixString(r: SyntaxRules, from: Int) {
        var piece = from
        while (i < end) {
            if (startsWith("''")) {
                if (at(i + 2) == '$' || at(i + 2) == '\'' || at(i + 2) == '\\') {
                    i += 3
                    continue
                }
                i += 2
                break
            }
            if (text[i] == '$' && at(i + 1) == '{' && nest < MAX_NEST) {
                emit(piece, i, theme.stringColor)
                hole(r, 2, '{', '}', multiline = true)
                piece = i
            } else {
                i++
            }
        }
        emit(piece, i, theme.stringColor)
    }

    /**
     * A string from [from] whose opening quotes were read: up to [count] times [quote], or to the
     * end of the line without [multiline]. Code in it is colored as code (see [SyntaxRules.holes]).
     */
    private fun string(
        r: SyntaxRules, from: Int, quote: Char, count: Int, multiline: Boolean, raw: Boolean = false,
        holes: Int = SyntaxRules.NO_HOLES, doubled: Boolean = false
    ) {
        var piece = from
        while (i < end) {
            val c = text[i]
            if (c == quote && (count == 1 || (at(i + 1) == quote && at(i + 2) == quote))) {
                if (doubled && count == 1 && at(i + 1) == quote) {
                    i += 2
                    continue
                }
                i += count
                break
            }
            if (c == '\n' || c == '\r') {
                if (!multiline) break
                i++
                continue
            }
            if (c == '`' && r.backtick == SyntaxRules.BACKTICK_ESCAPE && quote == '"') {
                i = minOf(i + 2, end)
                continue
            }
            if (c == '\\' && holes == SyntaxRules.HOLES_BACKSLASH && at(i + 1) == '(' && nest < MAX_NEST) {
                emit(piece, i, theme.stringColor)
                hole(r, 2, '(', ')', multiline)
                piece = i
                continue
            }
            if (c == '\\' && !raw) {
                val next = at(i + 1)
                if (next == '\n' || next == '\r') {
                    // Goes on in the next line.
                    i += if (next == '\r' && at(i + 2) == '\n') 3 else 2
                    continue
                }
                emit(piece, i, theme.stringColor)
                val escape = i
                i = minOf(i + 2, end)
                if (next == 'u' && at(i) == '{') {
                    while (i < end && i - escape < 12 && text[i] != '}' && text[i] != quote) i++
                    if (at(i) == '}') i++
                } else if (next == 'u' || next == 'x') {
                    val most = escape + if (next == 'u') 6 else 4
                    while (i < end && i < most && text[i].isLetterOrDigit() && text[i] != quote) i++
                }
                emit(escape, i, theme.operatorColor)
                piece = i
                continue
            }
            if (holes != SyntaxRules.NO_HOLES && nest < MAX_NEST && (c == '$' || c == '{' || c == '#')) {
                val at = i
                if (stringHole(r, holes, c, multiline, piece)) {
                    piece = i
                    continue
                }
                if (i > at) continue
            }
            i++
        }
        i = minOf(i, end)
        emit(piece, i, theme.stringColor)
    }

    /** Reads the code of a string at [i], after giving its color to the string from [piece]. */
    private fun stringHole(r: SyntaxRules, holes: Int, c: Char, multiline: Boolean, piece: Int): Boolean {
        val next = at(i + 1)
        val named = next.isLetter() || next == '_'
        when (holes) {
            SyntaxRules.HOLES_BRACE -> {
                if (c != '{') return false
                if (next == '{') {
                    i += 2
                    return false
                }
                emit(piece, i, theme.stringColor)
                hole(r, 1, '{', '}', multiline)
                return true
            }
            SyntaxRules.HOLES_HASH -> {
                if (c != '#' || next != '{') return false
                emit(piece, i, theme.stringColor)
                hole(r, 2, '{', '}', multiline)
                return true
            }
            SyntaxRules.HOLES_NAME -> {
                if (c != '$' || next != '{') return false
                emit(piece, i, theme.stringColor)
                bracedName()
                return true
            }
            SyntaxRules.HOLES_PHP -> if (c == '{' && next == '$') {
                emit(piece, i, theme.stringColor)
                hole(r, 1, '{', '}', multiline)
                return true
            }
            SyntaxRules.HOLES_POWERSHELL -> if (c == '$' && next == '(') {
                emit(piece, i, theme.stringColor)
                hole(r, 2, '(', ')', multiline)
                return true
            }
        }
        if (c != '$') return false
        if (next == '{' && holes != SyntaxRules.HOLES_PHP && holes != SyntaxRules.HOLES_POWERSHELL) {
            emit(piece, i, theme.stringColor)
            hole(r, 2, '{', '}', multiline)
            return true
        }
        if (!named || holes == SyntaxRules.HOLES_DOLLAR_BRACE) return false
        emit(piece, i, theme.stringColor)
        val from = i++
        while (i < end && (text[i].isLetterOrDigit() || text[i] == '_')) i++
        emit(from, i, theme.tagColor)
        return true
    }

    /** `${NAME}`, a name to the end. */
    private fun bracedName() {
        val from = i
        while (i < end && text[i] != '}' && text[i] != '\n') i++
        if (at(i) == '}') i++
        emit(from, i, theme.tagColor)
    }

    /** Code from [open] (after [size] characters) to its [close]. */
    private fun hole(r: SyntaxRules, size: Int, open: Char, close: Char, multiline: Boolean) {
        emit(i, i + size, theme.operatorColor)
        i += size
        val outerEnd = end
        if (!multiline) end = lineEnd(i)
        val outerPrev = prev
        prev = NOTHING
        naming = 0
        nest++
        var depth = 0
        while (i < end) {
            val c = text[i]
            if (c == close && depth == 0) break
            if (c == open) depth++ else if (c == close) depth--
            step(r)
        }
        nest--
        end = outerEnd
        prev = outerPrev
        if (at(i) == close) emit(i, ++i, theme.operatorColor)
    }

    private fun prefixedString(r: SyntaxRules, from: Int): Boolean {
        val quote = text[i]
        var raw = false
        var code = false
        for (j in from until i) {
            val c = text[j]
            when (r.prefixes) {
                SyntaxRules.PREFIX_C -> if (c == 'R') raw = true else if (c !in "LuU8") return false
                SyntaxRules.PREFIX_PYTHON -> when (c.lowercaseChar()) {
                    'r' -> raw = true
                    'f', 't' -> code = true
                    'b', 'u' -> Unit
                    else -> return false
                }
                SyntaxRules.PREFIX_RUST -> if (c == 'r') raw = true else if (c != 'b' && c != 'c') return false
                else -> if (c == 'r' && i - from == 1) raw = true else return false
            }
        }
        when (r.prefixes) {
            SyntaxRules.PREFIX_C -> {
                if (quote == '#') return false
                if (raw) {
                    if (quote != '"') return false
                    // R"tag( … )tag"
                    val tag = i + 1
                    var j = tag
                    while (j < end && j - tag <= 16 && text[j] != '(') j++
                    if (at(j) != '(') return false
                    val closing = ")" + text.subSequence(tag, j) + "\""
                    while (j < end && !startsWith(closing, j)) j++
                    i = minOf(j + closing.length, end)
                    emit(from, i, theme.stringColor)
                    return true
                }
                i++
                string(r, from, quote, 1, multiline = false)
            }
            SyntaxRules.PREFIX_RUST -> {
                if (raw) {
                    var j = i
                    while (at(j) == '#') j++
                    if (at(j) != '"') return false
                    val closing = "\"" + "#".repeat(j - i)
                    j++
                    while (j < end && !startsWith(closing, j)) j++
                    i = minOf(j + closing.length, end)
                    emit(from, i, theme.stringColor)
                    return true
                }
                if (quote == '#') return false
                i++
                string(r, from, quote, 1, multiline = quote == '"')
            }
            else -> {
                if (quote == '#') return false
                val triple = at(i + 1) == quote && at(i + 2) == quote
                i += if (triple) 3 else 1
                string(
                    r, from, quote, if (triple) 3 else 1, triple, raw = raw,
                    holes = if (code) SyntaxRules.HOLES_BRACE else SyntaxRules.NO_HOLES
                )
            }
        }
        return true
    }

    private fun backtick(r: SyntaxRules): Boolean {
        val from = i
        when (r.backtick) {
            SyntaxRules.BACKTICK_TEMPLATE -> {
                i++
                string(r, from, '`', 1, multiline = true, holes = SyntaxRules.HOLES_DOLLAR_BRACE)
            }
            SyntaxRules.BACKTICK_RAW -> {
                i++
                string(r, from, '`', 1, multiline = true, raw = true)
            }
            SyntaxRules.BACKTICK_NAME -> {
                var j = i + 1
                val most = minOf(end, i + 200)
                while (j < most && text[j] != '`' && text[j] != '\n') j++
                if (j >= most || text[j] != '`') return false
                i = j + 1
                val color = if (language == SyntaxLanguage.SQL) theme.attributeColor
                else if (naming and WordTable.NAMES_FUNCTION != 0 || at(i) == '(') theme.functionColor else 0
                if (color != 0) emit(from, i, color)
            }
            SyntaxRules.BACKTICK_ESCAPE -> if (at(i + 1) == '\n' || at(i + 1) == '\r') i++ else i = minOf(i + 2, end)
            else -> return false
        }
        return true
    }

    private fun atSign(r: SyntaxRules): Boolean {
        val from = i
        val next = at(i + 1)
        when (r.at) {
            SyntaxRules.AT_CSHARP -> {
                // @"…", $@"…" and @name.
                val verbatim = if (next == '"') 1 else if (next == '$' && at(i + 2) == '"') 2 else 0
                if (verbatim > 0) {
                    i += verbatim + 1
                    string(
                        r, from, '"', 1, multiline = true, raw = true, doubled = true,
                        holes = if (verbatim == 2) SyntaxRules.HOLES_BRACE else SyntaxRules.NO_HOLES
                    )
                    return true
                }
                i++
                return true
            }
            SyntaxRules.AT_POWERSHELL -> {
                if (next != '"' && next != '\'') return false
                // From @" to a line that starts with "@.
                var j = lineEnd(i)
                while (j < end && !((text[j] == '\n' || text[j] == '\r') && at(j + 1) == next && at(j + 2) == '@')) j++
                i = minOf(j + 3, end)
                emit(from, i, theme.stringColor)
                return true
            }
        }
        var j = i + 1
        while (r.at == SyntaxRules.AT_VARIABLE && at(j) == '@') j++
        if (!(at(j).isLetter() || at(j) == '_')) return false
        while (j < end && (text[j].isLetterOrDigit() || text[j] == '_' ||
                (r.at == SyntaxRules.AT_ANNOTATION && (text[j] == '.' || (text[j] == ':' && at(j + 1).isLetter()))))) j++
        i = j
        emit(from, i, when (r.at) {
            SyntaxRules.AT_VARIABLE -> theme.tagColor
            SyntaxRules.AT_FUNCTION -> theme.functionColor
            else -> theme.annotationColor
        })
        return true
    }

    private fun hashSign(r: SyntaxRules): Boolean {
        val from = i
        if (r.hash == SyntaxRules.HASH_ATTRIBUTE) {
            val open = if (at(i + 1) == '!') i + 2 else i + 1
            if (at(open) != '[') return false
            var depth = 0
            var j = open
            while (j < end) {
                val c = text[j++]
                if (c == '"') {
                    while (j < end && text[j] != '"' && text[j] != '\n') j += if (text[j] == '\\') 2 else 1
                    j++
                } else if (c == '[') {
                    depth++
                } else if (c == ']' && --depth == 0) {
                    break
                }
            }
            i = minOf(j, end)
            emit(from, i, theme.annotationColor)
            return true
        }
        if (r.hash == SyntaxRules.HASH_PREPROCESSOR && !lineStart) {
            i++
            emit(from, i, theme.operatorColor)
            return true
        }
        i++
        while (at(i) == ' ' || at(i) == '\t') i++
        val name = i
        while (i < end && text[i].isLetter()) i++
        if (i == name) return true
        emit(from, i, theme.annotationColor)
        if (r.hash != SyntaxRules.HASH_PREPROCESSOR) return true
        val length = i - name
        if (length == 7 && startsWith("include", name)) {
            while (at(i) == ' ' || at(i) == '\t') i++
            if (at(i) == '<') {
                val path = i
                val to = lineEnd(i)
                while (i < to && text[i] != '>') i++
                if (i < to) i++
                emit(path, i, theme.stringColor)
            }
        } else if (startsWith("error", name) || startsWith("warning", name) || startsWith("pragma", name)) {
            // Words, not code: `#error don't` has no string in it.
            val message = i
            i = lineEnd(i)
            emit(message, i, theme.stringColor)
        }
        return true
    }

    private fun dollar(r: SyntaxRules): Boolean {
        val from = i
        val next = at(i + 1)
        if (language == SyntaxLanguage.CSHARP) {
            val verbatim = next == '@' && at(i + 2) == '"'
            if (next != '"' && !verbatim) return false
            i += if (verbatim) 3 else 2
            if (!verbatim && at(i) == '"' && at(i + 1) == '"') {
                i += 2
                string(r, from, '"', 3, multiline = true, raw = true, holes = SyntaxRules.HOLES_BRACE)
            } else {
                string(r, from, '"', 1, verbatim, raw = verbatim, doubled = verbatim, holes = SyntaxRules.HOLES_BRACE)
            }
            return true
        }
        if (next == '{') {
            bracedName()
            return true
        }
        if (!r.dollarVariables) return false
        // `$$name$$ … $$` of PostgreSQL is code: only its marks are left alone.
        i++
        while (i < end && (text[i].isLetterOrDigit() || text[i] == '_' ||
                (text[i] == ':' && at(i + 1).isLetter() && language == SyntaxLanguage.POWERSHELL))) i++
        if (i == from + 1) {
            if (language == SyntaxLanguage.SQL || next <= ' ' || next == '(') return true
            if (language == SyntaxLanguage.RUBY || language == SyntaxLanguage.POWERSHELL) i++
        }
        emit(from, i, theme.tagColor)
        return true
    }

    /** `/…/flags`, only where a value can be and if it ends in its line; else a division. */
    private fun regex(): Boolean {
        if (prev == WORD || prev == ')' || prev == ']' || prev == '}' || prev == '.') return false
        var j = i + 1
        var inClass = false
        while (j < end) {
            when (text[j]) {
                '\n', '\r' -> return false
                '\\' -> j++
                '[' -> inClass = true
                ']' -> inClass = false
                '/' -> if (!inClass) {
                    if (j == i + 1) return false
                    j++
                    while (j < end && text[j].isLetter()) j++
                    emit(i, minOf(j, end), theme.operatorColor)
                    i = minOf(j, end)
                    prev = WORD
                    return true
                }
            }
            j++
        }
        return false
    }

    private fun bracket(r: SyntaxRules): Boolean {
        val from = i
        if (language == SyntaxLanguage.LUA) {
            val to = luaLongEnd(i)
            if (to < 0) return false
            i = to
            emit(from, i, theme.stringColor)
            return true
        }
        if (r.cFamily) {
            // [[nodiscard]]
            if (at(i + 1) != '[' || !at(i + 2).isLetter()) return false
            val close = indexOf("]]", i, lineEnd(i))
            if (close < 0) return false
            i = close + 2
            emit(from, i, theme.annotationColor)
            return true
        }
        // PowerShell: [string], [System.IO.File]
        var j = i + 1
        while (j < end && (text[j].isLetterOrDigit() || text[j] == '.' || text[j] == '_')) j++
        if (at(j) != ']' || !at(i + 1).isLetter()) return false
        i = j + 1
        emit(from + 1, j, theme.typeColor)
        return true
    }

    /** The end of `[[ … ]]` or `[==[ … ]==]` from [from], or -1. */
    private fun luaLongEnd(from: Int): Int {
        var j = from + 1
        while (at(j) == '=') j++
        if (at(j) != '[') return -1
        val closing = "]" + "=".repeat(j - from - 1) + "]"
        while (j < end && !startsWith(closing, j)) j++
        return minOf(j + closing.length, end)
    }

    private fun lessThan(r: SyntaxRules): Boolean {
        if (r.jsx) {
            if (php && at(i + 1) == '?') {
                phpTag()
                return true
            }
            if (prev == WORD || prev == ')' || prev == ']' || prev == '.') return false
            if (!at(i + 1).isLetter() && at(i + 1) != '>') return false
            if (nest >= MAX_NEST || !isElement()) return false
            element(r)
            return true
        }
        if (!startsWith("<<")) return false
        // <<<TEXT of PHP, <<~TEXT and <<-TEXT of Ruby.
        var j = i + 2
        if (language == SyntaxLanguage.RUBY) {
            if (at(j) != '~' && at(j) != '-') return false
            j++
        } else {
            if (at(j) != '<') return false
            j++
            while (at(j) == ' ') j++
        }
        val quoted = at(j) == '\'' || at(j) == '"'
        if (quoted) j++
        val word = j
        while (j < end && (text[j].isLetterOrDigit() || text[j] == '_')) j++
        if (j == word) return false
        heredoc = text.subSequence(word, j).toString()
        if (quoted) j++
        val from = i
        i = minOf(j, end)
        emit(from, i, theme.keywordColor)
        return true
    }

    // ---- JSX ----

    /** Whether the `<` here starts an element and not a type: its end is not far. */
    private fun isElement(): Boolean {
        var j = i + 1
        while (j < end && (isTagName(text[j]))) j++
        val closing = "</" + text.subSequence(i + 1, j) + ">"
        val limit = minOf(end, i + 20_000)
        val first = text[j.coerceAtMost(end - 1)]
        if (first != '>' && first != '/' && first > ' ') return false
        // <T extends X>(…) => …
        if (startsWith(" extends ", j)) return false
        // The end of the tag: `/>`, or `>` with a closing tag further on.
        var k = j
        var depth = 0
        while (k < limit) {
            val c = text[k]
            if (c == '{') depth++ else if (c == '}') depth--
            if (depth == 0 && (c == '"' || c == '\'')) {
                k++
                while (k < limit && text[k] != c) k++
            } else if (depth == 0 && c == '>') {
                if (text[k - 1] == '/') return true
                break
            }
            k++
        }
        while (k < limit) {
            if (text[k] == '<' && startsWith(closing, k)) return true
            k++
        }
        return false
    }

    private fun element(r: SyntaxRules) {
        nest++
        val from = i++
        while (i < end && isTagName(text[i])) i++
        emit(from, i, if (at(from + 1).isUpperCase()) theme.typeColor else theme.tagColor)
        var open = false
        while (i < end) {
            val c = text[i]
            if (c == '>') {
                emit(i, ++i, theme.tagColor)
                open = true
                break
            } else if (c == '/' && at(i + 1) == '>') {
                emit(i, i + 2, theme.tagColor)
                i += 2
                break
            } else if (c == '{' && nest < MAX_NEST) {
                hole(r, 1, '{', '}', multiline = true)
            } else if (c == '"' || c == '\'') {
                attributeValue(c)
            } else if (c == '=') {
                emit(i, ++i, theme.operatorColor)
            } else if (c.isLetter() || c == '_') {
                val name = i
                while (i < end && isTagName(text[i])) i++
                emit(name, i, theme.attributeColor)
            } else if (c == '<') {
                break
            } else if (c == '/' && (at(i + 1) == '*' || at(i + 1) == '/')) {
                codeComment(r)
            } else {
                i++
            }
        }
        while (open && i < end) {
            val c = text[i]
            if (c == '<' && at(i + 1) == '/') {
                val closing = i
                while (i < end && text[i] != '>' && text[i] != '\n') i++
                if (at(i) == '>') i++
                emit(closing, i, if (at(closing + 2).isUpperCase()) theme.typeColor else theme.tagColor)
                break
            } else if (c == '<' && (at(i + 1).isLetter() || at(i + 1) == '>') && nest < MAX_NEST) {
                element(r)
            } else if (c == '{' && nest < MAX_NEST) {
                hole(r, 1, '{', '}', multiline = true)
            } else {
                i++
            }
        }
        nest--
    }

    // ---- Shell ----

    /** Where a command goes: at the start, after `|`, `;`, `then`… */
    private var command = true
    /** The line before ended in `\`: no cut here. */
    private var continued = -1

    private fun shell() {
        command = true
        while (i < end) {
            if (i != continued) offer()
            shellStep()
        }
    }

    private fun shellStep() {
        val from = i
        val c = text[i]
        when (c) {
            '\n', '\r' -> {
                newLine()
                command = true
            }
            ' ', '\t' -> i++
            '#' -> if (i == 0 || text[i - 1] <= ' ' || text[i - 1] in ";(&|") comment(lineEnd(i)) else i++
            '\\' -> {
                i++
                if (at(i) == '\r' && at(i + 1) == '\n') i++
                if (at(i) == '\n' || at(i) == '\r') continued = i + 1
                if (i < end) i++
            }
            '"' -> {
                shellString()
                command = false
            }
            '\'' -> {
                i++
                while (i < end && text[i] != '\'') i++
                if (i < end) i++
                emit(from, i, theme.stringColor)
                command = false
            }
            '`' -> {
                emit(i, ++i, theme.operatorColor)
                command = !command
            }
            '$' -> {
                shellDollar()
                command = false
            }
            ';', '|', '&', '(', ')' -> {
                while (at(i) == c) i++
                emit(from, i, theme.operatorColor)
                command = true
            }
            '{', '}' -> {
                i++
                command = true
            }
            '<', '>' -> shellRedirect()
            else -> shellWord()
        }
        if (i == from) i++
    }

    private fun shellRedirect() {
        val from = i
        val c = text[i]
        while (at(i) == c) i++
        if (c == '<' && i - from == 2) {
            var j = i
            if (at(j) == '-') j++
            while (at(j) == ' ') j++
            val quoted = at(j) == '\'' || at(j) == '"' || at(j) == '\\'
            if (quoted) j++
            val word = j
            while (j < end && (text[j].isLetterOrDigit() || text[j] == '_')) j++
            if (j > word && !text[word].isDigit()) {
                heredoc = text.subSequence(word, j).toString()
                if (quoted && (at(j) == '\'' || at(j) == '"')) j++
                i = j
                emit(from, i, theme.keywordColor)
                return
            }
        }
        if (at(i) == '&') i++
        emit(from, i, theme.operatorColor)
    }

    private fun shellString() {
        var piece = i++
        nest++
        while (i < end && text[i] != '"') {
            val c = text[i]
            if (c == '\\') {
                i = minOf(i + 2, end)
            } else if (c == '$' && nest < MAX_NEST && (at(i + 1).isLetterOrDigit() || at(i + 1) in "_{(?#@*!$-")) {
                emit(piece, i, theme.stringColor)
                shellDollar()
                piece = i
            } else {
                i++
            }
        }
        nest--
        if (i < end) i++
        emit(piece, i, theme.stringColor)
    }

    private fun shellDollar() {
        val from = i++
        val next = at(i)
        when {
            next == '(' && at(i + 1) == '(' -> {
                i += 2
                emit(from, i, theme.operatorColor)
                nest++
                var depth = 0
                while (i < end && !(depth == 0 && text[i] == ')' )) {
                    val c = text[i]
                    if (c == '(') depth++ else if (c == ')') depth--
                    if (c == '$' && nest < MAX_NEST) {
                        shellDollar()
                    } else if (c.isLetterOrDigit() || c == '_') {
                        val word = i
                        while (i < end && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                        emit(word, i, if (c.isDigit()) theme.numberColor else theme.tagColor)
                    } else {
                        if (c in OPERATORS) emit(i, i + 1, theme.operatorColor)
                        i++
                    }
                }
                nest--
                val close = i
                if (at(i) == ')') i++
                if (at(i) == ')') i++
                emit(close, i, theme.operatorColor)
            }
            next == '(' -> {
                i++
                emit(from, i, theme.operatorColor)
                val outer = command
                command = true
                nest++
                var depth = 0
                while (i < end && !(depth == 0 && text[i] == ')')) {
                    // One at a time: shellStep reads a run of them.
                    if (text[i] == ')' || text[i] == '(') {
                        if (text[i] == '(') depth++ else depth--
                        emit(i, ++i, theme.operatorColor)
                        command = true
                    } else if (nest < MAX_NEST) {
                        shellStep()
                    } else {
                        i++
                    }
                }
                nest--
                command = outer
                if (at(i) == ')') emit(i, ++i, theme.operatorColor)
            }
            next == '{' -> {
                var depth = 0
                while (i < end && text[i] != '\n') {
                    val c = text[i++]
                    if (c == '{') depth++ else if (c == '}' && --depth == 0) break
                }
                emit(from, i, theme.tagColor)
            }
            next == '\'' -> {
                i++
                while (i < end && text[i] != '\'') i += if (text[i] == '\\') 2 else 1
                i = minOf(i + 1, end)
                emit(from, i, theme.stringColor)
            }
            next.isLetter() || next == '_' -> {
                while (i < end && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                emit(from, i, theme.tagColor)
            }
            next.isDigit() || next in "?#@*!$-" -> {
                i++
                emit(from, i, theme.tagColor)
            }
        }
    }

    private fun shellWord() {
        val from = i
        var named = true
        var digits = true
        while (i < end) {
            val c = text[i]
            if (c <= ' ' || c in "\"'`$;|&()<>\\{}") break
            if (c == '=' && i > from && (named || text[from] == '-')) break
            if (c == '[' && i > from && named) {
                // name[index]=value
                val close = indexOf("]", i, lineEnd(i))
                if (close > 0 && at(close + 1) == '=') {
                    i = close + 1
                    break
                }
            }
            if (!(c.isLetterOrDigit() || c == '_') && !(c == '+' && at(i + 1) == '=')) named = false
            if (!c.isDigit()) digits = false
            i++
        }
        if (i == from) {
            i++
            return
        }
        if (at(i) == '=' && text[from] != '-') {
            emit(from, i, theme.tagColor)
            emit(i, ++i, theme.operatorColor)
            if (at(i) == '(') shellArray()
            else command = command && (at(i) <= ' ')
            return
        }
        val rules = SyntaxRules.of(SyntaxLanguage.SHELL)
        val word = rules.words.find(text, from, i)
        when {
            digits -> emit(from, i, theme.numberColor)
            text[from] == '-' && i - from > 1 -> {
                emit(from, i, theme.attributeColor)
                if (at(i) == '=') i++
            }
            word != 0 && (command || (i - from == 2 && startsWith("in", from))) -> {
                emit(from, i, theme.keywordColor)
                command = SHELL_BEFORE_COMMAND.contains(" " + text.subSequence(from, i) + " ")
                return
            }
            !command -> Unit
            // A choice of `case`.
            at(i) == ')' -> emit(from, i, theme.stringColor)
            named || text[from].isLetterOrDigit() || text[from] == '.' || text[from] == '/' || text[from] == '_' ->
                emit(from, i, theme.functionColor)
            else -> emit(from, i, theme.operatorColor)
        }
        command = text[from] == '!' && i - from == 1
    }

    /** `name=( … )`: values over any number of lines. */
    private fun shellArray() {
        emit(i, ++i, theme.operatorColor)
        nest++
        while (i < end && text[i] != ')' && nest < MAX_NEST) {
            command = false
            shellStep()
        }
        nest--
        if (at(i) == ')') emit(i, ++i, theme.operatorColor)
        command = true
    }

    private companion object {
        const val NOTHING = '\u0000'
        const val WORD = 'a'
        const val EXPRESSION = 'k'
        const val OPERATORS = "+-*/%=<>!&|^~?:;,"
        const val MAX_NEST = 60
        const val SHELL_BEFORE_COMMAND = " if then else elif do while until time "
    }
}
