/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import me.zhanghai.android.files.viewer.text.FastSyntaxScanner.SyntaxToken

/**
 * The formats where a line says what it is by how it starts: YAML, TOML, properties, Markdown,
 * batch files, patches, tables, assembly, LaTeX and Lisp. One pass, as [SyntaxLexer].
 */
internal class SyntaxLineLexer private constructor(
    private val language: SyntaxLanguage,
    private val text: CharSequence,
    private val theme: EditorTheme,
    private val sink: MutableList<SyntaxToken>?,
    private val starts: SyntaxLexer.Starts?,
    private var i: Int
) {
    private val n = text.length

    private fun run(line: (Int) -> Unit) {
        while (i < n) {
            starts?.offer(i, null)
            val before = i
            line(lineEnd(i))
            // Whatever is left of the line, and its end.
            i = lineEnd(maxOf(i, before))
            if (i < n) i += if (text[i] == '\r' && at(i + 1) == '\n') 2 else 1
        }
    }

    private fun emit(from: Int, to: Int, color: Int, italic: Boolean = false) {
        if (sink != null && to > from) sink.add(SyntaxToken(from, to, color, italic))
    }

    /** From [i] to [to], and there it stays. */
    private fun take(to: Int, color: Int, italic: Boolean = false) {
        emit(i, to, color, italic)
        i = to
    }

    private fun at(offset: Int): Char = if (offset in 0 until n) text[offset] else '\u0000'

    private fun startsWith(prefix: String, offset: Int = i): Boolean {
        if (offset + prefix.length > n) return false
        for (j in prefix.indices) if (text[offset + j] != prefix[j]) return false
        return true
    }

    private fun lineEnd(from: Int): Int {
        var j = from
        while (j < n && text[j] != '\n' && text[j] != '\r') j++
        return j
    }

    private fun indexOf(word: String, from: Int, to: Int): Int {
        val first = word[0]
        for (j in from..to - word.length) if (text[j] == first && startsWith(word, j)) return j
        return -1
    }

    private fun indexOf(c: Char, from: Int, to: Int): Int {
        for (j in from until to) if (text[j] == c) return j
        return -1
    }

    private fun skipSpaces(to: Int) {
        while (i < to && (text[i] == ' ' || text[i] == '\t')) i++
    }

    private fun isSpace(c: Char): Boolean = c == ' ' || c == '\t'

    private fun isWord(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

    /**
     * A string that starts here, up to its [quote]; it may take [reach] more characters over the
     * next lines. If its end is not there it is left at the end of this line.
     */
    private fun quoted(quote: Char, to: Int, escapes: Boolean, reach: Int = 0, color: Int = theme.stringColor) {
        var j = i + 1
        val limit = if (reach == 0) to else minOf(n, i + reach)
        while (j < limit) {
            val c = text[j]
            if (c == '\\' && escapes) {
                j += 2
                continue
            }
            if (c == quote) {
                if (at(j + 1) == quote && !escapes) {
                    j += 2
                    continue
                }
                take(j + 1, color)
                return
            }
            j++
        }
        take(to, color)
    }

    /** A number, `true`, `null`… from [from] to [to]: what a plain value of a data file can be. */
    private fun isLiteral(from: Int, to: Int): Boolean {
        val length = to - from
        if (length == 0) return false
        val c = text[from]
        if (c.isDigit() || ((c == '-' || c == '+' || c == '.') && length > 1 && (text[from + 1].isDigit() || text[from + 1] == '.'))) {
            for (j in from + 1 until to) if (!(text[j].isLetterOrDigit() || text[j] in "._+-:%")) return false
            return true
        }
        if (length > 5 || !(c.isLetter() || c == '~')) return false
        return LITERALS.find(text, from, to) != 0
    }

    // ---- YAML ----

    private fun yaml(to: Int) {
        val lineStart = i
        skipSpaces(to)
        if (i == lineStart && to - i >= 3 && (startsWith("---") || startsWith("...")) && (i + 3 == to || isSpace(at(i + 3)))) {
            take(i + 3, theme.annotationColor)
            skipSpaces(to)
        } else if (i == lineStart && at(i) == '%') {
            take(to, theme.annotationColor)
            return
        }
        while (at(i) == '-' && (i + 1 == to || isSpace(at(i + 1)))) {
            take(i + 1, theme.operatorColor)
            skipSpaces(to)
        }
        var end = to
        // The column a block of text has to be past.
        val column = i - lineStart
        if (at(i) == '?' && isSpace(at(i + 1))) take(i + 1, theme.operatorColor)
        var flow = false
        while (i < end) {
            skipSpaces(end)
            if (i >= end) return
            val c = text[i]
            when {
                c == '#' && (i == lineStart || isSpace(text[i - 1])) -> take(end, theme.commentColor, italic = true)
                c == '"' || c == '\'' -> {
                    val from = i
                    val close = yamlStringEnd(c, end)
                    if (yamlKeyEnds(close)) {
                        take(close, theme.tagColor)
                    } else {
                        take(close, theme.stringColor)
                    }
                    if (i == from) i++
                    // It may have ended some lines below.
                    if (i > end) end = lineEnd(i)
                }
                c == '{' || c == '}' || c == '[' || c == ']' -> {
                    flow = true
                    i++
                }
                c == ',' || (c == ':' && (i + 1 >= end || isSpace(text[i + 1]) || text[i + 1] in "\"'[{")) ->
                    take(i + 1, theme.operatorColor)
                (c == '&' || c == '*' || c == '!') && i + 1 < end && !isSpace(text[i + 1]) -> {
                    var j = i + 1
                    while (j < end && !isSpace(text[j]) && text[j] !in ",]}") j++
                    take(j, theme.annotationColor)
                }
                (c == '|' || c == '>') && isBlockMark(end) -> {
                    take(minOf(i + 1, end), theme.operatorColor)
                    val comment = indexOf('#', i, end)
                    if (comment >= 0) {
                        i = comment
                        take(end, theme.commentColor, italic = true)
                    }
                    yamlBlock(end, column)
                    return
                }
                else -> {
                    val from = i
                    while (i < end) {
                        val ch = text[i]
                        if (ch == ':' && (i + 1 >= end || isSpace(text[i + 1]))) break
                        if (ch == '#' && isSpace(text[i - 1])) break
                        if (flow && ch in ",]}{[") break
                        i++
                    }
                    var last = i
                    while (last > from && isSpace(text[last - 1])) last--
                    emit(from, last, when {
                        at(i) == ':' && i < end -> theme.tagColor
                        isLiteral(from, last) -> theme.numberColor
                        else -> theme.stringColor
                    })
                    if (i == from) i++
                }
            }
        }
    }

    private fun yamlStringEnd(quote: Char, end: Int): Int {
        var j = i + 1
        val limit = minOf(n, i + 4000)
        while (j < limit) {
            val c = text[j]
            if (c == '\\' && quote == '"') {
                j += 2
            } else if (c == quote) {
                if (quote == '\'' && at(j + 1) == '\'') j += 2 else return j + 1
            } else {
                j++
            }
        }
        return end
    }

    private fun yamlKeyEnds(offset: Int): Boolean {
        var j = offset
        while (isSpace(at(j))) j++
        return at(j) == ':'
    }

    /** `|`, `>-`, `|2+`… with nothing else on the line but a comment. */
    private fun isBlockMark(end: Int): Boolean {
        var j = i + 1
        while (j < end && (text[j].isDigit() || text[j] == '+' || text[j] == '-')) j++
        while (j < end && isSpace(text[j])) j++
        return j >= end || text[j] == '#'
    }

    /** The lines under a `|` that are more indented than [column]. */
    private fun yamlBlock(end: Int, column: Int) {
        var j = end
        var last = end
        // A key at the margin of the document: its text is at one space or more.
        while (j < n) {
            j += if (text[j] == '\r' && at(j + 1) == '\n') 2 else 1
            val from = j
            while (j < n && text[j] == ' ') j++
            val stop = lineEnd(j)
            if (j < stop) {
                if (j - from <= column) break
                last = stop
            }
            j = stop
        }
        if (last > end) {
            i = end
            take(last, theme.stringColor)
        }
    }

    // ---- TOML ----

    private fun toml(to: Int) {
        skipSpaces(to)
        if (at(i) == '[' && i < to) {
            // A table, unless this is an array inside a value: those hold no lone names.
            val close = indexOf(']', i, to)
            var j = i + 1
            while (j < close && (isWord(text[j]) || text[j] in "[.-\"' ")) j++
            var after = maxOf(close, i)
            while (after < to && text[after] == ']') after++
            while (after < to && isSpace(text[after])) after++
            if (close > 0 && j >= close && (after >= to || text[after] == '#') && !isLiteral(i + 1, close) &&
                at(i + 1) != '"' && at(i + 1) != '\''
            ) {
                while (at(close + 1) == ']' && i < close) {
                    take(close + 2, theme.keywordColor)
                    return tomlTail()
                }
                take(close + 1, theme.keywordColor)
                return tomlTail()
            }
        }
        tomlTail()
    }

    private fun tomlTail() {
        var to = lineEnd(i)
        while (i < to) {
            val c = text[i]
            when {
                isSpace(c) -> i++
                c == '#' -> take(to, theme.commentColor, italic = true)
                startsWith("\"\"\"") || startsWith("'''") -> {
                    val close = indexOf(if (c == '"') "\"\"\"" else "'''", i + 3, n)
                    take(if (close < 0) n else close + 3, theme.stringColor)
                    to = lineEnd(i)
                }
                c == '"' || c == '\'' -> {
                    var j = i + 1
                    while (j < to && text[j] != c) j += if (text[j] == '\\' && c == '"') 2 else 1
                    j = minOf(j + 1, to)
                    take(j, if (isTomlKey(j, to)) theme.tagColor else theme.stringColor)
                }
                isWord(c) || c == '-' || c == '+' -> {
                    var j = i + 1
                    while (j < to && (isWord(text[j]) || text[j] == '-')) j++
                    if (isTomlKey(j, to)) {
                        take(j, theme.tagColor)
                    } else {
                        while (j < to && (isWord(text[j]) || text[j] in ".:+-")) j++
                        if (isLiteral(i, j)) emit(i, j, theme.numberColor)
                        i = j
                    }
                }
                c == '=' || c == ',' -> take(i + 1, theme.operatorColor)
                else -> i++
            }
        }
    }

    /** `name =`, `name.` and `name.other =`. */
    private fun isTomlKey(from: Int, to: Int): Boolean {
        var j = from
        while (j < to && (isWord(text[j]) || text[j] in "-. \t\"'")) j++
        return j < to && text[j] == '='
    }

    // ---- Properties, .ini, .conf ----

    private fun properties(to: Int) {
        skipSpaces(to)
        if (i >= to) return
        val c = text[i]
        if (c == '#' || c == ';' || (c == '!' && isSpace(at(i + 1)))) {
            take(to, theme.commentColor, italic = true)
            return
        }
        if (c == '[') {
            val close = indexOf(']', i, to)
            if (close > 0) {
                take(close + 1, theme.keywordColor)
                return
            }
        }
        var j = i
        var spaced = false
        while (j < to) {
            val ch = text[j]
            if (ch == '=') break
            if (ch == ':' && !spaced && !(at(j + 1) == '/' && at(j + 2) == '/')) break
            if (isSpace(ch)) spaced = true
            j += if (ch == '\\') 2 else 1
        }
        if (j < to) {
            var last = j
            while (last > i && isSpace(text[last - 1])) last--
            take(last, theme.tagColor)
            i = j
            take(j + 1, theme.operatorColor)
            propertyValue(to)
            return
        }
        // `listen 80;`, `127.0.0.1 localhost`: a name and its values.
        j = i
        while (j < to && !isSpace(text[j])) j++
        if (c.isDigit()) emit(i, j, theme.numberColor) else if (j < to && c.isLetter()) emit(i, j, theme.tagColor)
        i = j
        while (i < to) {
            skipSpaces(to)
            j = i
            while (j < to && !isSpace(text[j]) && text[j] != ';') j++
            if (at(i) == '#') j = to
            if (at(i) == '#') take(to, theme.commentColor, italic = true)
            else if (isLiteral(i, j)) take(j, theme.numberColor)
            else if (at(i) == '$') take(j, theme.typeColor)
            i = maxOf(j, i + 1)
        }
    }

    private fun propertyValue(lineTo: Int) {
        var to = lineTo
        while (true) {
            skipSpaces(to)
            var last = to
            while (last > i && isSpace(text[last - 1])) last--
            var slashes = 0
            while (last - 1 - slashes >= i && text[last - 1 - slashes] == '\\') slashes++
            if (isLiteral(i, last)) take(last, theme.numberColor) else {
                var from = i
                while (i < last) {
                    // ${name}
                    val close = if (text[i] == '$' && at(i + 1) == '{') indexOf('}', i, last) else -1
                    if (close < 0) {
                        i++
                        continue
                    }
                    emit(from, i, theme.stringColor)
                    take(close + 1, theme.typeColor)
                    from = i
                }
                emit(from, last, theme.stringColor)
            }
            // A `\` at the end goes on in the next line.
            if (slashes % 2 == 0 || to >= n) return
            i = to + if (text[to] == '\r' && at(to + 1) == '\n') 2 else 1
            to = lineEnd(i)
        }
    }

    // ---- Markdown ----

    private fun markdown(to: Int) {
        skipSpaces(to)
        if (i >= to) return
        val c = text[i]
        if ((c == '`' || c == '~') && at(i + 1) == c && at(i + 2) == c) return fence(to, c)
        if (startsWith("<!--")) {
            val close = indexOf("-->", i, n)
            take(if (close < 0) n else close + 3, theme.commentColor, italic = true)
            return inline(lineEnd(i))
        }
        while (at(i) == '>') {
            take(i + 1, theme.commentColor)
            skipSpaces(to)
        }
        if (at(i) == '#') {
            var j = i
            while (at(j) == '#') j++
            if (j - i <= 6 && (j >= to || isSpace(text[j]))) {
                take(to, theme.keywordColor)
                return
            }
        }
        var rule = 0
        var j = i
        val mark = at(i)
        if (mark in "-*_=") {
            while (j < to && (text[j] == mark || isSpace(text[j]))) if (text[j++] == mark) rule++
            if (j >= to && (rule >= 3 || (mark == '=' && rule > 0))) {
                take(to, if (mark == '=') theme.keywordColor else theme.operatorColor)
                return
            }
        }
        if (mark in "-*+" && isSpace(at(i + 1))) {
            take(i + 1, theme.operatorColor)
            skipSpaces(to)
            if (at(i) == '[' && at(i + 2) == ']') take(i + 3, theme.numberColor)
        } else if (mark.isDigit()) {
            j = i
            while (at(j).isDigit()) j++
            if ((at(j) == '.' || at(j) == ')') && isSpace(at(j + 1))) take(j + 1, theme.operatorColor)
        }
        inline(to)
    }

    private fun fence(to: Int, mark: Char) {
        var size = 0
        while (at(i + size) == mark) size++
        var nameStart = i + size
        while (nameStart < to && (isSpace(text[nameStart]) || text[nameStart] == '{')) nameStart++
        var nameEnd = nameStart
        while (nameEnd < to && (text[nameEnd].isLetterOrDigit() || text[nameEnd] in "+#-_")) nameEnd++
        val name = text.subSequence(nameStart, nameEnd).toString()
        take(to, theme.annotationColor)
        if (i >= n) return
        val from = i + if (text[i] == '\r' && at(i + 1) == '\n') 2 else 1
        // Its end, or that of the document.
        var line = from
        var close = n
        while (line < n) {
            var j = line
            while (isSpace(at(j))) j++
            var count = 0
            while (at(j + count) == mark) count++
            if (count >= size && lineEnd(j).let { e -> (j + count until e).all { isSpace(text[it]) } }) {
                close = line
                break
            }
            line = lineEnd(j)
            if (line < n) line += if (text[line] == '\r' && at(line + 1) == '\n') 2 else 1
        }
        if (sink != null && close > from) {
            val inner = languageOf(name)
            if (inner == SyntaxLanguage.PLAIN_TEXT || inner == SyntaxLanguage.MARKDOWN) {
                emit(from, close, theme.stringColor)
            } else {
                for (token in FastSyntaxScanner.scanPart(text.subSequence(from, close).toString(), inner, theme)) {
                    sink.add(token.copy(start = token.start + from, end = token.end + from))
                }
            }
        }
        i = close
        if (i < n) take(lineEnd(i), theme.annotationColor)
    }

    private fun languageOf(name: String): SyntaxLanguage {
        val lower = name.lowercase(java.util.Locale.ROOT)
        FENCE_NAMES[lower]?.let { return it }
        return SyntaxLanguage.entries.firstOrNull {
            it != SyntaxLanguage.PLAIN_TEXT && (lower in it.extensions || it.name.equals(lower, ignoreCase = true))
        } ?: SyntaxLanguage.PLAIN_TEXT
    }

    private fun inline(to: Int) {
        while (i < to) {
            val c = text[i]
            // Nearly all of a text.
            if (c == ' ' || (c in 'a'..'z' && c != 'h')) {
                i++
                continue
            }
            when (c) {
                '\\' -> i += 2
                '`' -> {
                    var size = 1
                    while (at(i + size) == '`') size++
                    val close = indexOf("`".repeat(size), i + size, to)
                    if (close < 0) i += size else take(close + size, theme.stringColor)
                }
                '*', '_', '~' -> {
                    var size = 1
                    while (at(i + size) == c) size++
                    val next = at(i + size)
                    // `snake_case` is a name, and `2 * 3` a product.
                    val starts = next > ' ' && (c == '*' || i == 0 || !isWord(text[i - 1])) && (c != '~' || size == 2)
                    val close = if (starts && size <= 3) indexOf(c.toString().repeat(size), i + size, to) else -1
                    if (close < 0 || isSpace(text[close - 1])) i += size
                    else take(close + size, theme.typeColor, italic = size == 1)
                }
                '[' -> {
                    val middle = indexOf(']', i, to)
                    val close = if (middle > 0 && at(middle + 1) == '(') indexOf(')', middle, to) else -1
                    if (close > 0) {
                        take(middle + 1, theme.functionColor)
                        take(close + 1, theme.stringColor)
                    } else if (middle > 0 && (at(middle + 1) == '[' || at(middle + 1) == ':')) {
                        take(middle + 1, theme.functionColor)
                    } else {
                        i++
                    }
                }
                '<' -> {
                    val close = indexOf('>', i, to)
                    if (close > 0 && (at(i + 1).isLetter() || at(i + 1) == '/')) take(close + 1, theme.tagColor) else i++
                }
                'h' -> if ((startsWith("http://") || startsWith("https://")) && (i == 0 || !isWord(text[i - 1]))) {
                    var j = i
                    while (j < to && text[j] > ' ' && text[j] !in ")>]") j++
                    take(j, theme.stringColor)
                } else {
                    i++
                }
                '|' -> take(i + 1, theme.operatorColor)
                else -> i++
            }
        }
        i = minOf(i, to)
    }

    // ---- Batch files ----

    private fun batch(to: Int) {
        skipSpaces(to)
        if (at(i) == '@') take(i + 1, theme.operatorColor)
        if (at(i) == ':' && i < to) {
            if (at(i + 1) == ':') take(to, theme.commentColor, italic = true) else take(to, theme.functionColor)
            return
        }
        val words = SyntaxRules.of(SyntaxLanguage.BATCH).words
        var command = true
        while (i < to) {
            val c = text[i]
            when {
                isSpace(c) -> i++
                c == '%' || (c == '!' && indexOf('!', i + 1, to) > 0) -> batchVariable(c, to)
                c == '"' -> {
                    var from = i++
                    while (i < to && text[i] != '"') {
                        if (text[i] == '%') {
                            emit(from, i, theme.stringColor)
                            batchVariable('%', to)
                            from = i
                        } else {
                            i++
                        }
                    }
                    if (i < to) i++
                    emit(from, i, theme.stringColor)
                    command = false
                }
                c in "&|()" -> {
                    take(i + 1, theme.operatorColor)
                    command = true
                }
                c in "<>=" -> take(i + 1, theme.operatorColor)
                c == '^' -> i = minOf(i + 2, to)
                c == '/' && at(i + 1).isLetter() -> {
                    var j = i + 1
                    while (j < to && (isWord(text[j]) || text[j] == ':')) j++
                    take(j, theme.attributeColor)
                }
                isWord(c) -> {
                    var j = i
                    while (j < to && (isWord(text[j]) || text[j] in ".-\\")) j++
                    val from = i
                    if (command && j - i == 3 && REM.find(text, i, j) != 0) {
                        take(to, theme.commentColor, italic = true)
                        return
                    }
                    when {
                        words.find(text, i, j) != 0 -> {
                            emit(i, j, theme.keywordColor)
                            if (j - i == 3 && SET.find(text, i, j) != 0) {
                                i = j
                                batchSet(to)
                                command = false
                                continue
                            }
                            command = DO.find(text, i, j) != 0
                        }
                        isLiteral(i, j) -> emit(i, j, theme.numberColor)
                        command -> {
                            emit(i, j, theme.functionColor)
                            command = false
                        }
                    }
                    i = maxOf(j, from + 1)
                }
                else -> i++
            }
        }
    }

    /** `set /a NAME=`. */
    private fun batchSet(to: Int) {
        skipSpaces(to)
        while (at(i) == '/' && at(i + 1).isLetter()) {
            take(minOf(i + 2, to), theme.attributeColor)
            skipSpaces(to)
        }
        val quote = at(i) == '"'
        var j = if (quote) i + 1 else i
        while (j < to && (isWord(text[j]) || text[j] in ".-")) j++
        if (at(j) == '=' && !quote) take(j, theme.tagColor)
    }

    private fun batchVariable(mark: Char, to: Int) {
        if (mark == '%') {
            var j = i + 1
            if (at(j) == '%') j++
            if (at(j) == '~' || at(j).isDigit() || at(j) == '*' || j == i + 2) {
                // %1, %~dp0, %%i, %%~nxf
                if (at(j) == '~' || at(j) == '*') j++
                while (j < to && isWord(text[j])) {
                    j++
                    if (text[j - 1].isDigit() || (j == i + 3 && at(i + 1) == '%' && at(i + 2) != '~')) break
                }
                take(minOf(maxOf(j, i + 1), to), theme.tagColor)
                return
            }
        }
        val close = indexOf(mark, i + 1, to)
        if (close < 0 || close - i > 80) i++ else take(close + 1, theme.tagColor)
    }

    // ---- Patches ----

    private var patchName = false

    private fun diff(to: Int) {
        val named = patchName
        patchName = false
        when (at(i)) {
            '+' -> take(to, if (named && startsWith("+++ ")) theme.keywordColor else theme.stringColor)
            '-' -> if (startsWith("--- ") && isBeforeNewName(to)) {
                take(to, theme.keywordColor)
                patchName = true
                // Both names are read together: no cut between them.
                i += if (at(i) == '\r' && at(i + 1) == '\n') 2 else 1
                diff(lineEnd(i))
            } else {
                take(to, theme.tagColor)
            }
            '@' -> {
                val close = if (startsWith("@@")) indexOf("@@", i + 2, to) else -1
                take(if (close < 0) to else close + 2, theme.annotationColor)
            }
            '#', '\\' -> take(to, theme.commentColor, italic = true)
            ' ', '\n', '\r', '\u0000' -> Unit
            '>' -> take(to, theme.stringColor)
            '<' -> take(to, theme.tagColor)
            else -> if (HEADERS.any { startsWith(it) }) take(to, theme.keywordColor)
        }
    }

    private fun isBeforeNewName(to: Int): Boolean =
        to < n && startsWith("+++ ", to + if (text[to] == '\r' && at(to + 1) == '\n') 2 else 1)

    // ---- Tables ----

    private fun csv(to: Int) {
        val separator = csvSeparator(to)
        var column = 0
        while (i < n) {
            val color = csvColor(column)
            if (at(i) == '"') {
                quoted('"', lineEnd(i), escapes = false, reach = 20_000, color = color)
            }
            val from = i
            while (i < n && text[i] != separator && text[i] != '\n' && text[i] != '\r') i++
            emit(from, i, color)
            if (at(i) != separator || i >= n) return
            take(i + 1, theme.operatorColor)
            column++
        }
    }

    private fun csvColor(column: Int): Int = when (column % 6) {
        0 -> theme.keywordColor
        1 -> theme.stringColor
        2 -> theme.typeColor
        3 -> theme.functionColor
        4 -> theme.numberColor
        else -> theme.tagColor
    }

    private fun csvSeparator(to: Int): Char {
        var commas = 0
        var semicolons = 0
        var bars = 0
        var inString = false
        for (j in i until to) {
            when (text[j]) {
                '"' -> inString = !inString
                '\t' -> if (!inString) return '\t'
                ',' -> if (!inString) commas++
                ';' -> if (!inString) semicolons++
                '|' -> if (!inString) bars++
            }
        }
        return if (semicolons > 0 && semicolons >= commas) ';' else if (bars > 0 && commas == 0) '|' else ','
    }

    // ---- Assembly ----

    private fun assembly(lineTo: Int) {
        var to = lineTo
        var first = true
        if (at(i) == '#') {
            // A comment of GNU as, or a directive of the C preprocessor.
            take(to, if (at(i + 1).isLetter()) theme.annotationColor else theme.commentColor)
            return
        }
        while (i < to) {
            val c = text[i]
            when {
                isSpace(c) -> i++
                c == ';' || (c == '/' && at(i + 1) == '/') || (c == '@' && (i + 1 >= to || isSpace(text[i + 1]))) ->
                    take(to, theme.commentColor, italic = true)
                c == '/' && at(i + 1) == '*' -> {
                    val close = indexOf("*/", i + 2, n)
                    take(if (close < 0) n else close + 2, theme.commentColor, italic = true)
                    to = lineEnd(i)
                }
                c == '"' || (c == '\'' && indexOf('\'', i + 1, to) > 0) -> quoted(c, to, escapes = true)
                c.isDigit() || ((c == '#' || c == '$' || c == '-') && (at(i + 1).isDigit() || (at(i + 1) == '-' && at(i + 2).isDigit()))) -> {
                    var j = i + 1
                    if (at(j) == '-') j++
                    while (j < to && (isWord(text[j]) || text[j] == '.')) j++
                    take(j, theme.numberColor)
                    first = false
                }
                isWord(c) || c == '.' || c == '%' || c == '$' -> {
                    var j = i + 1
                    while (j < to && (isWord(text[j]) || text[j] in ".$@")) j++
                    when {
                        at(j) == ':' && first -> emit(i, j, theme.functionColor)
                        c == '.' && first -> {
                            emit(i, j, theme.annotationColor)
                            first = false
                        }
                        c == '%' || isRegister(i, j) -> emit(i, j, theme.typeColor)
                        first -> {
                            emit(i, j, theme.keywordColor)
                            first = false
                        }
                    }
                    i = j
                }
                c in "+-*[]!=" -> take(i + 1, theme.operatorColor)
                else -> i++
            }
        }
    }

    /** x0…, w0…, r0…, v0…, sp, lr, pc, and those of x86. */
    private fun isRegister(from: Int, to: Int): Boolean {
        if (to - from !in 2..5) return false
        val c = text[from].lowercaseChar()
        if (c in "xwrvqdsbh") {
            var j = from + 1
            while (j < to && text[j].isDigit()) j++
            if (j == to || (j > from + 1 && (text[j] == '.' || text[j].lowercaseChar() in "dwb"))) return true
        }
        return REGISTERS.find(text, from, to) != 0
    }

    // ---- LaTeX ----

    private fun latex(to: Int) {
        while (i < to) {
            val c = text[i]
            when {
                c == '%' -> take(to, theme.commentColor, italic = true)
                c == '\\' -> {
                    var j = i + 1
                    while (j < to && (text[j].isLetter() || text[j] == '@')) j++
                    if (j == i + 1) {
                        take(minOf(j + 1, to), theme.operatorColor)
                    } else {
                        val names = startsWith("begin", i + 1) && j - i == 6 || startsWith("end", i + 1) && j - i == 4
                        if (at(j) == '*') j++
                        take(j, theme.keywordColor)
                        val close = if (names && at(i) == '{') indexOf('}', i, to) else -1
                        if (close > 0) {
                            i++
                            take(close, theme.typeColor)
                        }
                    }
                }
                c == '$' -> {
                    val double = at(i + 1) == '$'
                    var j = i + if (double) 2 else 1
                    while (j < to && text[j] != '$') j += if (text[j] == '\\') 2 else 1
                    if (j < to) take(minOf(j + if (double) 2 else 1, to), theme.numberColor) else i++
                }
                c == '&' || c == '~' || c == '^' || c == '_' -> take(i + 1, theme.operatorColor)
                c == '#' && at(i + 1).isDigit() -> take(i + 2, theme.tagColor)
                else -> i++
            }
        }
    }

    // ---- Lisp ----

    private fun lisp(lineTo: Int) {
        var to = lineTo
        val words = SyntaxRules.of(SyntaxLanguage.LISP).words
        while (i < to) {
            val c = text[i]
            when {
                c == ';' -> take(to, theme.commentColor, italic = true)
                c == '#' && at(i + 1) == '|' -> {
                    val close = indexOf("|#", i + 2, n)
                    take(if (close < 0) n else close + 2, theme.commentColor, italic = true)
                    to = lineEnd(i)
                }
                // Characters: #\" and ?\"
                (c == '#' || c == '?') && at(i + 1) == '\\' -> {
                    var j = minOf(i + 3, to)
                    while (j < to && isWord(text[j]) && text[j - 1].isLetter()) j++
                    take(j, theme.stringColor)
                }
                c == '"' -> {
                    var j = i + 1
                    while (j < n && text[j] != '"') j += if (text[j] == '\\') 2 else 1
                    take(minOf(j + 1, n), theme.stringColor)
                    to = lineEnd(i)
                }
                c == '(' || c == ')' || c == '[' || c == ']' || c <= ' ' -> i++
                c == '\'' || c == '`' || c == ',' || c == '@' -> take(i + 1, theme.operatorColor)
                else -> {
                    var j = i + 1
                    while (j < to && text[j] > ' ' && text[j] !in "()[]\"';`,") j++
                    val head = i > 0 && text[i - 1] == '('
                    val from = i
                    if (c == ':' || c == '&') take(j, theme.annotationColor)
                    else if (isLiteral(i, j)) take(j, theme.numberColor)
                    else if (words.find(text, i, j) != 0) {
                        val defines = startsWith("def", i)
                        take(j, theme.keywordColor)
                        if (defines) {
                            skipSpaces(to)
                            j = i
                            while (j < to && text[j] > ' ' && text[j] !in "()\"';") j++
                            take(j, theme.functionColor)
                        }
                    } else if (head) take(j, theme.functionColor)
                    i = maxOf(j, i, from + 1)
                }
            }
        }
    }

    companion object {
        private fun words(list: String) =
            WordTable(list.split(' ').associateWith { WordTable.CONSTANT }, ignoreCase = true)

        private val LITERALS = words("true false null yes no on off nan inf ~ none")
        private val REM = words("rem")
        private val SET = words("set")
        private val DO = words("do else")
        private val REGISTERS = words(
            "sp lr pc fp ip xzr wzr wsp cpsr al ah bl bh cl ch dl dh ax bx cx dx si di bp eax ebx ecx edx esi edi ebp esp " +
                "rax rbx rcx rdx rsi rdi rbp rsp rip cs ds es fs gs ss xmm0 xmm1 xmm2 xmm3 xmm4 xmm5 xmm6 xmm7"
        )
        private val HEADERS = listOf(
            "diff ", "index ", "Index: ", "old mode", "new mode", "new file", "deleted file", "rename ", "copy ",
            "similarity ", "dissimilarity ", "Binary files", "===", "From ", "From: ", "Date: ", "Subject: "
        )
        private val FENCE_NAMES = mapOf(
            "c++" to SyntaxLanguage.CPP, "c#" to SyntaxLanguage.CSHARP, "console" to SyntaxLanguage.SHELL,
            "golang" to SyntaxLanguage.GO, "node" to SyntaxLanguage.JAVASCRIPT, "python3" to SyntaxLanguage.PYTHON,
            "pwsh" to SyntaxLanguage.POWERSHELL, "vbnet" to SyntaxLanguage.VISUAL_BASIC,
            "dockerfile" to SyntaxLanguage.SHELL, "makefile" to SyntaxLanguage.SHELL, "bat" to SyntaxLanguage.BATCH
        )

        /** Whether [language] is one of these, already read from [from]. */
        fun scan(
            language: SyntaxLanguage, text: CharSequence, theme: EditorTheme,
            sink: MutableList<SyntaxToken>?, starts: SyntaxLexer.Starts?, from: Int
        ): Boolean {
            val lexer = SyntaxLineLexer(language, text, theme, sink, starts, from)
            when (language) {
                SyntaxLanguage.YAML -> lexer.run(lexer::yaml)
                SyntaxLanguage.TOML -> lexer.run(lexer::toml)
                SyntaxLanguage.PROPERTIES -> lexer.run(lexer::properties)
                SyntaxLanguage.MARKDOWN -> lexer.run(lexer::markdown)
                SyntaxLanguage.BATCH -> lexer.run(lexer::batch)
                SyntaxLanguage.DIFF -> lexer.run(lexer::diff)
                SyntaxLanguage.CSV -> lexer.run(lexer::csv)
                SyntaxLanguage.ASM -> lexer.run(lexer::assembly)
                SyntaxLanguage.LATEX -> lexer.run(lexer::latex)
                SyntaxLanguage.LISP -> lexer.run(lexer::lisp)
                else -> return false
            }
            return true
        }
    }
}
