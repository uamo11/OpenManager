/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.4.8: thumbnails past the black opening, large thumbnails with a quality badge. */
class VaultViewTest {
    @Test
    fun theThumbnailIsTheFrameAtSixtySecondsOrTheStart() {
        // Owner's rule (3.5.3): 60 s in; a video of a minute or less, its start.
        assertEquals(listOf(60_000L, 0L), VaultImporter.thumbnailTimesMs(10 * 60_000L))
        assertEquals(listOf(60_000L, 0L), VaultImporter.thumbnailTimesMs(60_001L))
        assertEquals(listOf(0L), VaultImporter.thumbnailTimesMs(60_000L))
        assertEquals(listOf(0L), VaultImporter.thumbnailTimesMs(45_000L))
        assertEquals(listOf(0L), VaultImporter.thumbnailTimesMs(8_000L))
        // Unknown length: 60 s in, the start if the video is shorter.
        assertEquals(listOf(60_000L, 0L), VaultImporter.thumbnailTimesMs(0L))
    }

    @Test
    fun theThumbnailRuleIsKeptInTheMeta() {
        val meta = VaultMeta(name = "a.mp4", thumbRule = VaultImporter.THUMB_RULE)
        assertEquals(VaultImporter.THUMB_RULE, VaultMeta.parse(meta.toJson()).thumbRule)
        // Videos imported before 3.5.3 have no rule: their thumbnail is taken again.
        assertEquals(0, VaultMeta.parse("""{"name":"old.mp4"}""").thumbRule)
    }

    @Test
    fun thumbnailsAreSharpCutsOfTheMiddle() {
        // Rule 4 (3.8.2): 960×540, and 540×960 for a vertical video.
        assertEquals(4, VaultImporter.THUMB_RULE)
        assertEquals(960, VaultImporter.THUMB_WIDTH)
        assertEquals(540, VaultImporter.THUMB_HEIGHT)
        // A Short keeps its whole vertical picture.
        assertEquals(540 to 960, VaultImporter.decodeSizeFor(1080, 1920))
        assertEquals(540 to 960, VaultImporter.decodeSizeFor(720, 1280))
        // 4K landscape decodes at 540 high (not 33 MB), 1080p at 960×540; small ones whole.
        assertEquals(960 to 540, VaultImporter.decodeSizeFor(3840, 2160))
        assertEquals(960 to 540, VaultImporter.decodeSizeFor(1920, 1080))
        assertNull(VaultImporter.decodeSizeFor(360, 640))
        assertNull(VaultImporter.decodeSizeFor(640, 360))
        assertNull(VaultImporter.decodeSizeFor(0, 0))
        // The cut is the middle: 16:9, or 9:16 of a vertical frame (the same, turned).
        assertEquals(listOf(0, 0, 1920, 1080), VaultImporter.thumbCut(1920, 1080).toList())
        assertEquals(listOf(400, 0, 1440, 810), VaultImporter.thumbCut(2240, 810).toList())
        assertEquals(listOf(0, 218, 1000, 562), VaultImporter.thumbCut(1000, 999).toList())
        assertEquals(listOf(0, 0, 1080, 1920), VaultImporter.thumbCut(1080, 1920).toList())
        assertEquals(listOf(0, 400, 810, 1440), VaultImporter.thumbCut(810, 2240).toList())
        assertEquals(listOf(218, 0, 563, 1001), VaultImporter.thumbCut(1000, 1001).toList())
    }

    @Test
    fun aVideoRecordedWithThePhoneUprightIsAShort() {
        // Stored 1920×1080 and turned 90° (or 270°) by the player.
        for (rotation in listOf(90, 270)) {
            assertEquals(1080 to 1920, VaultImporter.shownSize(1920, 1080, rotation))
        }
        for (rotation in listOf(0, 180)) {
            assertEquals(1920 to 1080, VaultImporter.shownSize(1920, 1080, rotation))
        }
        assertTrue(VaultMeta(name = "short.mp4", width = 1080, height = 1920).isShort)
        assertFalse(VaultMeta(name = "film.mp4", width = 1920, height = 1080).isShort)
        assertFalse(VaultMeta(name = "square.mp4", width = 1080, height = 1080).isShort)
        assertFalse(VaultMeta(name = "unknown.mp4").isShort)
    }

    @Test
    fun theShortsRowShowsThatItGoesOn() {
        // 2.4 cells on a 360 dp phone, 3.4 on a 411 dp one, 6.4 on a tablet.
        assertEquals(450, VaultConfig.shortCellPx(1080, 360))
        assertEquals(317, VaultConfig.shortCellPx(1080, 411))
        assertEquals(250, VaultConfig.shortCellPx(1600, 800))
        assertTrue(VaultConfig.shortCellPx(300, 100) in 1..300)
    }

    @Test
    fun thumbnailsAreDecodedForTheCellNotBigger() {
        // A 960 px thumbnail is never decoded smaller than its cell: whole in a large cell or a
        // 540 px grid cell, halved for a 96 dp list row at 3× (288 px).
        assertEquals(1, VaultConfig.thumbSampleSize(960, 1080))
        assertEquals(1, VaultConfig.thumbSampleSize(960, 540))
        assertEquals(2, VaultConfig.thumbSampleSize(960, 288))
        assertEquals(4, VaultConfig.thumbSampleSize(960, 200))
        assertEquals(1, VaultConfig.thumbSampleSize(960, 0))
    }

    @Test
    fun theQualityBadgeComesFromTheShortSide() {
        assertEquals("4K", VaultConfig.qualityLabel(3840, 2160))
        assertEquals("4K", VaultConfig.qualityLabel(2160, 3840))
        assertEquals("8K", VaultConfig.qualityLabel(7680, 4320))
        assertEquals("2K", VaultConfig.qualityLabel(2560, 1440))
        assertEquals("FHD", VaultConfig.qualityLabel(1920, 1080))
        assertEquals("HD", VaultConfig.qualityLabel(1280, 720))
        assertEquals("SD", VaultConfig.qualityLabel(854, 480))
        assertNull(VaultConfig.qualityLabel(0, 0))
    }

    @Test
    fun theViewButtonCyclesListThumbnailsLarge() {
        assertEquals(VaultConfig.VIEW_GRID, VaultConfig.nextViewMode(VaultConfig.VIEW_LIST))
        assertEquals(VaultConfig.VIEW_LARGE, VaultConfig.nextViewMode(VaultConfig.VIEW_GRID))
        assertEquals(VaultConfig.VIEW_LIST, VaultConfig.nextViewMode(VaultConfig.VIEW_LARGE))
    }

    @Test
    fun theThumbnailCacheIsAShareOfTheHeap() {
        val mb = 1024L * 1024
        // About a sixth of the heap (15-20 %).
        val normal = VaultConfig.thumbCacheBytes(512 * mb, ultraRam = false).toLong()
        assertTrue(normal in (512 * mb * 15 / 100)..(512 * mb * 20 / 100))
        // Ultra RAM: much smaller, never past 8 MB.
        assertEquals(8 * mb, VaultConfig.thumbCacheBytes(512 * mb, ultraRam = true).toLong())
        assertTrue(VaultConfig.thumbCacheBytes(128 * mb, ultraRam = true) < VaultConfig.thumbCacheBytes(128 * mb, ultraRam = false))
        // A tiny heap still keeps a screenful.
        assertEquals(4 * mb, VaultConfig.thumbCacheBytes(16 * mb, ultraRam = true).toLong())
    }
}
