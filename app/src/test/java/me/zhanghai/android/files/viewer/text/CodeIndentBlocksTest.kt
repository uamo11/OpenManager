/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import org.junit.Assert.assertTrue
import org.junit.Test

class CodeIndentBlocksTest {

    @Test
    fun computesNestedJsonIndentBlocksAcrossBlankLines() {
        val json = """
            {
              "sites": [
                {
                  "key": "a",

                  "style": {
                    "type": "rect"
                  }
                }
              ]
            }
        """.trimIndent()

        val blocks = CodeIndentBlocks.compute(json, tabWidth = 4)
        assertTrue(blocks.any { it.startLine == 0 && it.endLine == 10 && it.indentColumn == 0 && !it.toBottomOfEndLine })
        assertTrue(blocks.any { it.startLine == 1 && it.endLine == 9 && it.indentColumn == 2 && !it.toBottomOfEndLine })
        assertTrue(blocks.any { it.startLine == 2 && it.endLine == 8 && it.indentColumn == 4 && !it.toBottomOfEndLine })
        assertTrue(blocks.any { it.startLine == 5 && it.endLine == 7 && it.indentColumn == 6 && !it.toBottomOfEndLine })
    }

    @Test
    fun computesPythonIndentBlocksWithoutClosingBraces() {
        val py = """
            def greet(name):
                if name:
                    print(name)
                return True
        """.trimIndent()

        val blocks = CodeIndentBlocks.compute(py, tabWidth = 4)
        assertTrue(blocks.any { it.startLine == 1 && it.endLine == 3 && it.indentColumn == 4 })
        assertTrue(blocks.any { it.startLine == 0 && it.endLine == 3 && it.indentColumn == 0 && it.toBottomOfEndLine })
    }
}
