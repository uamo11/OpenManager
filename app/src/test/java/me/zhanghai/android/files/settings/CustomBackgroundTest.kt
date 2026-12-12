/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Settings > Appearance > Background image (3.5.4): the picture is decoded small, cut to the
 * screen and blurred once; the main screen shows one static view of the result.
 */
class CustomBackgroundTest {
    private val main = File("src/main").takeIf { it.isDirectory } ?: File("app/src/main")

    @Test
    fun theSampleSizeStillCoversTheScreen() {
        // A landscape 12 MP photo for a 1080 x 2400 screen: half would be 1500 high, too short.
        assertEquals(1, CustomBackground.sampleSizeFor(4000, 3000, 1080, 2400))
        assertEquals(4, CustomBackground.sampleSizeFor(4320, 9600, 1080, 2400))
        assertEquals(4, CustomBackground.sampleSizeFor(8000, 12000, 1080, 2400))
        assertEquals(1, CustomBackground.sampleSizeFor(1080, 2400, 1080, 2400))
        assertEquals(1, CustomBackground.sampleSizeFor(640, 480, 1080, 2400))
    }

    @Test
    fun theCutIsTheMiddleWithTheScreensShape() {
        // Landscape photo: full height, the middle columns.
        assertArrayEquals(intArrayOf(1325, 0, 1350, 3000), CustomBackground.coverCrop(4000, 3000, 1080, 2400))
        // Taller than the screen: full width, the middle rows.
        assertArrayEquals(intArrayOf(0, 100, 1080, 2400), CustomBackground.coverCrop(1080, 2600, 1080, 2400))
        assertArrayEquals(intArrayOf(0, 0, 1080, 2400), CustomBackground.coverCrop(1080, 2400, 1080, 2400))
    }

    @Test
    fun theBlurSoftensAnEdgeAndKeepsAFlatColor() {
        val width = 41
        val height = 41
        val flat = IntArray(width * height) { 0xFF336699.toInt() }
        CustomBackground.boxBlur(flat, width, height, 5)
        assertTrue(flat.all { it == 0xFF336699.toInt() })

        // White on the left half, black on the right: the edge turns into a ramp, far pixels stay.
        val edge = IntArray(width * height) { if (it % width < 20) 0xFFFFFFFF.toInt() else 0xFF000000.toInt() }
        CustomBackground.boxBlur(edge, width, height, 3)
        fun blue(x: Int) = edge[20 * width + x] and 0xFF
        assertEquals(255, blue(0))
        assertEquals(0, blue(40))
        assertTrue("the edge is soft: ${blue(19)} ${blue(20)}", blue(19) in 129..254 && blue(20) in 1..126)
        assertTrue("a ramp", (0 until width - 1).all { blue(it) >= blue(it + 1) })
        assertTrue("still opaque", edge.all { (it ushr 24) == 0xFF })
    }

    @Test
    fun oneStaticViewBehindThePanelsAndTheSettingsToDriveIt() {
        val layout = File(main, "res/layout/file_list_activity.xml").readText()
        val image = layout.indexOf("@+id/customBackground")
        assertTrue("the background view is in the layout", image > 0)
        assertTrue("it is under the panels", image < layout.indexOf("@+id/activityRoot"))
        val settings = File(main, "res/xml/settings.xml").readText()
        for (key in listOf(
            "key_custom_background\"", CustomBackground.KEY_DIM, CustomBackground.KEY_BLUR, "key_custom_background_restore"
        )) {
            assertTrue("$key in Appearance", settings.contains("android:key=\"$key"))
        }
        val activity = File(main, "java/me/zhanghai/android/files/filelist/FileListActivity.kt").readText()
        // Loaded off the main thread, once per change: nothing recomputed while drawing.
        assertTrue(activity.contains("if (version == appliedBackgroundVersion) return"))
        assertTrue(activity.contains("CustomBackground.load(applicationContext, lowRam)"))
        val source = File(main, "java/me/zhanghai/android/files/settings/CustomBackground.kt").readText()
        assertTrue(source.contains("Bitmap.Config.RGB_565"))
        assertTrue(source.contains("WEBP_LOSSY"))
    }
}
