/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.8.7: what the first scanner colored wrong (user report: "is it really that difficult to fix
 * the syntax highlight?"). Every color here has a value of its own, unlike in the themes.
 */
class SyntaxLexerTest {

    private val theme = EditorTheme(
        "test", "Test", 1, 2, 3, 4, 5, 6, 7, keywordColor = 11, typeColor = 12, stringColor = 13, numberColor = 14,
        commentColor = 15, annotationColor = 16, tagColor = 17, attributeColor = 18, operatorColor = 19, functionColor = 20
    )
    private val letters = mapOf(
        11 to 'K', 12 to 'T', 13 to 'S', 14 to 'N', 15 to 'C', 16 to 'A', 17 to 'G', 18 to 'b', 19 to 'o', 20 to 'F'
    )

    /** One letter per character: its color. */
    private fun colors(code: String, language: SyntaxLanguage): String {
        val out = CharArray(code.length) { if (code[it] == '\n') '\n' else '.' }
        for (token in FastSyntaxScanner.scanPart(code, language, theme)) {
            for (i in token.start until token.end) if (code[i] != '\n') out[i] = letters.getValue(token.color)
        }
        return String(out)
    }

    private fun check(language: SyntaxLanguage, code: String, expected: String) =
        assertEquals(code, expected, colors(code, language))

    @Test
    fun cppFollowsItsNumbersStringsAndDirectives() {
        val cpp = SyntaxLanguage.CPP
        check(cpp, "int a = 1'000'000; int b = 1;", "KKK...o.NNNNNNNNNo.KKK...o.No")
        check(cpp, "f(R\"(a \"b\"\nit's)\"); int b;", "F.SSSSSSSS\nSSSSSS.o.KKK..o")
        check(cpp, "#error don't\nint b;", "AAAAAASSSSSS\nKKK..o")
        check(cpp, "#include <jni.h>", "AAAAAAAA.SSSSSSS")
        check(cpp, "pthread_t t; char q = '\"';", "TTTTTTTTT..o.KKKK...o.SSSo")
        check(cpp, "__attribute__((constructor))", "AAAAAAAAAAAAA..AAAAAAAAAAA..")
        check(cpp, "static void go() {", "KKKKKK.KKKK.FF....")
        assertEquals(cpp, SyntaxLanguage.detectFromFileName("a.h"))
    }

    @Test
    fun aPageHasItsScriptsAndStylesAndItsApostrophesAreText() {
        val html = SyntaxLanguage.HTML
        check(html, "<p>don't</p><b>x</b>", "GGG.....GGGGGGG.GGGG")
        check(html, "<style>.a{color:#fff}</style>", "GGGGGGGTT.ooooo.NNNN.GGGGGGGG")
        check(html, "<script>if (a < b) f(); // it's\n</script><p>", "GGGGGGGGKK....o....F..o.CCCCCCC\nGGGGGGGGGGGG")
        check(SyntaxLanguage.PHP, "it's <?php \$a = 'x'; // c ?> it's", ".....AAAAA.GG.o.SSSo.CCCCCAA.....")
    }

    @Test
    fun scriptsKeepTheirStringsApart() {
        val js = SyntaxLanguage.JAVASCRIPT
        check(js, "a = /[\"'\\/]/g; b = c / d;", "..o.oooooooooo...o...o..o")
        check(js, "`a \${b + `c \${d}`} e` + 1", "SSSoo..o.SSSoo.oSoSSS.o.N")
        check(SyntaxLanguage.SHELL, "if [ $# -gt 0 ]; then echo \"a\nb\"; c=1", "KK.o.GG.bbb.N..o.KKKK.KKKK.SS\nSSo.GoN")
        check(SyntaxLanguage.RUST, "fn f<'a>(x: &'a str)", "KK.FoAAo..o.oAA.TTT.")
        check(SyntaxLanguage.PYTHON, "f\"{a!r} b\" + r'\\d'", "SSo.o.oSSS.o.SSSSS")
        check(SyntaxLanguage.KOTLIN, "\"\$a \${b(\"c\")}\"", "SGGSooF.SSS.oS")
    }

    @Test
    fun dataFilesTellNamesFromValues() {
        check(SyntaxLanguage.JSON, "{\"a\": \"it's\", \"b\": true}", ".GGGo.SSSSSSo.GGGo.KKKK.")
        check(SyntaxLanguage.YAML, "a: it's\nb: 1 # c\nc: |\n  # d\ne: x", "Go.SSSS\nGo.N.CCC\nGo.o\nSSSSS\nGo.S")
        check(SyntaxLanguage.TOML, "[a.b]\nc = \"d\" # e", "KKKKK\nG.o.SSS.CCC")
        check(SyntaxLanguage.PROPERTIES, "# it's\na.b=c d\nn = 12", "CCCCCC\nGGGoSSS\nG.o.NN")
        check(SyntaxLanguage.DIFF, "--- a\n+++ b\n--- c\n+d", "KKKKK\nKKKKK\nGGGGG\nSS")
    }

    private val samples = mapOf(
        SyntaxLanguage.HTML to "<html>\n<style>\n.a { color: red; }\n/* it's\n a */\nb, i {\n top: 0 }\n</style>\n<p\n class=\"x\">it's</p>\n" +
            "<script>\nlet a = `x\n\${b}`;\nif (a < 1) { /* c\n d */ }\n</script>\n",
        SyntaxLanguage.PHP to "<p>it's</p>\n<?php\n\$a = \"b\n c\";\necho <<<X\nit's\nX;\n// it's\n?>\n<i>a</i>\n",
        SyntaxLanguage.YAML to "a:\n  - b: |\n      it's\n\n      # x\n    c: 1\n",
        SyntaxLanguage.MARKDOWN to "# A\n```kotlin\nval a = \"\"\"\n```\n- b *c*\n",
        SyntaxLanguage.RUBY to "def a\n  b = <<~X\n    it's\n  X\nend\n",
        SyntaxLanguage.TYPESCRIPT to "const a = (\n  <b c={1}>\n    it's\n  </b>);\nconst d = `\n e`;\n",
        SyntaxLanguage.CSS to ".a {\n  b: c;\n  /* d\n e */\n}\n",
        SyntaxLanguage.SHELL to "a='b\nc'\ncat <<X\nit's\nX\nd=(\n 1\n)\n",
        SyntaxLanguage.LISP to "(defun a ()\n  \"b\n c\" #| d\n e |# 1)\n",
        SyntaxLanguage.TOML to "[a]\nb = \"\"\"\n[c]\n\"\"\"\n"
    )

    /** A big document colored a part at a time, also when a part starts within a script. */
    @Test
    fun partsOfMixedDocumentsColorAsTheWhole() {
        for ((language, code) in samples) {
            val text = buildString { while (length < 60_000) append(code) }
            val whole = FastSyntaxScanner.scanPart(text, language, theme)
            val parts = FastSyntaxScanner.safeParts(text, language, 1)
            assertTrue("$language: cut in parts", parts.lines.size > 100)
            if (language == SyntaxLanguage.HTML) {
                assertTrue(SyntaxLanguage.CSS in parts.inside)
                assertTrue(SyntaxLanguage.JAVASCRIPT in parts.inside)
            }
            val offsets = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
            val byParts = ArrayList<FastSyntaxScanner.SyntaxToken>()
            for (p in parts.lines.indices) {
                val from = offsets[parts.lines[p]]
                val to = if (p + 1 < parts.lines.size) offsets[parts.lines[p + 1]] - 1 else text.length
                FastSyntaxScanner.scanPart(text.substring(from, to), language, theme, parts.inside[p], isPart = true)
                    .mapTo(byParts) { it.copy(start = it.start + from, end = it.end + from) }
            }
            assertEquals("$language", whole, byParts)
        }
    }

    /** Files being written, or with the wrong name: tokens in order, inside the text, in time. */
    @Test
    fun anyTextInAnyLanguageGivesTokensInOrder() {
        val pieces = samples.values.toList() + listOf(
            "<", "\"", "'", "`", "/", "[", "{", "(", "$", "\\", "#", "*", "_", "%", "<<A\n", "<a ", "`\${", "\"\${", "\$(", "a<", "R\"(", "\"\"\""
        )
        val random = java.util.Random(387)
        for (language in SyntaxLanguage.entries) {
            repeat(150) {
                val text = buildString {
                    repeat(1 + random.nextInt(12)) {
                        val piece = pieces[random.nextInt(pieces.size)]
                        val from = random.nextInt(piece.length)
                        append(piece, from, from + 1 + random.nextInt(piece.length - from))
                    }
                }
                var end = 0
                for (token in FastSyntaxScanner.scanPart(text, language, theme)) {
                    assertTrue("$language: $token after $end in $text", token.start >= end && token.end > token.start)
                    end = token.end
                }
                assertTrue("$language: past the end of $text", end <= text.length)
            }
        }
    }

    /** `<script>` closed on a line too long to color: what follows is the page again. */
    @Test
    fun aScriptMayEndInAHugeLine() {
        val text = "<script>\nlet a = 1;\nvar x = \"${"y".repeat(20_000)}\"</script>\n<p>it's</p>"
        val tokens = FastSyntaxScanner.scanSkippingHugeLines(text, SyntaxLanguage.HTML, theme)
        val paragraph = text.indexOf("<p>")
        assertEquals(theme.tagColor, tokens.first { it.start == paragraph }.color)
        assertTrue(tokens.none { it.color == theme.stringColor && it.start > paragraph })
    }
}
