/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import me.zhanghai.android.files.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The app icon styles (3.0.2): Classic, 3D and Modern for the side bar and the bars. */
class UiIconStylesTest {

    @Test
    fun styleValuesAreReadSafely() {
        assertEquals(UiIconStyles.CLASSIC, UiIconStyles.parse(null))
        assertEquals(UiIconStyles.CLASSIC, UiIconStyles.parse("9"))
        assertEquals(UiIconStyles.THREE_D, UiIconStyles.parse("1"))
        assertEquals(UiIconStyles.MODERN, UiIconStyles.parse(" 2 "))
    }

    @Test
    fun everySideBarRowHasItsOwnColor() {
        val rows = intArrayOf(
            R.id.drawerItemRoot, R.id.drawerItemInternal, R.id.drawerItemDownloads, R.id.drawerItemAndroidData,
            R.id.drawerItemAddStorage, R.id.drawerItemApktool, R.id.drawerItemInstalledApps,
            R.id.drawerItemRunningApps, R.id.drawerItemTextEditor, R.id.drawerItemTerminal,
            R.id.drawerItemConnections, R.id.drawerItemRecycleBin
        )
        val colors = rows.map { UiIconStyles.drawerColor(it) }
        assertEquals("two rows share a color", colors.size, colors.toSet().size)
        colors.forEach { assertEquals("not opaque", 0xFF, it ushr 24) }
    }

    @Test
    fun previewIconsWorkOnAndroid6AndThe3dOneHasItsGradientFromAndroid7() {
        val res = File("src/main/res").takeIf { it.isDirectory } ?: File("app/src/main/res")
        for (name in listOf("ui_style_classic", "ui_style_3d", "ui_style_modern")) {
            val text = File(res, "drawable/$name.xml").readText()
            assertFalse("$name has a gradient in drawable/ (needs API 24)", text.contains("aapt:attr"))
        }
        assertTrue(File(res, "drawable-v24/ui_style_3d.xml").readText().contains("<gradient"))
    }
}
