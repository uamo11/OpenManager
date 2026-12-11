/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import me.zhanghai.android.files.file.AxmlDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * a548: Quick edit of an APK under NP Manager's newer protection stopped with "Offset 7077893 is
 * out of range 11556": its manifest's string pool declares more strings than its offset table
 * holds, so the table runs into the string data (which Android never reads as offsets).
 */
class ResChunkSanitizerTest {

    private val manifest = """
        <?xml version="1.0" encoding="utf-8"?>
        <manifest xmlns:android="http://schemas.android.com/apk/res/android"
            package="com.example.protected" android:versionCode="7" android:versionName="1.0">
            <uses-sdk android:minSdkVersion="21" android:targetSdkVersion="34" />
            <application android:label="Protected" android:debuggable="false" />
        </manifest>
    """.trimIndent()

    private fun compiled(): ByteArray =
        XmlCompiler.compile(manifest, XmlCompiler.loadTable(null as ByteArray?))

    /** Position of the manifest's string pool chunk. */
    private fun poolAt(bytes: ByteArray): Int {
        val le = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = le.getShort(2).toInt() and 0xFFFF
        while (pos < bytes.size) {
            if ((le.getShort(pos).toInt() and 0xFFFF) == 0x0001) return pos
            pos += le.getInt(pos + 4)
        }
        throw AssertionError("no string pool")
    }

    /** The compiled manifest with its string count raised by [extra], the table left as it is. */
    private fun protectedManifest(extra: Int): ByteArray {
        val bytes = compiled()
        val le = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val pool = poolAt(bytes)
        le.putInt(pool + 8, le.getInt(pool + 8) + extra)
        return bytes
    }

    @Test
    fun aStringCountPastTheOffsetTableIsTrimmedAndTheManifestReads() {
        val bytes = protectedManifest(extra = 6)
        try {
            AndroidManifestBlock.load(bytes.inputStream())
            fail("ARSCLib read the protected manifest as it is; the test no longer reproduces a548")
        } catch (expected: Exception) {
        }
        val fixed = ResChunkSanitizer.sanitize(bytes)
        assertNotSame(bytes, fixed)
        val le = ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN)
        val pool = poolAt(fixed)
        val original = ByteBuffer.wrap(compiled()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(original.getInt(poolAt(compiled()) + 8), le.getInt(pool + 8))

        val doc = AndroidManifestBlock.load(fixed.inputStream())
        assertEquals("com.example.protected", doc.packageName)
        assertEquals(7, doc.versionCode)
        assertEquals("Protected", doc.applicationLabelString)
        // And quick edit writes it back.
        doc.versionCode = 42
        doc.refresh()
        val again = AndroidManifestBlock.load(doc.bytes.inputStream())
        assertEquals(42, again.versionCode)
        assertEquals(34, again.targetSdkVersion)
        // The viewer decodes it too.
        assertTrue(AxmlDecoder.decode(bytes).contains("com.example.protected"))
    }

    @Test
    fun anOffsetOutsideTheStringDataPointsAtTheFirstString() {
        val bytes = compiled()
        val le = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val pool = poolAt(bytes)
        val headerSize = le.getShort(pool + 2).toInt() and 0xFFFF
        val count = le.getInt(pool + 8)
        // Whatever the last string is, the file still reads (with the first string in its place).
        val unusedIndex = count - 1
        le.putInt(pool + headerSize + unusedIndex * 4, 7077893)
        val fixed = ResChunkSanitizer.sanitize(bytes)
        assertNotSame(bytes, fixed)
        val fixedLe = ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, fixedLe.getInt(pool + headerSize + unusedIndex * 4))
        assertEquals(count, fixedLe.getInt(pool + 8))
        AndroidManifestBlock.load(fixed.inputStream())
    }

    @Test
    fun aTotalSizePastTheFileIsTheFilesSize() {
        val bytes = compiled()
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(4, bytes.size + 4096)
        val fixed = ResChunkSanitizer.sanitize(bytes)
        assertEquals(bytes.size, ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN).getInt(4))
    }

    @Test
    fun aNormalFileIsLeftAlone() {
        val bytes = compiled()
        assertSame(bytes, ResChunkSanitizer.sanitize(bytes))
        val text = "<manifest/>".toByteArray()
        assertSame(text, ResChunkSanitizer.sanitize(text))
    }
}
