/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeFormatterTest {

    @Test
    fun formatsAndMinifiesJsonSafely() {
        val compact = "{\"a\":1,\"arr\":[true,\"x:y {keep}\"],\"empty\":{}}"
        val formatted = CodeFormatter.format(compact, SyntaxLanguage.JSON, indentSize = 2).getOrThrow()
        assertTrue(formatted.contains("  \"a\": 1,"))
        assertTrue(formatted.contains("\"x:y {keep}\""))
        assertTrue(formatted.contains("\"empty\": {}"))

        val minified = CodeFormatter.minify(formatted, SyntaxLanguage.JSON).getOrThrow()
        assertEquals(compact, minified)

        assertTrue(CodeFormatter.format("{\"broken\": ", SyntaxLanguage.JSON).isFailure)
        assertTrue(CodeFormatter.minify("{\"broken\": [1", SyntaxLanguage.JSON).isFailure)
    }

    @Test
    fun formatsAndMinifiesHtmlPreservingScriptAndPre() {
        val html = "<div><!-- comment --><p>Hello</p><pre>  keep\n  spaces  </pre><script>var a=1;</script></div>"
        val formatted = CodeFormatter.format(html, SyntaxLanguage.HTML, indentSize = 2).getOrThrow()
        assertTrue(formatted.contains("  <p>Hello</p>"))
        assertTrue(formatted.contains("  <pre>  keep\n  spaces  </pre>"))

        val minified = CodeFormatter.minify(formatted, SyntaxLanguage.HTML).getOrThrow()
        assertTrue(!minified.contains("<!-- comment -->"))
        assertTrue(minified.contains("<pre>  keep\n  spaces  </pre>"))
        assertTrue(minified.contains("<script>var a=1;</script>"))
    }

    @Test
    fun formatsAndMinifiesBraceLanguages() {
        val js = "function f(){for(let i=0;i<3;i++){console.log(\"a;b\");}// c\n}"
        val formatted = CodeFormatter.format(js, SyntaxLanguage.JAVASCRIPT, indentSize = 2).getOrThrow()
        assertTrue(formatted.contains("for(let i=0; i<3; i++)"))
        assertTrue(formatted.contains("\"a;b\""))

        val css = "/* note */ body { color: red; margin: 0px; }"
        val minCss = CodeFormatter.minify(css, SyntaxLanguage.CSS).getOrThrow()
        assertEquals("body{color:red;margin:0px;}", minCss)
    }

    @Test
    fun togglesCommentsForSupportedLanguagesAndRejectsJson() {
        val java = listOf("    int x = 1;", "    int y = 2;")
        val commented = CodeFormatter.toggleComment(java, SyntaxLanguage.JAVA)!!
        assertEquals(listOf("    // int x = 1;", "    // int y = 2;"), commented)
        assertEquals(java, CodeFormatter.toggleComment(commented, SyntaxLanguage.JAVA))

        val html = listOf("  <div>hi</div>")
        val htmlCommented = CodeFormatter.toggleComment(html, SyntaxLanguage.HTML)!!
        assertEquals(listOf("  <!-- <div>hi</div> -->"), htmlCommented)
        assertEquals(html, CodeFormatter.toggleComment(htmlCommented, SyntaxLanguage.HTML))

        assertNull(CodeFormatter.toggleComment(listOf("{\"a\":1}"), SyntaxLanguage.JSON))
    }
}
