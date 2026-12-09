/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import me.zhanghai.android.files.file.AxmlDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/**
 * Protected manifests (a370, a377, a385, Valknut_077) that Android accepts: attribute names
 * blanked in the string pool (only the resource ids say what they are), padding before the
 * attributes, longer attribute records and a longer tag header.
 */
class ProtectedManifestTest {

    private val manifest = """
        <?xml version="1.0" encoding="utf-8"?>
        <manifest xmlns:android="http://schemas.android.com/apk/res/android"
            android:versionCode="15" android:versionName="3.0" package="com.example.prot">
            <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="33" />
            <application android:label="Prot" android:debuggable="true">
                <activity android:name=".MainActivity" android:exported="true">
                    <intent-filter>
                        <action android:name="android.intent.action.MAIN" />
                    </intent-filter>
                </activity>
            </application>
        </manifest>
    """.trimIndent()

    private fun compiled(): ByteArray {
        val dir = Files.createTempDirectory("prot").toFile()
        try {
            return XmlCompiler.compile(manifest, XmlCompiler.loadTable(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun le(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    /** Every start tag rewritten with [trick]; the file stays valid for Android. */
    private fun protect(input: ByteArray, trick: String): ByteArray {
        val src = le(input)
        val out = ByteArrayOutputStream()
        out.write(input, 0, 8)
        var pos = 8
        while (pos < input.size) {
            val type = src.getShort(pos).toInt() and 0xFFFF
            val size = src.getInt(pos + 4)
            val chunk = input.copyOfRange(pos, pos + size)
            if (type == 0x0102) {
                val c = le(chunk)
                val attrStart = c.getShort(24).toInt() and 0xFFFF
                val attrSize = c.getShort(26).toInt() and 0xFFFF
                val count = c.getShort(28).toInt() and 0xFFFF
                val ext = chunk.copyOfRange(16, 36)
                val attrs = (0 until count).map { i ->
                    val at = 16 + attrStart + i * attrSize
                    chunk.copyOfRange(at, at + 20)
                }
                val body = ByteArrayOutputStream()
                var header = chunk.copyOfRange(0, 16)
                when (trick) {
                    "pad" -> {
                        le(ext).putShort(8, 24)
                        body.write(ext); body.write(byteArrayOf(1, 2, 3, 4)); attrs.forEach { body.write(it) }
                    }
                    "wide" -> {
                        le(ext).putShort(10, 24)
                        body.write(ext); attrs.forEach { body.write(it); body.write(ByteArray(4)) }
                    }
                    "header" -> {
                        header = header + byteArrayOf(9, 9, 9, 9)
                        le(header).putShort(2, 20)
                        body.write(ext); attrs.forEach { body.write(it) }
                    }
                }
                val tag = header + body.toByteArray()
                le(tag).putInt(4, tag.size)
                out.write(tag)
            } else {
                out.write(chunk)
            }
            pos += size
        }
        val bytes = out.toByteArray()
        le(bytes).putInt(4, bytes.size)
        return bytes
    }

    /** The attribute-name strings (the ones with resource ids) overwritten with junk. */
    private fun blankAttributeNames(input: ByteArray): ByteArray {
        val bytes = input.copyOf()
        val b = le(bytes)
        var pos = 8
        var pool = -1
        var ids = 0
        while (pos < bytes.size) {
            val type = b.getShort(pos).toInt() and 0xFFFF
            val headerSize = b.getShort(pos + 2).toInt() and 0xFFFF
            val size = b.getInt(pos + 4)
            if (type == 0x0001) pool = pos
            if (type == 0x0180) ids = (size - headerSize) / 4
            pos += size
        }
        val utf8 = b.getInt(pool + 16) and 0x100 != 0
        val stringsStart = pool + b.getInt(pool + 20)
        for (i in 0 until ids) {
            var p = stringsStart + b.getInt(pool + 28 + 4 * i)
            if (utf8) {
                p += if (bytes[p].toInt() and 0x80 != 0) 2 else 1
                val len = bytes[p].toInt() and 0x7F
                p += 1
                for (k in 0 until len) bytes[p + k] = '?'.code.toByte()
            } else {
                val len = b.getShort(p).toInt() and 0x7FFF
                for (k in 0 until len) b.putShort(p + 2 + 2 * k, '?'.code.toShort())
            }
        }
        return bytes
    }

    /** Android's check (ResXMLTree::validateNode), which apksig makes too. */
    private fun attributesFit(bytes: ByteArray): Boolean {
        val b = le(bytes)
        var pos = 8
        while (pos < bytes.size) {
            val type = b.getShort(pos).toInt() and 0xFFFF
            val headerSize = b.getShort(pos + 2).toInt() and 0xFFFF
            val size = b.getInt(pos + 4)
            if (type == 0x0102) {
                val start = b.getShort(pos + headerSize + 8).toInt() and 0xFFFF
                val attrSize = b.getShort(pos + headerSize + 10).toInt() and 0xFFFF
                val count = b.getShort(pos + headerSize + 12).toInt() and 0xFFFF
                if (start + attrSize * count > size - headerSize) return false
            }
            pos += size
        }
        return true
    }

    @Test
    fun protectedManifestsDecodeLikeThePlainOne() {
        val plain = compiled()
        val expected = AxmlDecoder.decode(plain)
        assertTrue(expected, expected.contains("android:versionCode=\"15\""))
        for (trick in listOf("pad", "wide", "header")) {
            val protectedBytes = protect(blankAttributeNames(plain), trick)
            assertTrue(trick, attributesFit(protectedBytes))
            val text = AxmlDecoder.decode(protectedBytes)
            for (part in listOf(
                "android:versionCode=\"15\"", "android:versionName=\"3.0\"", "package=\"com.example.prot\"",
                "android:minSdkVersion=\"24\"", "android:debuggable=\"true\"",
                "android:name=\"android.intent.action.MAIN\""
            )) {
                assertTrue("$trick: $part in\n$text", text.contains(part))
            }
            assertFalse("$trick: junk names in\n$text", text.contains("??"))
            // The decoded text compiles again (a377: "name expected" on the garbled one).
            val dir = Files.createTempDirectory("prot").toFile()
            try {
                assertTrue(AxmlDecoder.isAxml(XmlCompiler.compile(text, XmlCompiler.loadTable(dir))))
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun quickEditOfAProtectedManifestWritesValidAttributes() {
        for (trick in listOf("pad", "wide", "header")) {
            val protectedBytes = protect(compiled(), trick)
            val block = AndroidManifestBlock.load(protectedBytes.inputStream())
            AxmlIdMapRepair.repairQuietly(block)
            block.versionName = "3.0-om"
            block.refreshFull()
            val written = block.bytes
            assertTrue("$trick: attributes past the end of their tag", attributesFit(written))
            val back = AndroidManifestBlock.load(written.inputStream())
            assertEquals(trick, "3.0-om", back.versionName)
            assertEquals(trick, 24, back.minSdkVersion)
            assertEquals(trick, "com.example.prot", back.packageName)
        }
    }
}
