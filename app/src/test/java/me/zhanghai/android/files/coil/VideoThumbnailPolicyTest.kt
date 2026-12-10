/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class VideoThumbnailPolicyTest {
    private val day = VideoThumbnailPolicy.MIN_AGE_MS
    private val now = 1_800_000_000_000L

    @Test
    fun oldVideoInASmallFolderIsKept() {
        assertTrue(VideoThumbnailPolicy.shouldKeep(now - 3 * day, now, 12))
    }

    @Test
    fun newVideoStaysInMemoryOnly() {
        assertFalse(VideoThumbnailPolicy.shouldKeep(now - 60_000, now, 12))
        assertFalse(VideoThumbnailPolicy.shouldKeep(0, now, 12))
    }

    @Test
    fun bigVideoFolderStaysInMemoryOnly() {
        assertFalse(VideoThumbnailPolicy.shouldKeep(now - 3 * day, now, VideoThumbnailPolicy.MAX_VIDEOS_IN_FOLDER + 1))
    }

    @Test
    fun countsVideosByName() {
        val dir = Files.createTempDirectory("omthumb").toFile()
        try {
            for (name in listOf("a.mp4", "b.MKV", "c.jpg", "d.txt", ".mp4", "e.webm")) {
                java.io.File(dir, name).writeText("x")
            }
            assertEquals(3, VideoThumbnailPolicy.videosIn(dir, now))
            // Counted once a minute: a new file shows up after that.
            java.io.File(dir, "f.mov").writeText("x")
            assertEquals(3, VideoThumbnailPolicy.videosIn(dir, now + 1_000))
            assertEquals(4, VideoThumbnailPolicy.videosIn(dir, now + 61_000))
        } finally {
            dir.deleteRecursively()
        }
    }
}
