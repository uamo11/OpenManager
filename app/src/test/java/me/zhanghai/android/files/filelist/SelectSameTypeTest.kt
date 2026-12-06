/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** "Select same type" in the selection menu (user request, a330): what counts as one type. */
class SelectSameTypeTest {

    @Test
    fun extensionsCompareWithoutCaseAndFoldersAreOneType() {
        assertEquals(FileListAdapter.sameTypeKey("a.PNG", false), FileListAdapter.sameTypeKey("b.png", false))
        assertEquals("apk", FileListAdapter.sameTypeKey("app.v2.APK", false))
        assertNotEquals(FileListAdapter.sameTypeKey("a.png", false), FileListAdapter.sameTypeKey("a.jpg", false))
        assertEquals("/", FileListAdapter.sameTypeKey("photos.png", true))
        assertNotEquals(FileListAdapter.sameTypeKey("x", true), FileListAdapter.sameTypeKey("x", false))
        // No extension, a hidden file and a trailing dot are "no extension".
        assertEquals("", FileListAdapter.sameTypeKey("Makefile", false))
        assertEquals("", FileListAdapter.sameTypeKey(".bashrc", false))
        assertEquals("", FileListAdapter.sameTypeKey("name.", false))
    }

    @Test
    fun menuOffersItBeforeInvertSelection() {
        val source = (java.io.File("src/main/java").takeIf { it.isDirectory } ?: java.io.File("app/src/main/java"))
            .resolve("me/zhanghai/android/files/filelist/FileListActivity.kt").readText()
        val same = source.indexOf("R.string.om_menu_select_same_type")
        val invert = source.indexOf("add(0, 4, 0, getString(R.string.om_menu_invert_selection))")
        assert(same in 1 until invert)
        assert(source.contains("activeFragment.selectSameType()"))
    }
}
