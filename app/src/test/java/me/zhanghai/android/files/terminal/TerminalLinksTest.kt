/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 3.7.0: tapping an address in the terminal, such as the ones to sign in, offers to open it. */
class TerminalLinksTest {
    private fun link(row: Int, column: Int, columns: Int, vararg lines: String) =
        TerminalLinks.linkAt(row, column, columns) { lines.getOrNull(it) }

    @Test
    fun inTheMiddleOfAText() {
        val line = "See https://a.dev/x?b=1, or not"
        assertEquals("https://a.dev/x?b=1", link(0, 10, 80, line))
        assertNull(link(0, 1, 80, line))
        assertNull(link(0, 28, 80, line))
        assertNull(link(0, 70, 80, line))
        assertEquals("https://e.org/R_(l)", link(0, 9, 80, "(https://e.org/R_(l))."))
    }

    @Test
    fun cutInSeveralLines() {
        val lines = arrayOf("If not:", "https://acco", "unts.google.", "com/o?a=1   ", "", "Copy it")
        for (row in 1..3) assertEquals("https://accounts.google.com/o?a=1", link(row, 2, 12, *lines))
        assertNull(link(5, 2, 12, *lines))
    }

    @Test
    fun cutByAProgramWithMargins() {
        val lines = arrayOf("  https://a.de  ", "  v/login?x=ab  ", "  c             ", "  Done          ")
        assertEquals("https://a.dev/login?x=abc", link(0, 5, 16, *lines))
        assertEquals("https://a.dev/login?x=abc", link(1, 5, 16, *lines))
        assertEquals("https://a.dev/login?x=abc", link(2, 2, 16, *lines))
    }
}
