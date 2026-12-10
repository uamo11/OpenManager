/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastSyntaxScannerTest {

    @Test
    fun testJavaCodeTokenization() {
        val code = """
            package com.example;
            
            // Single line comment
            public class Main {
                /* Block comment */
                public static void main(String[] args) {
                    int count = 42;
                    String msg = "Hello, OpenManager!";
                }
            }
        """.trimIndent()

        val tokens = FastSyntaxScanner.scan(code, SyntaxLanguage.JAVA)
        assertTrue(tokens.isNotEmpty())

        // Verify tokens are non-overlapping and within bounds
        for (i in tokens.indices) {
            val token = tokens[i]
            assertTrue(token.start >= 0)
            assertTrue(token.end <= code.length)
            assertTrue(token.start < token.end)
            if (i > 0) {
                assertTrue(token.start >= tokens[i - 1].end)
            }
        }

        // Verify specific tokens exist
        val comments = tokens.filter { it.color == FastSyntaxScanner.COLOR_COMMENT }
        assertEquals(2, comments.size)
        assertTrue(comments.all { it.isItalic })

        val strings = tokens.filter { it.color == FastSyntaxScanner.COLOR_STRING }
        assertEquals(1, strings.size)
        assertEquals("\"Hello, OpenManager!\"", code.substring(strings[0].start, strings[0].end))

        val numbers = tokens.filter { it.color == FastSyntaxScanner.COLOR_NUMBER }
        assertEquals(1, numbers.size)
        assertEquals("42", code.substring(numbers[0].start, numbers[0].end))
    }

    @Test
    fun testSmaliCodeTokenization() {
        val smali = """
            .class public Lcom/example/Test;
            .super Ljava/lang/Object;
            
            # Direct method
            .method public static test(I)V
                .registers 2
                const/4 v0, 0x1
                return-void
            .end method
        """.trimIndent()

        val tokens = FastSyntaxScanner.scan(smali, SyntaxLanguage.SMALI)
        assertTrue(tokens.isNotEmpty())

        // Verify smali directive token
        val directives = tokens.filter {
            smali.substring(it.start, it.end) == ".class" ||
            smali.substring(it.start, it.end) == ".method"
        }
        assertEquals(2, directives.size)
        assertTrue(directives.all { it.color == FastSyntaxScanner.COLOR_KEYWORD })

        // Verify smali register token v0
        val registers = tokens.filter { smali.substring(it.start, it.end) == "v0" }
        assertEquals(1, registers.size)
        assertEquals(FastSyntaxScanner.currentTheme.tagColor, registers[0].color)

        // The instruction has its own color, apart from directives and modifiers.
        val op = tokens.single { smali.substring(it.start, it.end) == "const/4" }
        assertEquals(FastSyntaxScanner.currentTheme.annotationColor, op.color)
        val type = tokens.single { smali.substring(it.start, it.end) == "Lcom/example/Test;" }
        assertEquals(FastSyntaxScanner.currentTheme.typeColor, type.color)

        // Verify hex number 0x1
        val hex = tokens.filter { smali.substring(it.start, it.end) == "0x1" }
        assertEquals(1, hex.size)
        assertEquals(FastSyntaxScanner.COLOR_NUMBER, hex[0].color)
    }

    @Test
    fun numbersStartingWithADotEndTheScan() {
        // User reports: an HTML page with CSS such as ".4em" ran the app out of memory in seconds.
        val html = "<style>h1{margin:.4em 0;font-size:.9rem;opacity:.85}</style><p>x .5 y</p>"
        for (language in listOf(SyntaxLanguage.HTML, SyntaxLanguage.XML, SyntaxLanguage.JAVA)) {
            val tokens = FastSyntaxScanner.scan(html, language)
            assertTrue("$language: no runaway token list", tokens.size <= html.length)
            assertTrue("$language: no empty token", tokens.all { it.end > it.start })
        }
        val numbers = FastSyntaxScanner.scan(".85", SyntaxLanguage.JAVA)
            .filter { it.color == FastSyntaxScanner.COLOR_NUMBER }
        assertEquals(1, numbers.size)
        assertEquals(0, numbers[0].start)
        assertEquals(3, numbers[0].end)
    }

    @Test
    fun theScanAlwaysMovesForward() {
        // Odd input of every kind ends with at most one token per character.
        val text = ".\u0000.e.E..5e+.0x.0b<<\"'\\@#\$_\n\r.9.9.9" .repeat(50)
        for (language in SyntaxLanguage.values()) {
            val tokens = FastSyntaxScanner.scan(text, language)
            assertTrue("$language", tokens.size <= text.length)
        }
    }

    @Test
    fun testXmlCodeTokenization() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <!-- Application manifest -->
            <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                package="me.zhanghai.android.files">
                <application android:allowBackup="true" />
            </manifest>
        """.trimIndent()

        val tokens = FastSyntaxScanner.scan(xml, SyntaxLanguage.XML)
        assertTrue(tokens.isNotEmpty())

        val comment = tokens.filter { it.color == FastSyntaxScanner.COLOR_COMMENT }
        assertEquals(1, comment.size)
        assertEquals("<!-- Application manifest -->", xml.substring(comment[0].start, comment[0].end))

        val tags = tokens.filter { it.color == FastSyntaxScanner.COLOR_TAG }
        assertTrue(tags.isNotEmpty())

        val attrs = tokens.filter { it.color == FastSyntaxScanner.COLOR_ATTRIBUTE }
        assertTrue(attrs.isNotEmpty())
    }

    @Test
    fun testPerformanceOnLargeCode() {
        // Build 5,000 lines of code (~150KB)
        val sb = java.lang.StringBuilder()
        for (i in 1..5000) {
            sb.append("    int val").append(i).append(" = ").append(i * 10).append(";\n")
            sb.append("    String text").append(i).append(" = \"item_").append(i).append("\"; // comment\n")
        }
        val text = sb.toString()

        val startTime = System.currentTimeMillis()
        val tokens = FastSyntaxScanner.scan(text, SyntaxLanguage.JAVA)
        val elapsed = System.currentTimeMillis() - startTime

        assertTrue(tokens.isNotEmpty())
        // Should tokenize 10,000 lines in less than 500ms
        assertTrue("Elapsed $elapsed ms was too slow", elapsed < 500)
    }
}
