/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import me.zhanghai.android.files.filelist.ScriptRunnerHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.ArrayDeque

class TextEditorZoomAndLanguageTest {

    @Test
    fun testNonExecutableDocumentExclusion() {
        // Text and documents should NEVER be treated as executables or trigger execution dialogs
        assertTrue(ScriptRunnerHelper.isNonExecutableDocument("notes.txt"))
        assertTrue(ScriptRunnerHelper.isNonExecutableDocument("error.log"))
        assertTrue(ScriptRunnerHelper.isNonExecutableDocument("README.md"))
        assertTrue(ScriptRunnerHelper.isNonExecutableDocument("config.json"))
        assertTrue(ScriptRunnerHelper.isNonExecutableDocument("strings.xml"))
        assertTrue(ScriptRunnerHelper.isNonExecutableDocument("app.properties"))
        assertTrue(ScriptRunnerHelper.isNonExecutableDocument("build.gradle"))
        assertTrue(ScriptRunnerHelper.isNonExecutableDocument("source.java"))
        assertTrue(ScriptRunnerHelper.isNonExecutableDocument("MyClass.smali"))

        // Shell and binary scripts MUST not be in non-executable set
        assertFalse(ScriptRunnerHelper.isNonExecutableDocument("script.sh"))
        assertFalse(ScriptRunnerHelper.isNonExecutableDocument("test.bash"))
        assertFalse(ScriptRunnerHelper.isNonExecutableDocument("binary.bin"))
        assertFalse(ScriptRunnerHelper.isNonExecutableDocument("installer.run"))
    }

    @Test
    fun testLanguageDetection() {
        assertEquals(SyntaxLanguage.PLAIN_TEXT, SyntaxLanguage.fromFileName("notes.txt"))
        assertEquals(SyntaxLanguage.GRADLE, SyntaxLanguage.fromFileName("build.gradle"))
        assertEquals(SyntaxLanguage.GRADLE, SyntaxLanguage.fromFileName("settings.gradle"))
        assertEquals(SyntaxLanguage.GRADLE, SyntaxLanguage.fromFileName("App.groovy"))
        assertEquals(SyntaxLanguage.DART, SyntaxLanguage.fromFileName("main.dart"))
        assertEquals(SyntaxLanguage.CSHARP, SyntaxLanguage.fromFileName("Program.cs"))
        assertEquals(SyntaxLanguage.RUBY, SyntaxLanguage.fromFileName("script.rb"))
        assertEquals(SyntaxLanguage.RUBY, SyntaxLanguage.fromFileName("Gemfile"))
        assertEquals(SyntaxLanguage.SWIFT, SyntaxLanguage.fromFileName("ViewController.swift"))
        assertEquals(SyntaxLanguage.BATCH, SyntaxLanguage.fromFileName("run.bat"))
        assertEquals(SyntaxLanguage.BATCH, SyntaxLanguage.fromFileName("build.cmd"))
        assertEquals(SyntaxLanguage.CMAKE, SyntaxLanguage.fromFileName("CMakeLists.txt"))
        assertEquals(SyntaxLanguage.CMAKE, SyntaxLanguage.fromFileName("toolchain.cmake"))
        assertEquals(SyntaxLanguage.SMALI, SyntaxLanguage.fromFileName("MainActivity.smali"))

        // MT Manager added languages
        assertEquals(SyntaxLanguage.POWERSHELL, SyntaxLanguage.fromFileName("deploy.ps1"))
        assertEquals(SyntaxLanguage.DIFF, SyntaxLanguage.fromFileName("changes.patch"))
        assertEquals(SyntaxLanguage.DIFF, SyntaxLanguage.fromFileName("changes.diff"))
        assertEquals(SyntaxLanguage.CSV, SyntaxLanguage.fromFileName("data.csv"))
        assertEquals(SyntaxLanguage.ASM, SyntaxLanguage.fromFileName("kernel.asm"))
        assertEquals(SyntaxLanguage.ASM, SyntaxLanguage.fromFileName("start.s"))
        assertEquals(SyntaxLanguage.VISUAL_BASIC, SyntaxLanguage.fromFileName("macro.vbs"))
        assertEquals(SyntaxLanguage.ZIG, SyntaxLanguage.fromFileName("main.zig"))
        assertEquals(SyntaxLanguage.NIX, SyntaxLanguage.fromFileName("default.nix"))
        assertEquals(SyntaxLanguage.LATEX, SyntaxLanguage.fromFileName("paper.tex"))
        assertEquals(SyntaxLanguage.LISP, SyntaxLanguage.fromFileName("init.el"))
    }

    @Test
    fun testEditorThemes() {
        assertEquals(5, EditorTheme.entries.size)
        for (theme in EditorTheme.entries) {
            assertTrue(theme.id.isNotEmpty())
            assertTrue(theme.displayName.isNotEmpty())
            assertNotEquals(0, theme.backgroundColor)
            assertNotEquals(0, theme.gutterColor)
            assertNotEquals(0, theme.textColor)
            assertNotEquals(0, theme.keywordColor)
            assertEquals(theme, EditorTheme.fromId(theme.id))
        }
        // Fallback to default
        assertEquals(EditorTheme.ONE_DARK, EditorTheme.fromId("unknown_theme"))
    }

    @Test
    fun testThemeBasedSyntaxTokenization() {
        val code = "val x: Int = 100 // test comment"
        val oneDarkTokens = FastSyntaxScanner.scan(code, SyntaxLanguage.KOTLIN, EditorTheme.ONE_DARK)
        val draculaTokens = FastSyntaxScanner.scan(code, SyntaxLanguage.KOTLIN, EditorTheme.DRACULA)

        assertTrue(oneDarkTokens.isNotEmpty())
        assertTrue(draculaTokens.isNotEmpty())
        assertEquals(oneDarkTokens.size, draculaTokens.size)

        // The keyword 'val' color should match the specific theme's keyword color
        assertEquals(EditorTheme.ONE_DARK.keywordColor, oneDarkTokens[0].color)
        assertEquals(EditorTheme.DRACULA.keywordColor, draculaTokens[0].color)
        assertNotEquals(oneDarkTokens[0].color, draculaTokens[0].color)
    }

    @Test
    fun testPowerShellTokenization() {
        val ps = """
            # PowerShell test
            function Get-Info {
                param([string]${'$'}name)
                if (${'$'}name -eq "OpenManager") {
                    return "Ready"
                }
            }
        """.trimIndent()

        val tokens = FastSyntaxScanner.scan(ps, SyntaxLanguage.POWERSHELL)
        assertTrue(tokens.isNotEmpty())

        val commentTokens = tokens.filter { it.color == FastSyntaxScanner.COLOR_COMMENT }
        assertEquals(1, commentTokens.size)

        val keywordTokens = tokens.filter { it.color == FastSyntaxScanner.COLOR_KEYWORD }
        val keywordStrs = keywordTokens.map { ps.substring(it.start, it.end) }
        assertTrue(keywordStrs.contains("function"))
        assertTrue(keywordStrs.contains("param"))
        assertTrue(keywordStrs.contains("if"))
        assertTrue(keywordStrs.contains("return"))
    }

    @Test
    fun testCursorNavigationHistoryLogic() {
        val backStack = ArrayDeque<Int>()
        val forwardStack = ArrayDeque<Int>()
        var currentOffset = 0

        fun jumpTo(offset: Int) {
            backStack.addLast(currentOffset)
            forwardStack.clear()
            currentOffset = offset
        }

        fun goBack(): Int? {
            if (backStack.isEmpty()) return null
            forwardStack.addLast(currentOffset)
            currentOffset = backStack.removeLast()
            return currentOffset
        }

        fun goForward(): Int? {
            if (forwardStack.isEmpty()) return null
            backStack.addLast(currentOffset)
            currentOffset = forwardStack.removeLast()
            return currentOffset
        }

        jumpTo(500)
        assertEquals(500, currentOffset)
        assertEquals(1, backStack.size)

        jumpTo(1200)
        assertEquals(1200, currentOffset)
        assertEquals(2, backStack.size)

        val back1 = goBack()
        assertEquals(500, back1)
        assertEquals(1, forwardStack.size)

        val back2 = goBack()
        assertEquals(0, back2)
        assertEquals(2, forwardStack.size)

        val forward1 = goForward()
        assertEquals(500, forward1)
        assertEquals(1, forwardStack.size)
    }

    @Test
    fun testAccessoryBarAutoWrapLogic() {
        val pairs = mapOf(
            "{" to "}",
            "(" to ")",
            "[" to "]",
            "\"" to "\"",
            "'" to "'",
            "<" to ">"
        )

        fun wrapOrPair(selectedText: String?, sym: String): String {
            val close = pairs[sym]
            return if (!selectedText.isNullOrEmpty() && close != null) {
                "$sym$selectedText$close"
            } else if (close != null) {
                "$sym$close"
            } else {
                sym
            }
        }

        // Selection wrapping
        assertEquals("\"selected\"", wrapOrPair("selected", "\""))
        assertEquals("{block}", wrapOrPair("block", "{"))
        assertEquals("[array]", wrapOrPair("array", "["))
        assertEquals("<tag>", wrapOrPair("tag", "<"))

        // Pair insertion when no selection
        assertEquals("{}", wrapOrPair("", "{"))
        assertEquals("()", wrapOrPair(null, "("))
        assertEquals("\"\"", wrapOrPair("", "\""))

        // Non-paired symbol
        assertEquals("=", wrapOrPair("foo", "="))
    }

    @Test
    fun testGradleSyntaxScanning() {
        val gradleCode = """
            plugins {
                id 'com.android.application'
            }
            android {
                compileSdk 34
            }
            dependencies {
                implementation "androidx.core:core-ktx:1.12.0"
            }
        """.trimIndent()

        val tokens = FastSyntaxScanner.scan(gradleCode, SyntaxLanguage.GRADLE)
        assertTrue(tokens.isNotEmpty())

        val keywords = tokens.filter { it.color == FastSyntaxScanner.COLOR_KEYWORD }
        val keywordStrings = keywords.map { gradleCode.substring(it.start, it.end) }
        assertTrue(keywordStrings.contains("plugins"))
        assertTrue(keywordStrings.contains("android"))
        assertTrue(keywordStrings.contains("dependencies"))
        assertTrue(keywordStrings.contains("implementation"))

        // Verify valid ascending non-overlapping intervals
        for (i in 1 until tokens.size) {
            assertTrue(tokens[i].start >= tokens[i - 1].end)
        }
    }

    @Test
    fun testDartSyntaxScanning() {
        val dartCode = """
            import 'package:flutter/material.dart';

            // Entry point
            void main() {
                runApp(const MyApp());
            }

            class MyApp extends StatelessWidget {
                final String title = "Test";
                Widget build(BuildContext context) {
                    return Container();
                }
            }
        """.trimIndent()

        val tokens = FastSyntaxScanner.scan(dartCode, SyntaxLanguage.DART)
        assertTrue(tokens.isNotEmpty())

        val keywords = tokens.filter { it.color == FastSyntaxScanner.COLOR_KEYWORD }
        val keywordStrings = keywords.map { dartCode.substring(it.start, it.end) }
        assertTrue(keywordStrings.contains("import"))
        assertTrue(keywordStrings.contains("void"))
        assertTrue(keywordStrings.contains("class"))
        assertTrue(keywordStrings.contains("extends"))
        assertTrue(keywordStrings.contains("final"))
        assertTrue(keywordStrings.contains("return"))

        val types = tokens.filter { it.color == FastSyntaxScanner.COLOR_TYPE }
        val typeStrings = types.map { dartCode.substring(it.start, it.end) }
        assertTrue(typeStrings.contains("Widget"))
        assertTrue(typeStrings.contains("String"))
        assertTrue(typeStrings.contains("StatelessWidget"))
        assertTrue(typeStrings.contains("BuildContext"))
    }

    @Test
    fun testSmaliInstructionTokenization() {
        val smaliCode = """
            .method public test()V
                invoke-virtual {p0}, Ljava/lang/Object;->toString()Ljava/lang/String;
                move-result-object v0
                if-nez v0, :cond_0
                const-string v1, "success"
                return-object v1
                :cond_0
                return-void
            .end method
        """.trimIndent()

        val tokens = FastSyntaxScanner.scan(smaliCode, SyntaxLanguage.SMALI)
        assertTrue(tokens.isNotEmpty())

        // Instructions have their own color (3.4.3), apart from directives and modifiers.
        val instructions = tokens.filter { it.color == FastSyntaxScanner.currentTheme.annotationColor }
        val instructionStrings = instructions.map { smaliCode.substring(it.start, it.end) }
        assertTrue(instructionStrings.contains("invoke-virtual"))
        assertTrue(instructionStrings.contains("move-result-object"))
        assertTrue(instructionStrings.contains("if-nez"))
        assertTrue(instructionStrings.contains("const-string"))
        assertTrue(instructionStrings.contains("return-object"))
        assertTrue(instructionStrings.contains("return-void"))
        val directives = tokens.filter { it.color == FastSyntaxScanner.currentTheme.keywordColor }
            .map { smaliCode.substring(it.start, it.end) }
        assertTrue(directives.contains(".method"))
        assertTrue(directives.contains("public"))
    }

    @Test
    fun testZoomClampingAndScaleLogic() {
        assertEquals(8f, TextEditorSettings.MIN_FONT_SIZE)
        assertEquals(38f, TextEditorSettings.MAX_FONT_SIZE)
        assertEquals(14f, TextEditorSettings.DEFAULT_FONT_SIZE)

        // Test clamping logic used in onScale
        val initialSize = 14f
        val zoomedIn = (initialSize * 1.5f).coerceIn(
            TextEditorSettings.MIN_FONT_SIZE,
            TextEditorSettings.MAX_FONT_SIZE
        )
        assertEquals(21f, zoomedIn, 0.01f)

        val zoomMinClamped = (initialSize * 0.1f).coerceIn(
            TextEditorSettings.MIN_FONT_SIZE,
            TextEditorSettings.MAX_FONT_SIZE
        )
        assertEquals(8f, zoomMinClamped, 0.01f)

        val zoomMaxClamped = (initialSize * 4.0f).coerceIn(
            TextEditorSettings.MIN_FONT_SIZE,
            TextEditorSettings.MAX_FONT_SIZE
        )
        assertEquals(38f, zoomMaxClamped, 0.01f)
    }

    @Test
    fun testAppThemeFollowsLightAppColors() {
        // Light app theme: white surface, Material text alphas, the default teal accent.
        val theme = EditorTheme.fromAppColors(
            "App", 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xDE000000.toInt(), 0x8A000000.toInt(),
            0xFF009688.toInt()
        )
        assertEquals(EditorTheme.APP_ID, theme.id)
        assertEquals(0xFFFFFFFF.toInt(), theme.backgroundColor)
        // The status strip and the line numbers sit on the app bar's color, not a dark editor.
        assertEquals(0xFFFFFFFF.toInt(), theme.gutterColor)
        assertTrue(EditorTheme.luminance(theme.backgroundColor) > 0.5)
        assertTrue(EditorTheme.contrast(theme.textColor, theme.backgroundColor) >= 4.5)
        assertTrue(EditorTheme.contrast(theme.keywordColor, theme.backgroundColor) >= 3.0)
        assertTrue(EditorTheme.contrast(theme.commentColor, theme.backgroundColor) >= 3.0)
        for (color in listOf(theme.typeColor, theme.stringColor, theme.numberColor, theme.annotationColor,
            theme.tagColor, theme.attributeColor, theme.operatorColor)) {
            assertEquals(0xFF, color ushr 24)
            assertTrue(EditorTheme.contrast(color, theme.backgroundColor) >= 3.0)
        }
        // The accent marks keywords, the cursor's line number and (faintly) the current line.
        assertEquals(theme.keywordColor, theme.gutterCurrentLineColor)
        assertEquals(theme.keywordColor and 0xFFFFFF, theme.currentLineColor and 0xFFFFFF)
        assertTrue((theme.currentLineColor ushr 24) in 1..0x40)
        // Smali directives (keywords) and instructions (annotations) stay apart.
        assertNotEquals(theme.keywordColor, theme.annotationColor)
        // Equal to any other app theme by id, so the picker finds it whatever the colors.
        assertEquals(theme, EditorTheme.fromAppColors("x", 0, 0, 0, 0, 0))
    }

    @Test
    fun testAppThemeFollowsDarkAppColorsAndFixesWeakAccents() {
        // Black theme with a translucent app bar and a dark blue accent too dim on black.
        val theme = EditorTheme.fromAppColors(
            "App", 0xFF000000.toInt(), 0x80303030.toInt(), 0xFFFFFFFF.toInt(), 0xB3FFFFFF.toInt(),
            0xFF0D1A6E.toInt()
        )
        assertEquals(0xFF000000.toInt(), theme.backgroundColor)
        assertEquals(0xFF, theme.gutterColor ushr 24)
        assertTrue(EditorTheme.luminance(theme.backgroundColor) < 0.5)
        assertTrue(EditorTheme.contrast(theme.keywordColor, theme.backgroundColor) >= 3.0)
        assertTrue(EditorTheme.contrast(theme.textColor, theme.backgroundColor) >= 4.5)
        // Dark themes take One Dark's other token colors.
        assertEquals(EditorTheme.ONE_DARK.stringColor, theme.stringColor)

        // A yellow accent on white is darkened until it reads.
        val light = EditorTheme.fromAppColors(
            "App", 0xFFFAFAFA.toInt(), 0xFFFAFAFA.toInt(), 0xDE000000.toInt(), 0x8A000000.toInt(),
            0xFFFFEB3B.toInt()
        )
        assertTrue(EditorTheme.contrast(light.keywordColor, light.backgroundColor) >= 3.0)
        assertNotEquals(0xFFFFEB3B.toInt(), light.keywordColor)
    }

    @Test
    fun testColorMath() {
        assertEquals(21.0, EditorTheme.contrast(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 0.01)
        assertEquals(1.0, EditorTheme.contrast(0xFF777777.toInt(), 0xFF777777.toInt()), 0.001)
        // Half-transparent white over black is middle gray.
        assertEquals(0xFF808080.toInt(), EditorTheme.opaque(0x80FFFFFF.toInt(), 0xFF000000.toInt()))
        assertEquals(0xFF000000.toInt(), EditorTheme.blend(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0f))
        assertEquals(0xFFFFFFFF.toInt(), EditorTheme.blend(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 1f))
    }
}
