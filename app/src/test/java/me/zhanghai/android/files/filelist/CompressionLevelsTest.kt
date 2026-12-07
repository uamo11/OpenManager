/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import me.zhanghai.android.files.provider.archive.archiver.CompressionLevels
import me.zhanghai.android.libarchive.Archive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Compression levels of "Create archive" (Valknut_77 request). */
class CompressionLevelsTest {
    private val gb = 1024L * 1024 * 1024
    private val zip = Archive.FORMAT_ZIP
    private val none = Archive.FILTER_NONE

    @Test
    fun levelsMapToLibarchiveAndNormalKeepsTheDefault() {
        val levels = (0 until CompressionLevels.COUNT).map {
            CompressionLevels.libarchiveLevel(it, zip, none, 8 * gb)
        }
        assertEquals(listOf(0, 1, 3, CompressionLevels.LIBARCHIVE_DEFAULT, 8, 9), levels)
        assertTrue(CompressionLevels.options(zip, none, CompressionLevels.LIBARCHIVE_DEFAULT).isEmpty())
    }

    @Test
    fun lzmaUltraNeedsMemory() {
        val xz = Archive.FILTER_XZ
        val tar = Archive.FORMAT_TAR
        assertEquals(7, CompressionLevels.libarchiveLevel(CompressionLevels.ULTRA, tar, xz, 3 * gb))
        assertEquals(9, CompressionLevels.libarchiveLevel(CompressionLevels.ULTRA, tar, xz, 8 * gb))
        assertEquals(7, CompressionLevels.libarchiveLevel(CompressionLevels.MAXIMUM, Archive.FORMAT_7ZIP, none, 8 * gb))
    }

    @Test
    fun optionsTargetTheRightModule() {
        val store = CompressionLevels.options(zip, none, 0).single()
        assertEquals("zip" to "compression", store.module to store.key)
        assertEquals("store", store.value)
        val ultra = CompressionLevels.options(zip, none, 9).associate { it.key to it.value }
        assertEquals(mapOf("compression" to "deflate", "compression-level" to "9"), ultra)
        val xz = CompressionLevels.options(Archive.FORMAT_TAR, Archive.FILTER_XZ, 1).single()
        assertTrue(xz.filter)
        assertEquals("xz" to "1", xz.module to xz.value)
        assertEquals("store", CompressionLevels.options(Archive.FORMAT_7ZIP, none, 0).single().value)
    }
}
