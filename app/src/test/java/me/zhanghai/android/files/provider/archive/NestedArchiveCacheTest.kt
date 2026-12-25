/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream

class NestedArchiveCacheTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val bytes = ByteArray(300_000) { it.toByte() }
    private var opened = 0

    private fun copy(name: String, space: Long = Long.MAX_VALUE, max: Long = 1_000_000): File? =
        NestedArchiveCache.getOrCopy(folder.root, name, bytes.size.toLong(), { space }, max) {
            opened++
            bytes.inputStream()
        }

    @Test
    fun itIsUnpackedOnce() {
        assertArrayEquals(bytes, copy("a")!!.readBytes())
        assertArrayEquals(bytes, copy("a")!!.readBytes())
        assertEquals(1, opened)
    }

    @Test
    fun theOldestCopiesMakeRoom() {
        for ((index, name) in listOf("a", "b", "c").withIndex()) {
            copy(name)!!.setLastModified(1_000L * (index + 1))
        }
        copy("d")
        assertEquals(setOf("b", "c", "d"), folder.root.list()!!.toSet())
    }

    @Test
    fun aFullPhoneGetsNoCopy() {
        assertNull(copy("a", space = 1_000_000))
        assertEquals(0, opened)
        assertEquals(0, folder.root.list()!!.size)
    }

    @Test
    fun nothingIsLeftWhenItFails() {
        val failing = object : InputStream() {
            private var left = 200_000
            override fun read(): Int = if (left-- > 0) 1 else throw IOException("damaged")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0) throw IOException("damaged")
                left -= len
                return len
            }
        }
        val result = runCatching {
            NestedArchiveCache.getOrCopy(folder.root, "a", 300_000, { Long.MAX_VALUE }) { failing }
        }
        assertTrue(result.isFailure)
        assertEquals(0, folder.root.list()!!.size)
    }

    @Test
    fun aChangedArchiveIsAnotherCopy() {
        val key = NestedArchiveCache.key("archive:/x.zip?/base.apk", 10, 20)
        assertEquals(key, NestedArchiveCache.key("archive:/x.zip?/base.apk", 10, 20))
        assertNotEquals(key, NestedArchiveCache.key("archive:/x.zip?/base.apk", 10, 21))
        val name = NestedArchiveCache.fileName(key, "a b/../ñ.tar.gz")
        assertTrue(name.startsWith("$key-") && name.endsWith(".tar.gz"))
        assertFalse(name.contains('/'))
    }
}
