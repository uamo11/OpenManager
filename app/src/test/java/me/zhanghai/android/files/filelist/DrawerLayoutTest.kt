/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The side bar: one row per tool (the owner did not want a grid of circles), About and Exit
 *  pinned at the bottom so Exit always shows. */
class DrawerLayoutTest {

    private val main = File("src/main").takeIf { it.isDirectory } ?: File("app/src/main")
    private val layout = File(main, "res/layout/file_list_activity.xml").readText()
    private val activity =
        File(main, "java/me/zhanghai/android/files/filelist/FileListActivity.kt").readText()

    @Test
    fun toolsAreFullRowsInTheScrollingList() {
        assertFalse("no grid of tiles", layout.contains("<GridLayout"))
        val scroll = layout.substringAfter("@+id/drawerScrollView").substringBefore("@+id/drawerFooter\"")
        for (id in listOf(
            "drawerItemApktool", "drawerItemInstalledApps", "drawerItemRunningApps",
            "drawerItemTextEditor", "drawerItemTerminal", "drawerItemConnections",
            "drawerItemRecycleBin"
        )) {
            val row = scroll.substringAfter("@+id/$id\"").substringBefore("</LinearLayout>")
            assertTrue("$id is a full-width row", row.contains("android:layout_width=\"match_parent\""))
        }
    }

    @Test
    fun aboutAndExitArePinnedBelowTheScrollingList() {
        val scroll = layout.substringAfter("@+id/drawerScrollView").substringBefore("@+id/drawerFooter\"")
        val footer = layout.substringAfter("@+id/drawerFooter\"")
        for (id in listOf("drawerItemAbout", "drawerItemExit")) {
            assertFalse("$id no longer scrolls away", scroll.contains("@+id/$id\""))
            assertTrue("$id is in the pinned footer", footer.contains("@+id/$id\""))
        }
        // The footer, not the list, keeps clear of the navigation bar.
        assertTrue(activity.contains("R.id.drawerFooter)?.updatePadding("))
    }

    /**
     * The owner: never shrink the side bar's icons or text below a readable size. v3.5.0 made
     * rows 40 dp, badges 32 dp and headers smaller when bookmarks did not fit; now the sections
     * fold instead.
     */
    @Test
    fun rowsAndTextKeepAReadableSize() {
        val drawer = layout.substringAfter("@+id/navigationDrawerView")
        val item = File(main, "res/layout/drawer_custom_storage_item.xml").readText()
        for (text in listOf(drawer, item)) {
            for (size in Regex("""android:textSize="([0-9.]+)sp"""").findAll(text).map { it.groupValues[1].toFloat() }) {
                assertTrue("text of ${size}sp in the side bar", size >= 11.5f)
            }
            for (badge in Regex("""<FrameLayout\s+android:layout_width="(\d+)dp"""").findAll(text)) {
                assertTrue("icon badge of ${badge.groupValues[1]}dp", badge.groupValues[1].toInt() >= 36)
            }
        }
        // Titles (white in the layout) are 14.5 sp.
        val titles = Regex("""android:textColor="#FFFFFF"\s+android:textSize="([0-9.]+)sp"""").findAll(drawer)
            .map { it.groupValues[1].toFloat() }.toList()
        assertTrue(titles.size >= 10)
        for (size in titles.drop(1)) assertTrue("row title of ${size}sp", size >= 14f)
        for (row in Regex("""android:layout_height="(\d+)dp"""").findAll(drawer.substringAfter("@+id/drawerScrollView"))) {
            val dp = row.groupValues[1].toInt()
            assertFalse("a 40 dp row", dp == 40)
        }
        assertFalse("no compact mode", activity.contains("setDrawerCompact"))
        assertFalse("no bookmarks box squeezed", layout.contains("drawerBookmarksScroll"))
    }

    @Test
    fun sectionsFoldUnderTheirHeaders() {
        for ((header, content) in listOf(
            "tvDrawerLocalHeader" to "drawerSectionLocal",
            "tvDrawerBookmarksHeader" to "layoutDrawerBookmarks",
            "tvDrawerToolsHeader" to "drawerSectionTools"
        )) {
            assertTrue(layout.contains("@+id/$header\""))
            assertTrue(layout.contains("@+id/$content\""))
            assertTrue(activity.contains("R.id.$header, R.id.$content"))
        }
        // The list keeps its own height when short, so the footer follows it (no gap above it).
        assertTrue(layout.contains("@+id/drawerBottomSpace"))
        assertFalse(layout.substringAfter("@+id/drawerScrollView").substringBefore(">").contains("fillViewport"))
    }

    @Test
    fun settingsIsOnlyTheHeaderGear() {
        assertFalse(layout.contains("@+id/drawerItemSettings"))
        assertTrue(layout.contains("@+id/btnDrawerSettings"))
        assertFalse(activity.contains("R.id.drawerItemSettings"))
    }

    /**
     * As MT Manager: "Manage tools" ticks the tools kept in the side bar, the others are under
     * "More tools", the last row of Tools (holding it opens "Manage tools").
     */
    @Test
    fun untickedToolsMoveToMoreTools() {
        val tools = layout.substringAfter("@+id/drawerSectionTools\"").substringBefore("@+id/drawerFooter\"")
        assertTrue("More tools is a row of Tools", tools.contains("@+id/drawerItemMoreTools\""))
        assertTrue(
            "More tools is the last row",
            tools.indexOf("@+id/drawerItemMoreTools\"") > tools.indexOf("@+id/drawerItemRecycleBin\"")
        )
        assertTrue(activity.contains("private fun showManageDrawerTools()"))
        assertTrue(activity.contains("private fun showMoreDrawerTools()"))
        assertTrue(activity.contains("KEY_DRAWER_HIDDEN_TOOLS = \"drawer_hidden_tools\""))
    }
}
