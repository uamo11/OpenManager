/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

/** Finds the web address under a tap in the terminal, also when it takes several lines. */
internal object TerminalLinks {
    private const val MAX_LINES = 30
    /** Programs that draw their own screen leave a margin at the end of the line. */
    private const val MARGIN = 3
    private val LINK = Regex("https?://[^\\s\"'<>`│┃|]+")

    /**
     * [lineAt] gives the text of a row, or null outside the screen. The rows above and below that
     * are full are the same address, cut by the width.
     */
    fun linkAt(row: Int, column: Int, columns: Int, lineAt: (Int) -> String?): String? {
        val tapped = lineAt(row)?.trimEnd() ?: return null
        if (column >= tapped.length || tapped[column].isWhitespace()) return null
        val text = StringBuilder(tapped)
        var tap = column
        var current = tapped
        var above = row
        while (row - above < MAX_LINES) {
            val previous = lineAt(above - 1)?.trimEnd() ?: break
            if (!continues(previous, current, columns)) break
            val margin = current.length - current.trimStart().length
            text.delete(0, margin)
            text.insert(0, previous)
            tap += previous.length - margin
            current = previous
            above--
        }
        current = tapped
        var below = row
        while (below - row < MAX_LINES) {
            val next = lineAt(below + 1)?.trimEnd() ?: break
            if (!continues(current, next, columns)) break
            text.append(next.trimStart())
            current = next
            below++
        }
        val match = LINK.findAll(text).firstOrNull { tap in it.range } ?: return null
        // The end of a sentence is not part of it, but "…/Rust_(language)" is whole.
        var link = match.value.trimEnd('.', ',', ';', ':', '!', '?')
        while (link.endsWith(')') && link.count { it == ')' } > link.count { it == '(' }) link = link.dropLast(1)
        return link
    }

    private fun continues(line: String, next: String, columns: Int): Boolean {
        val start = next.trimStart()
        return line.length >= columns - MARGIN && start.isNotEmpty() && isLinkChar(line.last()) && isLinkChar(start.first())
    }

    private fun isLinkChar(char: Char): Boolean = char.code in 0x21..0x7E && char !in "\"'<>`|"
}
