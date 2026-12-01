/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

/**
 * Computes vertical indentation guide blocks ([BlockRange]) in a single O(N) pass over text,
 * matching line splitting of `OmCodeLanguage` (`\n`, `\r\n`, or lone `\r`).
 */
object CodeIndentBlocks {

    data class BlockRange(
        val startLine: Int,
        val endLine: Int,
        val indentColumn: Int,
        val toBottomOfEndLine: Boolean
    )

    fun compute(
        text: CharSequence,
        tabWidth: Int = OmCodeLanguage.INDENT,
        maxBlocks: Int = 8192
    ): List<BlockRange> {
        val len = text.length
        if (len == 0 || maxBlocks <= 0) return emptyList()

        val result = ArrayList<BlockRange>(minOf(128, maxBlocks))
        var stackCap = 64
        var stackLine = IntArray(stackCap)
        var stackIndent = IntArray(stackCap)
        var stackSize = 0

        fun push(line: Int, indent: Int) {
            if (stackSize == stackCap) {
                stackCap *= 2
                stackLine = stackLine.copyOf(stackCap)
                stackIndent = stackIndent.copyOf(stackCap)
            }
            stackLine[stackSize] = line
            stackIndent[stackSize] = indent
            stackSize++
        }

        var line = 0
        var i = 0
        var hasPrev = false
        var prevLine = 0
        var prevIndent = 0

        while (true) {
            var indent = 0
            var isBlank = true
            while (i < len) {
                val c = text[i]
                if (c == '\n') {
                    i++
                    break
                } else if (c == '\r') {
                    i++
                    if (i < len && text[i] == '\n') i++
                    break
                } else if (isBlank) {
                    when (c) {
                        ' ' -> indent++
                        '\t' -> indent += tabWidth
                        else -> isBlank = false
                    }
                }
                i++
            }

            if (!isBlank) {
                if (hasPrev) {
                    if (indent > prevIndent) {
                        push(prevLine, prevIndent)
                    } else if (indent < prevIndent) {
                        while (stackSize > 0 && stackIndent[stackSize - 1] >= indent) {
                            stackSize--
                            val sLine = stackLine[stackSize]
                            val sIndent = stackIndent[stackSize]
                            if (result.size < maxBlocks) {
                                if (sIndent == indent) {
                                    if (line > sLine) {
                                        result.add(BlockRange(sLine, line, sIndent, toBottomOfEndLine = false))
                                    }
                                } else if (prevLine > sLine) {
                                    result.add(BlockRange(sLine, prevLine, sIndent, toBottomOfEndLine = true))
                                }
                            }
                        }
                    }
                }
                prevLine = line
                prevIndent = indent
                hasPrev = true
            }

            if (i >= len) break
            line++
        }

        if (hasPrev) {
            while (stackSize > 0) {
                stackSize--
                val sLine = stackLine[stackSize]
                val sIndent = stackIndent[stackSize]
                if (prevLine > sLine && result.size < maxBlocks) {
                    result.add(BlockRange(sLine, prevLine, sIndent, toBottomOfEndLine = true))
                }
            }
        }
        return result
    }
}
