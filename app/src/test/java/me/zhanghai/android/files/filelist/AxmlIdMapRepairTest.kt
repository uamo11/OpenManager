/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** a347: Quick edit of a protected APK whose manifest has more resource ids than strings. */
class AxmlIdMapRepairTest {

    private val manifest = """
        <?xml version="1.0" encoding="utf-8"?>
        <manifest xmlns:android="http://schemas.android.com/apk/res/android"
            package="com.example.protected" android:versionCode="7" android:versionName="1.0">
            <uses-sdk android:minSdkVersion="21" android:targetSdkVersion="34" />
            <application android:label="Protected" android:debuggable="false" />
        </manifest>
    """.trimIndent()

    /** The compiled manifest with [extra] more ids in its resource map than strings in its pool. */
    private fun protectedManifest(extra: Int): ByteArray {
        val bytes = XmlCompiler.compile(manifest, XmlCompiler.loadTable(null as ByteArray?))
        val le = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = le.getShort(2).toInt() and 0xFFFF
        var strings = 0
        while (pos < bytes.size) {
            val type = le.getShort(pos).toInt() and 0xFFFF
            val size = le.getInt(pos + 4)
            if (type == 0x0001) strings = le.getInt(pos + 8)
            if (type == 0x0180) {
                val ids = (size - 8) / 4
                val add = strings - ids + extra
                val out = ByteBuffer.allocate(bytes.size + add * 4).order(ByteOrder.LITTLE_ENDIAN)
                out.put(bytes, 0, pos + size)
                repeat(add) { out.putInt(0x0101ff00 + it) }
                out.put(bytes, pos + size, bytes.size - pos - size)
                out.putInt(4, bytes.size + add * 4)
                out.putInt(pos + 4, size + add * 4)
                return out.array()
            }
            pos += size
        }
        throw AssertionError("no resource map")
    }

    @Test
    fun aMapLongerThanThePoolIsRebuiltAndTheEditIsWritten() {
        val doc = AndroidManifestBlock.load(protectedManifest(extra = 3).inputStream())
        assertFalse(AxmlIdMapRepair.isConsistent(doc))
        assertTrue("dropped the orphan ids", AxmlIdMapRepair.repair(doc) >= 3)
        assertTrue(AxmlIdMapRepair.isConsistent(doc))
        doc.versionCode = 42
        doc.setApplicationLabel("Edited")
        doc.refresh()
        val again = AndroidManifestBlock.load(doc.bytes.inputStream())
        assertEquals(42, again.versionCode)
        assertEquals("com.example.protected", again.packageName)
        assertEquals("Edited", again.applicationLabelString)
        assertEquals(34, again.targetSdkVersion)
    }

    @Test
    fun aNormalManifestIsLeftAlone() {
        val bytes = XmlCompiler.compile(manifest, XmlCompiler.loadTable(null as ByteArray?))
        val doc = AndroidManifestBlock.load(bytes.inputStream())
        assertTrue(AxmlIdMapRepair.isConsistent(doc))
        assertEquals(-1, AxmlIdMapRepair.repair(doc))
    }
}
