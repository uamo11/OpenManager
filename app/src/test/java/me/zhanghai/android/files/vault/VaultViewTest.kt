/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
