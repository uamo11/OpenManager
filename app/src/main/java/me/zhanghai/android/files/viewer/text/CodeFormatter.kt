/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import java.util.Locale

/**
 * Pure-Kotlin code tools for the text editor: line/block comment toggling, formatting, and
 * minification across JSON, XML/HTML, Smali, and C/brace-style languages.
 */
object CodeFormatter {

    private val BRACE_LANGUAGES = setOf(
        SyntaxLanguage.CSS,
        SyntaxLanguage.JAVASCRIPT,
        SyntaxLanguage.TYPESCRIPT,
        SyntaxLanguage.JAVA,
        SyntaxLanguage.KOTLIN,
        SyntaxLanguage.C,
        SyntaxLanguage.CPP,
        SyntaxLanguage.CSHARP,
        SyntaxLanguage.RUST,
        SyntaxLanguage.GO,
        SyntaxLanguage.PHP,
        SyntaxLanguage.GRADLE,
        SyntaxLanguage.DART,
        SyntaxLanguage.SWIFT,
        SyntaxLanguage.ZIG
    )

    private val HTML_VOID_TAGS = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input",
        "link", "meta", "param", "source", "track", "wbr"
    )

    private val HTML_RAW_BLOCK_TAGS = setOf("script", "style", "pre", "textarea")

    /**
     * Toggles comments for [lines] in [language]. Returns `null` when [language] has no comment
     * syntax (e.g. JSON, CSV, Markdown).
     */
    fun toggleComment(lines: List<String>, language: SyntaxLanguage): List<String>? {
        val linePrefix = when {
            language.commentLine != null -> language.commentLine
            language == SyntaxLanguage.PLAIN_TEXT -> "#"
            else -> null
        }
        if (linePrefix != null) {
            if (lines.all { it.isBlank() }) return lines
            val nonBlank = lines.filter { it.isNotBlank() }
            val allCommented = nonBlank.all { it.trimStart().startsWith(linePrefix) }
            if (allCommented) {
                return lines.map { line ->
                    if (line.isBlank()) {
                        line
                    } else {
                        val firstNonWs = line.indexOfFirst { !it.isWhitespace() }
                        val after = firstNonWs + linePrefix.length
                        val removeLen = if (after < line.length && line[after] == ' ') {
                            linePrefix.length + 1
                        } else {
                            linePrefix.length
                        }
                        line.removeRange(firstNonWs, firstNonWs + removeLen)
                    }
                }
            }
            val minIndent = nonBlank.minOf { line -> line.indexOfFirst { !it.isWhitespace() } }
            return lines.map { line ->
                if (line.isBlank()) {
                    line
                } else {
                    line.substring(0, minIndent) + linePrefix + " " + line.substring(minIndent)
                }
            }
        }

        val blockStart = language.commentBlockStart
        val blockEnd = language.commentBlockEnd
        if (blockStart != null && blockEnd != null) {
            if (lines.all { it.isBlank() }) return lines
            val nonBlank = lines.filter { it.isNotBlank() }
            val allCommented = nonBlank.all {
                val t = it.trim()
                t.startsWith(blockStart) && t.endsWith(blockEnd) && t.length >= blockStart.length + blockEnd.length
            }
            if (allCommented) {
                return lines.map { line ->
                    if (line.isBlank()) {
                        line
                    } else {
                        val firstNonWs = line.indexOfFirst { !it.isWhitespace() }
                        val lastNonWs = line.indexOfLast { !it.isWhitespace() }
                        val indent = line.substring(0, firstNonWs)
                        var inner = line.substring(firstNonWs + blockStart.length, lastNonWs + 1 - blockEnd.length)
                        if (inner.startsWith(" ")) inner = inner.substring(1)
                        if (inner.endsWith(" ")) inner = inner.substring(0, inner.length - 1)
                        indent + inner
                    }
                }
            }
            return lines.map { line ->
                if (line.isBlank()) {
                    line
                } else {
                    val firstNonWs = line.indexOfFirst { !it.isWhitespace() }
                    val lastNonWs = line.indexOfLast { !it.isWhitespace() }
                    val indent = line.substring(0, firstNonWs)
                    val inner = line.substring(firstNonWs, lastNonWs + 1)
                    "$indent$blockStart $inner $blockEnd"
                }
            }
        }
        return null
    }

    fun supportsFormat(language: SyntaxLanguage): Boolean =
        language == SyntaxLanguage.JSON ||
            language == SyntaxLanguage.XML ||
            language == SyntaxLanguage.HTML ||
            language == SyntaxLanguage.SMALI ||
            language in BRACE_LANGUAGES

    fun supportsMinify(language: SyntaxLanguage): Boolean =
        language == SyntaxLanguage.JSON ||
            language == SyntaxLanguage.XML ||
            language == SyntaxLanguage.HTML ||
            language in BRACE_LANGUAGES

    fun format(source: String, language: SyntaxLanguage, indentSize: Int = 4): Result<String> {
        if (source.isBlank()) return Result.success(source)
        return when {
            language == SyntaxLanguage.JSON -> formatJson(source, indentSize)
            language == SyntaxLanguage.XML || language == SyntaxLanguage.HTML ->
                formatMarkup(source, indentSize, isHtml = language == SyntaxLanguage.HTML)
            language == SyntaxLanguage.SMALI -> Result.success(formatSmali(source, indentSize))
            language in BRACE_LANGUAGES -> Result.success(formatBraceCode(source, indentSize))
            else -> Result.failure(UnsupportedOperationException("Unsupported language: $language"))
        }
    }

    fun minify(source: String, language: SyntaxLanguage): Result<String> {
        if (source.isBlank()) return Result.success(source)
        return when {
            language == SyntaxLanguage.JSON -> minifyJson(source)
            language == SyntaxLanguage.XML || language == SyntaxLanguage.HTML ->
                Result.success(minifyMarkup(source))
            language in BRACE_LANGUAGES -> Result.success(minifyBraceCode(source))
            else -> Result.failure(UnsupportedOperationException("Unsupported language: $language"))
        }
    }

    private fun formatJson(source: String, indentSize: Int): Result<String> {
        val len = source.length
        val out = StringBuilder(len + len / 4)
        val stack = ArrayList<Char>(32)
        val indentUnit = " ".repeat(indentSize)
        var i = 0
        var hasRootToken = false

        fun appendIndent(level: Int) {
            for (k in 0 until level) out.append(indentUnit)
        }

        fun peekNonWs(from: Int): Int {
            var p = from
            while (p < len && source[p].isWhitespace()) p++
            return p
        }

        while (i < len) {
            val c = source[i]
            if (c.isWhitespace()) {
                i++
                continue
            }
            if (c == '"') {
                hasRootToken = true
                val start = i++
                var escaped = false
                var closed = false
                while (i < len) {
                    val ch = source[i++]
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == '"') {
                        closed = true
                        break
                    }
                }
                if (!closed) return Result.failure(IllegalArgumentException("Unterminated JSON string"))
                out.append(source, start, i)
                continue
            }
            when (c) {
                '{', '[' -> {
                    hasRootToken = true
                    val expectedClose = if (c == '{') '}' else ']'
                    val next = peekNonWs(i + 1)
                    if (next < len && source[next] == expectedClose) {
                        out.append(c).append(expectedClose)
                        i = next + 1
                    } else {
                        stack.add(c)
                        out.append(c).append('\n')
                        appendIndent(stack.size)
                        i++
                    }
                }
                '}', ']' -> {
                    val expectedOpen = if (c == '}') '{' else '['
                    if (stack.isEmpty() || stack.last() != expectedOpen) {
                        return Result.failure(IllegalArgumentException("Mismatched JSON bracket '$c'"))
                    }
                    stack.removeAt(stack.size - 1)
                    out.append('\n')
                    appendIndent(stack.size)
                    out.append(c)
                    i++
                }
                ',' -> {
                    out.append(",\n")
                    appendIndent(stack.size)
                    i++
                }
                ':' -> {
                    out.append(": ")
                    i++
                }
                else -> {
                    // Validate JSON literals/numbers outside strings (reject stray syntax).
                    if (c in '0'..'9' || c == '-' || c == 't' || c == 'f' || c == 'n' || c == '.' ||
                        c == '+' || c == 'e' || c == 'E' || c.isLetter()
                    ) {
                        hasRootToken = true
                        val start = i
                        while (i < len && !source[i].isWhitespace() && source[i] !in "{}[],:") i++
                        val tok = source.substring(start, i)
                        val validLiteral = tok == "true" || tok == "false" || tok == "null" ||
                            tok.toDoubleOrNull() != null
                        if (!validLiteral) {
                            return Result.failure(IllegalArgumentException("Invalid JSON token: $tok"))
                        }
                        out.append(tok)
                    } else {
                        return Result.failure(IllegalArgumentException("Unexpected JSON char: $c"))
                    }
                }
            }
        }
        if (!hasRootToken || stack.isNotEmpty()) {
            return Result.failure(IllegalArgumentException("Incomplete JSON"))
        }
        return Result.success(out.toString())
    }

    private fun minifyJson(source: String): Result<String> {
        val len = source.length
        val out = StringBuilder(len)
        val stack = ArrayList<Char>(32)
        var i = 0
        var hasRootToken = false
        while (i < len) {
            val c = source[i]
            if (c.isWhitespace()) {
                i++
                continue
            }
            if (c == '"') {
                hasRootToken = true
                val start = i++
                var escaped = false
                var closed = false
                while (i < len) {
                    val ch = source[i++]
                    if (escaped) escaped = false
                    else if (ch == '\\') escaped = true
                    else if (ch == '"') { closed = true; break }
                }
                if (!closed) return Result.failure(IllegalArgumentException("Unterminated JSON string"))
                out.append(source, start, i)
                continue
            }
            when (c) {
                '{', '[' -> {
                    hasRootToken = true
                    stack.add(c)
                    out.append(c)
                    i++
                }
                '}', ']' -> {
                    val expectedOpen = if (c == '}') '{' else '['
                    if (stack.isEmpty() || stack.last() != expectedOpen) {
                        return Result.failure(IllegalArgumentException("Mismatched JSON bracket '$c'"))
                    }
                    stack.removeAt(stack.size - 1)
                    out.append(c)
                    i++
                }
                ',', ':' -> {
                    out.append(c)
                    i++
                }
                else -> {
                    hasRootToken = true
                    val start = i
                    while (i < len && !source[i].isWhitespace() && source[i] !in "{}[],:") i++
                    val tok = source.substring(start, i)
                    val validLiteral = tok == "true" || tok == "false" || tok == "null" ||
                        tok.toDoubleOrNull() != null
                    if (!validLiteral) {
                        return Result.failure(IllegalArgumentException("Invalid JSON token: $tok"))
                    }
                    out.append(tok)
                }
            }
        }
        if (!hasRootToken || stack.isNotEmpty()) {
            return Result.failure(IllegalArgumentException("Incomplete JSON"))
        }
        return Result.success(out.toString())
    }

    private sealed interface MarkupTok {
        data class OpenTag(val raw: String, val name: String, val selfClosing: Boolean) : MarkupTok
        data class CloseTag(val raw: String, val name: String) : MarkupTok
        data class Special(val raw: String) : MarkupTok
        data class Text(val raw: String) : MarkupTok
    }

    private fun tokenizeMarkup(source: String): List<MarkupTok> {
        val tokens = ArrayList<MarkupTok>()
        val len = source.length
        var i = 0
        while (i < len) {
            if (source[i] != '<') {
                val next = source.indexOf('<', i).let { if (it < 0) len else it }
                tokens.add(MarkupTok.Text(source.substring(i, next)))
                i = next
                continue
            }
            when {
                source.startsWith("<!--", i) -> {
                    val end = source.indexOf("-->", i + 4).let { if (it < 0) len else it + 3 }
                    tokens.add(MarkupTok.Special(source.substring(i, end)))
                    i = end
                }
                source.startsWith("<![CDATA[", i) -> {
                    val end = source.indexOf("]]>", i + 9).let { if (it < 0) len else it + 3 }
                    tokens.add(MarkupTok.Special(source.substring(i, end)))
                    i = end
                }
                source.startsWith("<?", i) -> {
                    val end = source.indexOf("?>", i + 2).let { if (it < 0) len else it + 2 }
                    tokens.add(MarkupTok.Special(source.substring(i, end)))
                    i = end
                }
                source.startsWith("<!", i) -> {
                    val end = findTagEnd(source, i)
                    tokens.add(MarkupTok.Special(source.substring(i, end)))
                    i = end
                }
                source.startsWith("</", i) -> {
                    val end = findTagEnd(source, i)
                    val raw = source.substring(i, end)
                    val name = raw.drop(2).dropLast(1).trim().lowercase(Locale.ROOT)
                    tokens.add(MarkupTok.CloseTag(raw, name))
                    i = end
                }
                else -> {
                    val end = findTagEnd(source, i)
                    val raw = source.substring(i, end)
                    val inner = raw.drop(1).dropLast(if (raw.endsWith(">")) 1 else 0).trim()
                    val selfClosing = inner.endsWith("/")
                    val nameEnd = inner.indexOfFirst { it.isWhitespace() || it == '/' }
                        .let { if (it < 0) inner.length else it }
                    val name = inner.substring(0, nameEnd).lowercase(Locale.ROOT)
                    tokens.add(MarkupTok.OpenTag(raw, name, selfClosing))
                    if (name in HTML_RAW_BLOCK_TAGS && !selfClosing) {
                        val closePattern = Regex("</$name\\s*>", RegexOption.IGNORE_CASE)
                        val match = closePattern.find(source, end)
                        if (match != null) {
                            if (match.range.first > end) {
                                tokens.add(MarkupTok.Special(source.substring(end, match.range.first)))
                            }
                            tokens.add(MarkupTok.CloseTag(match.value, name))
                            i = match.range.last + 1
                            continue
                        }
                    }
                    i = end
                }
            }
        }
        return tokens
    }

    private fun findTagEnd(source: String, start: Int): Int {
        var i = start + 1
        var quote = '\u0000'
        while (i < source.length) {
            val c = source[i++]
            if (quote != '\u0000') {
                if (c == quote) quote = '\u0000'
            } else {
                if (c == '"' || c == '\'') quote = c
                else if (c == '>') return i
            }
        }
        return source.length
    }

    private fun formatMarkup(source: String, indentSize: Int, isHtml: Boolean): Result<String> {
        val tokens = tokenizeMarkup(source)
        val out = StringBuilder(source.length + source.length / 4)
        val indentUnit = " ".repeat(indentSize)
        var depth = 0
        var idx = 0

        fun appendLine(level: Int, text: String) {
            if (out.isNotEmpty() && !out.endsWith('\n')) out.append('\n')
            for (k in 0 until level.coerceAtLeast(0)) out.append(indentUnit)
            out.append(text)
        }

        while (idx < tokens.size) {
            val tok = tokens[idx]
            when (tok) {
                is MarkupTok.OpenTag -> {
                    val isVoid = tok.selfClosing || (isHtml && tok.name in HTML_VOID_TAGS)
                    val next = tokens.getOrNull(idx + 1)
                    val after = tokens.getOrNull(idx + 2)
                    if (!isVoid && tok.name in HTML_RAW_BLOCK_TAGS &&
                        next is MarkupTok.Special && after is MarkupTok.CloseTag && after.name == tok.name
                    ) {
                        appendLine(depth, tok.raw + next.raw + after.raw)
                        idx += 3
                        continue
                    }
                    if (!isVoid && next is MarkupTok.Text && after is MarkupTok.CloseTag && after.name == tok.name) {
                        val trimmed = next.raw.trim()
                        if ('\n' !in trimmed && '\r' !in trimmed && trimmed.length <= 80) {
                            appendLine(depth, tok.raw + trimmed + after.raw)
                            idx += 3
                            continue
                        }
                    }
                    if (!isVoid && after == null && next is MarkupTok.CloseTag && next.name == tok.name) {
                        appendLine(depth, tok.raw + next.raw)
                        idx += 2
                        continue
                    }
                    if (!isVoid && next is MarkupTok.CloseTag && next.name == tok.name) {
                        appendLine(depth, tok.raw + next.raw)
                        idx += 2
                        continue
                    }
                    appendLine(depth, tok.raw)
                    if (!isVoid) depth++
                }
                is MarkupTok.CloseTag -> {
                    depth = (depth - 1).coerceAtLeast(0)
                    appendLine(depth, tok.raw)
                }
                is MarkupTok.Special -> {
                    appendLine(depth, tok.raw)
                }
                is MarkupTok.Text -> {
                    val trimmed = tok.raw.trim()
                    if (trimmed.isNotEmpty()) {
                        appendLine(depth, trimmed.replace(Regex("[ \t]*\r?\n[ \t]*"), " "))
                    }
                }
            }
            idx++
        }
        return Result.success(out.toString())
    }

    private fun minifyMarkup(source: String): String {
        val tokens = tokenizeMarkup(source)
        val out = StringBuilder(source.length)
        var inRawTag = false
        for (tok in tokens) {
            when (tok) {
                is MarkupTok.OpenTag -> {
                    out.append(tok.raw)
                    if (!tok.selfClosing && tok.name in HTML_RAW_BLOCK_TAGS) inRawTag = true
                }
                is MarkupTok.CloseTag -> {
                    if (tok.name in HTML_RAW_BLOCK_TAGS) inRawTag = false
                    out.append(tok.raw)
                }
                is MarkupTok.Special -> {
                    if (inRawTag) {
                        out.append(tok.raw)
                    } else if (!tok.raw.startsWith("<!--") || tok.raw.startsWith("<!--[if")) {
                        out.append(tok.raw)
                    }
                }
                is MarkupTok.Text -> {
                    if (inRawTag) {
                        out.append(tok.raw)
                    } else {
                        val trimmed = tok.raw.trim()
                        if (trimmed.isNotEmpty()) {
                            out.append(trimmed.replace(Regex("\\s+"), " "))
                        }
                    }
                }
            }
        }
        return out.toString()
    }

    private fun formatBraceCode(source: String, indentSize: Int): String {
        val len = source.length
        val out = StringBuilder(len + len / 4)
        val indentUnit = " ".repeat(indentSize)
        var indent = 0
        var parenDepth = 0
        var i = 0
        var atLineStart = true

        fun writeIndent() {
            if (atLineStart) {
                for (k in 0 until indent.coerceAtLeast(0)) out.append(indentUnit)
                atLineStart = false
            }
        }

        fun trimLineTrailingSpaces() {
            while (out.isNotEmpty() && (out.last() == ' ' || out.last() == '\t')) {
                out.setLength(out.length - 1)
            }
        }

        fun newline() {
            trimLineTrailingSpaces()
            if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
            atLineStart = true
        }

        fun peekNonWsChar(from: Int): Char? {
            var p = from
            while (p < len && source[p].isWhitespace()) p++
            return if (p < len) source[p] else null
        }

        while (i < len) {
            val c = source[i]
            if (c == '\r') {
                i++
                continue
            }
            if (c == '\n') {
                if (!atLineStart) newline()
                i++
                continue
            }
            if (c == ' ' || c == '\t') {
                if (!atLineStart && out.isNotEmpty() && out.last() != ' ' && out.last() != '\n') {
                    out.append(' ')
                }
                i++
                continue
            }
            if (c == '"' || c == '\'' || c == '`') {
                writeIndent()
                val quote = c
                val start = i++
                var escaped = false
                while (i < len) {
                    val ch = source[i++]
                    if (escaped) escaped = false
                    else if (ch == '\\') escaped = true
                    else if (ch == quote) break
                }
                out.append(source, start, i)
                continue
            }
            if (c == '/' && i + 1 < len && source[i + 1] == '/') {
                writeIndent()
                val end = source.indexOf('\n', i + 2).let { if (it < 0) len else it }
                out.append(source.substring(i, end).trimEnd())
                newline()
                i = end
                continue
            }
            if (c == '/' && i + 1 < len && source[i + 1] == '*') {
                writeIndent()
                val end = source.indexOf("*/", i + 2).let { if (it < 0) len else it + 2 }
                out.append(source, i, end)
                if (end < len && source[end] == '\n') newline()
                i = end
                continue
            }
            when (c) {
                '(' -> {
                    writeIndent()
                    parenDepth++
                    out.append('(')
                    i++
                }
                ')' -> {
                    writeIndent()
                    parenDepth = (parenDepth - 1).coerceAtLeast(0)
                    trimLineTrailingSpaces()
                    out.append(')')
                    i++
                }
                '{' -> {
                    if (!atLineStart) {
                        trimLineTrailingSpaces()
                        val prev = out.lastOrNull()
                        if (prev != null && prev != '(' && prev != '[' && prev != '\n') out.append(' ')
                    } else {
                        writeIndent()
                    }
                    if (peekNonWsChar(i + 1) == '}') {
                        out.append("{}")
                        var p = i + 1
                        while (p < len && source[p] != '}') p++
                        i = p + 1
                    } else {
                        out.append('{')
                        indent++
                        newline()
                        i++
                    }
                }
                '}' -> {
                    indent = (indent - 1).coerceAtLeast(0)
                    if (!atLineStart) newline()
                    writeIndent()
                    out.append('}')
                    val next = peekNonWsChar(i + 1)
                    if (next != null && next != ';' && next != ',' && next != ')' && next != '}') {
                        val rest = source.drop(i + 1).trimStart()
                        val keepSameLine = rest.startsWith("else") || rest.startsWith("catch") ||
                            rest.startsWith("finally") || rest.startsWith("while")
                        if (keepSameLine) {
                            out.append(' ')
                        } else {
                            newline()
                        }
                    }
                    i++
                }
                ';' -> {
                    writeIndent()
                    trimLineTrailingSpaces()
                    out.append(';')
                    val next = peekNonWsChar(i + 1)
                    if (parenDepth == 0 && next != null && next != '/' ) {
                        newline()
                    } else if (parenDepth > 0 && next != ')') {
                        out.append(' ')
                    }
                    i++
                }
                ',' -> {
                    writeIndent()
                    trimLineTrailingSpaces()
                    out.append(',')
                    if (peekNonWsChar(i + 1) !in setOf(')', ']', '}')) out.append(' ')
                    i++
                }
                else -> {
                    writeIndent()
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString().trimEnd()
    }

    private fun minifyBraceCode(source: String): String {
        val len = source.length
        val out = StringBuilder(len)
        var i = 0
        var pendingSpace = false

        fun needsWordSeparator(a: Char, b: Char): Boolean {
            fun isIdent(ch: Char) = ch.isLetterOrDigit() || ch == '_' || ch == '$' || ch == '#' || ch == '@' || ch == '-' || ch == '%'
            return isIdent(a) && isIdent(b)
        }

        while (i < len) {
            val c = source[i]
            if (c.isWhitespace()) {
                pendingSpace = true
                i++
                continue
            }
            if (c == '"' || c == '\'' || c == '`') {
                if (pendingSpace && out.isNotEmpty() && needsWordSeparator(out.last(), c)) out.append(' ')
                pendingSpace = false
                val quote = c
                val start = i++
                var escaped = false
                while (i < len) {
                    val ch = source[i++]
                    if (escaped) escaped = false
                    else if (ch == '\\') escaped = true
                    else if (ch == quote) break
                }
                out.append(source, start, i)
                continue
            }
            if (c == '/' && i + 1 < len && source[i + 1] == '/') {
                i = source.indexOf('\n', i + 2).let { if (it < 0) len else it + 1 }
                pendingSpace = true
                continue
            }
            if (c == '/' && i + 1 < len && source[i + 1] == '*') {
                i = source.indexOf("*/", i + 2).let { if (it < 0) len else it + 2 }
                pendingSpace = true
                continue
            }
            if (pendingSpace && out.isNotEmpty() && needsWordSeparator(out.last(), c)) {
                out.append(' ')
            }
            pendingSpace = false
            out.append(c)
            i++
        }
        return out.toString().trim()
    }

    private fun formatSmali(source: String, indentSize: Int): String {
        val indent = " ".repeat(indentSize)
        val out = StringBuilder(source.length)
        var depth = 0
        val lines = source.lines()
        for ((idx, raw) in lines.withIndex()) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                if (out.isNotEmpty() && !out.endsWith("\n\n")) out.append('\n')
                continue
            }
            val closes = trimmed.startsWith(".end ")
            if (closes) depth = (depth - 1).coerceAtLeast(0)
            if (out.isNotEmpty() && !out.endsWith('\n')) out.append('\n')
            val lineDepth = if (trimmed.startsWith(":")) (depth - 1).coerceAtLeast(0) else depth
            for (k in 0 until lineDepth) out.append(indent)
            out.append(trimmed)
            val opens = !closes && (
                trimmed.startsWith(".method ") ||
                    trimmed.startsWith(".annotation ") ||
                    trimmed.startsWith(".subannotation ") ||
                    trimmed.startsWith(".packed-switch") ||
                    trimmed.startsWith(".sparse-switch") ||
                    trimmed.startsWith(".array-data")
                )
            if (opens) depth++
            if (idx < lines.lastIndex && !out.endsWith('\n')) out.append('\n')
        }
        return out.toString().trimEnd()
    }
}
