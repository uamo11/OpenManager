/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "All the code is white, even C++": a document past the coloring limit (any part of a file
 * opened in parts, a big source file) was shown plain. It is now colored a part at a time from
 * [FastSyntaxScanner.safeLineStarts]; these tests check that parts color exactly as the whole
 * text, and that every theme gives each token a color of its own.
 */
class SyntaxColorsTest {

    private val samples = mapOf(
        "main.cpp" to """
            #include <stdio.h>
            /* A block comment
               over two lines */
            int main(void) {
                const char* s = "hello"; // greeting
                return 0x2A;
            }
        """.trimIndent(),
        "Main.kt" to """
            package demo
            /** Doc
             * comment */
            @Suppress("x")
            class Foo(val n: Int) {
                override fun toString(): String = "n=${'$'}n" // comment
            }
        """.trimIndent(),
        "AndroidManifest.xml" to """
            <?xml version="1.0" encoding="utf-8"?>
            <!-- comment -->
            <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                package="com.example">
                <application android:label="Demo" />
            </manifest>
        """.trimIndent(),
        "data.json" to """
            {"name": "OpenManager", "version": 212, "tags": ["a", "b"], "ok": true}
        """.trimIndent(),
        "run.sh" to """
            #!/bin/sh
            # comment
            if [ -n "${'$'}1" ]; then echo "hi"; fi
        """.trimIndent(),
        "Main.java" to "public class A { /* c */ static int x = 1; String s = \"t\"; }",
        "lib.rs" to "fn main() { let x: i32 = 5; // c\n println!(\"{}\", x); }",
        "app.py" to "def f(x):\n    \"\"\"doc\n    string\"\"\"\n    return x + 1  # c",
        "Main.smali" to ".class public LMain;\n.method public static main()V\n    const/4 v0, 0x1\n    return-void\n.end method"
    )

    private val themes = EditorTheme.entries + listOf(
        EditorTheme.fromAppColors("App dark", 0xFF121212.toInt(), 0xFF1E1E1E.toInt(), 0xFFFFFFFF.toInt(), 0xB3FFFFFF.toInt(), 0xFF8AB4F8.toInt()),
        EditorTheme.fromAppColors("App light", 0xFFFFFFFF.toInt(), 0xFFF5F5F5.toInt(), 0xDE000000.toInt(), 0x8A000000.toInt(), 0xFF1A73E8.toInt()),
        // An accent as white as the text: keywords must still not be in the text color.
        EditorTheme.fromAppColors("App white accent", 0xFF000000.toInt(), 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xB3FFFFFF.toInt(), 0xFFFFFFFF.toInt())
    )

    private fun tokenColors(theme: EditorTheme) = setOf(
        theme.keywordColor, theme.typeColor, theme.stringColor, theme.numberColor, theme.commentColor,
        theme.annotationColor, theme.tagColor, theme.attributeColor, theme.operatorColor,
        theme.functionColor
    )

    @Test
    fun everyLanguageIsColoredInEveryTheme() {
        for ((name, code) in samples) {
            val language = SyntaxLanguage.detectFromFileName(name)
            assertNotEquals("$name has a language", SyntaxLanguage.PLAIN_TEXT, language)
            for (theme in themes) {
                val tokens = FastSyntaxScanner.scanPart(code, language, theme)
                assertTrue("$name in ${theme.displayName}: no tokens", tokens.size >= 3)
                for (token in tokens) {
                    assertTrue(
                        "$name in ${theme.displayName}: token ${code.substring(token.start, token.end)} has no theme color",
                        token.color in tokenColors(theme)
                    )
                }
                // At least one keyword or tag is not in the text color.
                assertTrue(
                    "$name in ${theme.displayName}: everything in the text color",
                    tokens.any { it.color != theme.textColor }
                )
            }
        }
    }

    @Test
    fun cppTokensHaveTheirColors() {
        val code = samples.getValue("main.cpp")
        val theme = EditorTheme.ONE_DARK
        val tokens = FastSyntaxScanner.scanPart(code, SyntaxLanguage.CPP, theme)
        fun colorOf(text: String) = tokens.first { code.substring(it.start, it.end) == text }.color
        assertEquals(theme.annotationColor, colorOf("#include"))
        assertEquals(theme.keywordColor, colorOf("int"))
        assertEquals(theme.keywordColor, colorOf("return"))
        assertEquals(theme.stringColor, colorOf("\"hello\""))
        assertEquals(theme.numberColor, colorOf("0x2A"))
        assertEquals(theme.commentColor, colorOf("// greeting"))
        assertTrue(tokens.any { it.color == theme.commentColor && code.substring(it.start, it.end).contains('\n') })
    }

    @Test
    fun theAppThemeNeverPaintsKeywordsInTheTextColor() {
        for (theme in themes) {
            assertNotEquals(theme.displayName, theme.textColor, theme.keywordColor)
        }
    }

    /** 3.8.7: in the light theme strings looked like the text, and numbers like the keywords. */
    @Test
    fun stringsAndNumbersAreToldFromTheTextAndTheKeywords() {
        fun distance(a: Int, b: Int) = listOf(16, 8, 0).sumOf { Math.abs(((a shr it) and 0xFF) - ((b shr it) and 0xFF)) }
        // The others are known palettes, left as their authors made them.
        for (theme in themes.filter { it.id == EditorTheme.APP_ID } + EditorTheme.LIGHT) {
            assertTrue("${theme.displayName}: strings", distance(theme.stringColor, theme.textColor) >= 90)
            assertTrue("${theme.displayName}: numbers", distance(theme.numberColor, theme.keywordColor) >= 90)
            assertTrue("${theme.displayName}: functions", distance(theme.functionColor, theme.keywordColor) >= 90)
        }
    }

    /** A big document scanned by parts gives exactly the tokens of the whole text. */
    @Test
    fun partsScanAsTheWholeText() {
        for ((name, code) in samples) {
            val language = SyntaxLanguage.detectFromFileName(name)
            val text = buildString { while (length < 300_000) append(code).append('\n') }
            val whole = FastSyntaxScanner.scanPart(text, language, EditorTheme.ONE_DARK)
            val starts = FastSyntaxScanner.safeLineStarts(text, language, 4096)
            assertEquals(0, starts[0])
            assertTrue("$name: cut in parts", starts.size > 20)
            val lineOffsets = lineOffsets(text)
            val byParts = ArrayList<FastSyntaxScanner.SyntaxToken>()
            for (p in starts.indices) {
                val from = lineOffsets[starts[p]]
                val to = if (p + 1 < starts.size) lineOffsets[starts[p + 1]] - 1 else text.length
                val part = text.substring(from, to)
                FastSyntaxScanner.scanPart(part, language, EditorTheme.ONE_DARK).mapTo(byParts) {
                    it.copy(start = it.start + from, end = it.end + from)
                }
            }
            assertEquals("$name: parts color as the whole text", whole, byParts)
        }
    }

    @Test
    fun aCutIsNeverInsideABlockCommentOrATag() {
        val text = buildString {
            repeat(2000) { append("int a = 1;\n/* line one\nline two\nline three */\n") }
            repeat(2000) { append("<activity\n    android:name=\"X\"\n    android:exported=\"false\" />\n") }
        }
        val cpp = FastSyntaxScanner.safeLineStarts(text, SyntaxLanguage.CPP, 1024)
        val lines = text.split('\n')
        for (line in cpp.drop(1)) {
            // "line two" and "line three */" are inside the comment opened the line before.
            assertTrue("cut inside a comment: ${lines[line]}", !lines[line].startsWith("line"))
        }
        val xml = FastSyntaxScanner.safeLineStarts(text, SyntaxLanguage.XML, 1024)
        for (line in xml.drop(1)) {
            assertTrue("cut inside a tag: ${lines[line]}", !lines[line].startsWith("    android:"))
        }
    }

    private fun lineOffsets(text: String): IntArray {
        val offsets = ArrayList<Int>()
        offsets.add(0)
        for (i in text.indices) if (text[i] == '\n') offsets.add(i + 1)
        return offsets.toIntArray()
    }
}
