/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class EditorColorsTest {

    @Test
    fun hexColorsAreReadOpaque() {
        assertEquals(0xFF102030.toInt(), EditorColorsDialog.parse("#102030"))
        assertEquals(0xFF102030.toInt(), EditorColorsDialog.parse(" 102030 "))
        assertEquals(0xFFAABBCC.toInt(), EditorColorsDialog.parse("#abc"))
        assertEquals(0xFF61AFEF.toInt(), EditorColorsDialog.parse("#8061AFEF"))
        assertNull(EditorColorsDialog.parse("#12345"))
        assertNull(EditorColorsDialog.parse("red"))
        assertEquals("#102030", EditorColorsDialog.toHex(0xFF102030.toInt()))
    }

    @Test
    fun overridesReplaceOnlyTheirColors() {
        val theme = EditorTheme.ONE_DARK
        assertSame(theme, theme.withOverrides(emptyMap()))
        val custom = theme.withOverrides(
            mapOf("background" to 0x102030, "keyword" to 0xFF00FF00.toInt(), "current_line" to 0xFFFF0000.toInt())
        )
        assertEquals(theme.id, custom.id)
        assertEquals(0xFF102030.toInt(), custom.backgroundColor)
        assertEquals(0xFF00FF00.toInt(), custom.keywordColor)
        // Kept translucent so the text shows through the current line.
        assertEquals(0x33FF0000, custom.currentLineColor)
        assertEquals(theme.textColor, custom.textColor)
        assertEquals(theme.stringColor, custom.stringColor)
        assertEquals(0xFF102030.toInt(), EditorTheme.ColorRole.BACKGROUND.colorIn(custom))
    }
}
