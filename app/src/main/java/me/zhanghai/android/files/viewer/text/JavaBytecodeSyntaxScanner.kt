/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import me.zhanghai.android.files.viewer.text.FastSyntaxScanner.SyntaxToken

/**
 * The bytecode of a `.class` (Krakatau's syntax) with the colors [SmaliSyntaxScanner] gives smali.
 * Line based and linear; the words are separated by spaces, as its assembler reads them:
 * - `.method`, `.end`, `.code`… and access modifiers: keyword
 * - the instruction (first word of a line, after its label): annotation
 * - what a constant is (`Method`, `Field`, `Object`): tag
 * - descriptors (`(I[B)V`, `Ljava/lang/String;`): type
 * - labels (`L12:` and `L12`): operator
 * - strings, numbers and `[12]` references, `;` comments
 */
object JavaBytecodeSyntaxScanner {
    private val KEYWORDS = setOf(
        "public", "private", "protected", "static", "final", "super", "synchronized", "volatile", "bridge",
        "transient", "varargs", "native", "interface", "abstract", "strict", "strictfp", "synthetic",
        "annotation", "enum", "module", "mandated", "open", "transitive",
        "stack", "locals", "long", "from", "to", "using", "is", "default"
    )

    /** Only after `.stack`: `append` is also the method of a StringBuilder. */
    private val FRAMES = setOf(
        "same", "same_extended", "stack_1", "stack_1_extended", "chop", "append", "full", "stack", "locals"
    )

    private val CONSTANTS = setOf(
        "Utf8", "Int", "Float", "Long", "Double", "Class", "String", "Field", "Method", "InterfaceMethod",
        "NameAndType", "MethodHandle", "MethodType", "Dynamic", "InvokeDynamic", "Module", "Package",
        "Object", "Integer", "Top", "Null", "Uninitialized", "UninitializedThis"
    )

    private const val PRIMITIVES = "VZBSCIJFD"

    fun scan(text: CharSequence, theme: EditorTheme): List<SyntaxToken> {
        val tokens = ArrayList<SyntaxToken>(kotlin.math.min(text.length / 8, 20_000))
        var start = 0
        while (start < text.length) {
            var end = start
            while (end < text.length && text[end] != '\n') end++
            scanLine(text, start, end, theme, tokens)
            start = end + 1
        }
        return tokens
    }

    private fun scanLine(text: CharSequence, from: Int, end: Int, theme: EditorTheme, out: MutableList<SyntaxToken>) {
        var i = from
        // Until the directive or the instruction of the line.
        var first = true
        // The words that are keywords in this line: none after an instruction, only names.
        var keywords = emptySet<String>()
        while (true) {
            while (i < end && text[i].isWhitespace()) i++
            if (i >= end) return
            val start = i
            val c = text[i]
            if (c == ';') {
                out.add(SyntaxToken(start, end, theme.commentColor, isItalic = true))
                return
            }
            if (c == '"' || c == '\'' || (c == 'b' && i + 1 < end && (text[i + 1] == '"' || text[i + 1] == '\''))) {
                i = stringEnd(text, if (c == 'b') i + 1 else i, end)
                out.add(SyntaxToken(start, i, theme.stringColor))
                first = false
                continue
            }
            while (i < end && !text[i].isWhitespace()) i++
            val word = text.subSequence(start, i).toString()
            if (first && word == ".end") {
                // `.end method`: both words.
                while (i < end && text[i].isWhitespace()) i++
                while (i < end && !text[i].isWhitespace()) i++
            }
            if (isLabel(word)) {
                out.add(SyntaxToken(start, i, theme.operatorColor))
                // `L12: iload_0`: the instruction comes next.
                if (!word.endsWith(":")) first = false
                continue
            }
            if (first && c == '.') keywords = if (word == ".stack") FRAMES else KEYWORDS
            val color = when {
                c == '.' -> theme.keywordColor
                c.isDigit() || ((c == '-' || c == '+') && word.length > 1) -> theme.numberColor
                first -> theme.annotationColor
                word in CONSTANTS -> theme.tagColor
                word in keywords -> theme.keywordColor
                isDescriptor(word) -> theme.typeColor
                c == '[' -> theme.numberColor
                else -> 0
            }
            if (color != 0) out.add(SyntaxToken(start, i, color))
            first = false
        }
    }

    private fun stringEnd(text: CharSequence, quote: Int, end: Int): Int {
        var i = quote + 1
        while (i < end && text[i] != text[quote]) i += if (text[i] == '\\') 2 else 1
        return minOf(i + 1, end)
    }

    private fun isLabel(word: String): Boolean {
        val name = word.removeSuffix(":")
        return name.length > 1 && name[0] == 'L' && (1 until name.length).all { name[it].isDigit() }
    }

    private fun isDescriptor(word: String): Boolean {
        if (word[0] == '(') return true
        val type = word.trimStart('[')
        return (type.length == 1 && type[0] in PRIMITIVES) || (type.startsWith("L") && type.endsWith(";"))
    }
}
