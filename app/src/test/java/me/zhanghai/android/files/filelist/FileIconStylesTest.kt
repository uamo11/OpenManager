/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.MimeTypeIcon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The three icon styles (3.0.0): every icon has its 3D and Paper version, safe on Android 6. */
class FileIconStylesTest {

    private fun res(): File =
        File("src/main/res").takeIf { it.isDirectory }
            ?: File("app/src/main/res").takeIf { it.isDirectory }
            ?: error("Could not locate app/src/main/res from ${File(".").absolutePath}")

    @Test
    fun everyFileTypeIconHasA3dAndAPaperVersion() {
        val classic = MimeTypeIcon.values().map { it.resourceId } +
            listOf(R.drawable.file_parent_directory_icon, R.drawable.ic_exec_elf_generic, R.drawable.file_directory_thumbnail)
        for (icon in classic) {
            assertTrue("no style row for $icon", icon in FileIconStyles.classicIcons)
            val three = FileIconStyles.styled(icon, FileIconStyles.THREE_D)
            val paper = FileIconStyles.styled(icon, FileIconStyles.PAPER)
            assertNotEquals(icon, three)
            assertNotEquals(icon, paper)
            assertNotEquals(three, paper)
            assertEquals(icon, FileIconStyles.styled(icon, FileIconStyles.CLASSIC))
            // A styled icon maps to itself (MimeType.iconRes is styled, the list styles it again).
            assertEquals(three, FileIconStyles.styled(three, FileIconStyles.THREE_D))
        }
        // Drawables the styles do not cover stay as they are.
        assertEquals(R.drawable.arrow_back_icon_white_24dp, FileIconStyles.styled(R.drawable.arrow_back_icon_white_24dp, FileIconStyles.PAPER))
    }

    @Test
    fun styleValuesAreReadSafely() {
        assertEquals(FileIconStyles.CLASSIC, FileIconStyles.parse(null))
        assertEquals(FileIconStyles.CLASSIC, FileIconStyles.parse("7"))
        assertEquals(FileIconStyles.CLASSIC, FileIconStyles.parse("x"))
        assertEquals(FileIconStyles.THREE_D, FileIconStyles.parse("1"))
        assertEquals(FileIconStyles.PAPER, FileIconStyles.parse("2"))
    }

    @Test
    fun backArrowHasTheStyleColorAndClassicKeepsTheTheme() {
        assertNull(FileIconStyles.backArrowColor(FileIconStyles.CLASSIC, lightToolbar = false))
        val amberDark = FileIconStyles.backArrowColor(FileIconStyles.THREE_D, lightToolbar = false)
        val amberLight = FileIconStyles.backArrowColor(FileIconStyles.THREE_D, lightToolbar = true)
        val tealDark = FileIconStyles.backArrowColor(FileIconStyles.PAPER, lightToolbar = false)
        assertNotEquals(amberDark, amberLight)
        assertNotEquals(amberDark, tealDark)
    }

    @Test
    fun generatedIconsWorkOnAndroid6AndHaveTheirGradientsFromAndroid7() {
        val res = res()
        val drawable = File(res, "drawable")
        val v24 = File(res, "drawable-v24")
        val styled = drawable.listFiles { f -> f.name.startsWith("file3d_") || f.name.startsWith("filepaper_") }!!
        assertTrue("generated icons missing: ${styled.size}", styled.size >= 58)
        for (file in styled) {
            val text = file.readText()
            // minSdk 23: no gradients (aapt:attr) in drawable/, they need API 24.
            assertFalse("${file.name} has a gradient in drawable/", text.contains("aapt:attr"))
            assertTrue(file.name, text.contains("<vector") && text.trimEnd().endsWith("</vector>"))
            assertEquals("${file.name}: unbalanced groups", Regex("<group").findAll(text).count(), Regex("</group>").findAll(text).count())
            for (path in Regex("pathData=\"([^\"]*)\"").findAll(text)) {
                assertTrue("${file.name}: bad path ${path.groupValues[1]}", Regex("^[MmLlHhVvCcSsQqTtAaZz0-9.,\\- ]+$").matches(path.groupValues[1]))
            }
            if (file.name.startsWith("file3d_")) {
                val withGradients = File(v24, file.name)
                assertTrue("${file.name} has no drawable-v24 version", withGradients.isFile)
                assertTrue("${file.name}: drawable-v24 has no gradient", withGradients.readText().contains("<gradient"))
            }
        }
    }
}
