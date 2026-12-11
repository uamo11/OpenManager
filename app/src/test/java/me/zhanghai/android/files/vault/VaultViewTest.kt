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
    fun theThumbnailIsTakenThirtySecondsInOrFifteenInShortClips() {
        assertEquals(30_000L, VaultImporter.thumbnailTimesMs(10 * 60_000L).first())
        assertEquals(30_000L, VaultImporter.thumbnailTimesMs(60_000L).first())
        assertEquals(15_000L, VaultImporter.thumbnailTimesMs(45_000L).first())
        assertEquals(15_000L, VaultImporter.thumbnailTimesMs(20_000L).first())
        // An 8 s clip: a third of the way in, never past the end.
        assertEquals(listOf(2_666L, 4_000L), VaultImporter.thumbnailTimesMs(8_000L))
        // Every candidate lies inside the video, later moments in reserve for a black frame.
        for (d in listOf(1_000L, 19_999L, 20_000L, 59_999L, 60_000L, 3_600_000L)) {
            val times = VaultImporter.thumbnailTimesMs(d)
            assertEquals("candidates for $d", times.size >= 2, true)
            times.forEach { assertEquals("$it inside $d", it in 0 until d, true) }
        }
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
