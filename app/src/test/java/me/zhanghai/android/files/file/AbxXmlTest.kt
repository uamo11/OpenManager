/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.file

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class AbxXmlTest {

    /** A settings_ssaid.xml-like file written by hand, token by token, as BinaryXmlSerializer does. */
    private fun handWritten(): ByteArray {
        val buffer = ByteArrayOutputStream()
        val out = DataOutputStream(buffer)
        fun newString(s: String) { out.writeShort(0xFFFF); out.writeUTF(s) }
        out.write(byteArrayOf(0x41, 0x42, 0x58, 0x00))
        out.writeByte(0x10) // START_DOCUMENT | TYPE_NULL
        out.writeByte(0x32); newString("settings") // START_TAG | TYPE_STRING_INTERNED (pool 0)
        out.writeByte(0x6F); newString("version"); out.writeInt(-1) // ATTRIBUTE | TYPE_INT (pool 1)
        out.writeByte(0x32); newString("setting") // pool 2
        out.writeByte(0x6F); newString("id"); out.writeInt(5) // pool 3
        out.writeByte(0x2F); newString("name"); out.writeUTF("10123") // ATTRIBUTE | TYPE_STRING (pool 4)
        out.writeByte(0x2F); newString("value"); out.writeUTF("0123456789abcdef") // pool 5
        out.writeByte(0x3F); newString("package"); newString("com.example") // interned value (pool 6, 7)
        out.writeByte(0x4F); newString("key"); out.writeShort(2); out.write(byteArrayOf(0x0A, 0xFF.toByte())) // hex bytes (pool 8)
        out.writeByte(0xCF); newString("defaultSysSet") // TYPE_BOOLEAN_TRUE (pool 9)
        out.writeByte(0x33); out.writeShort(2) // END_TAG "setting" by pool index
        out.writeByte(0x32); out.writeShort(2) // a second <setting>, all names from the pool
        out.writeByte(0x2F); out.writeShort(4); out.writeUTF("userkey")
        out.writeByte(0x3F); out.writeShort(6); out.writeShort(7)
        out.writeByte(0xDF); out.writeShort(9) // TYPE_BOOLEAN_FALSE
        out.writeByte(0x33); out.writeShort(2)
        out.writeByte(0x33); out.writeShort(0) // END_TAG "settings"
        out.writeByte(0x11) // END_DOCUMENT | TYPE_NULL
        return buffer.toByteArray()
    }

    @Test
    fun readsEveryValueType() {
        val doc = AbxXml.parse(handWritten())
        val root = doc.root!!
        assertEquals("settings", root.name)
        assertEquals(-1, root.attribute("version")!!.value)
        val settings = root.elements("setting")
        assertEquals(2, settings.size)
        assertEquals("10123", settings[0].attribute("name")!!.text)
        assertEquals("0123456789abcdef", settings[0].attribute("value")!!.text)
        assertEquals("com.example", settings[0].attribute("package")!!.text)
        assertEquals("0AFF", settings[0].attribute("key")!!.text)
        assertEquals("true", settings[0].attribute("defaultSysSet")!!.text)
        assertEquals("userkey", settings[1].attribute("name")!!.text)
        assertEquals("false", settings[1].attribute("defaultSysSet")!!.text)
    }

    @Test
    fun printsIndentedXml() {
        val xml = AbxXml.decodeToXml(handWritten())
        assertTrue(xml, xml.contains("<settings version=\"-1\">\n"))
        assertTrue(xml, xml.contains(
            "    <setting id=\"5\" name=\"10123\" value=\"0123456789abcdef\" package=\"com.example\" " +
                "key=\"0AFF\" defaultSysSet=\"true\" />\n"
        ))
        assertTrue(xml, xml.endsWith("</settings>\n"))
    }

    @Test
    fun writesTheSameBytesBack() {
        val original = handWritten()
        assertArrayEquals(original, AbxXml.write(AbxXml.parse(original)))
    }

    @Test
    fun textCommentsAndEscaping() {
        val doc = AbxXml.Document(mutableListOf(AbxXml.Element("a").apply {
            attributes += AbxXml.Attribute("q", AbxXml.TYPE_STRING, "x<\"&>")
            children += AbxXml.Other(4, AbxXml.TYPE_STRING, "1 < 2")
        }))
        val bytes = AbxXml.write(doc)
        assertTrue(AbxXml.isAbx(bytes))
        assertEquals(
            "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\n<a q=\"x&lt;&quot;&amp;&gt;\">1 &lt; 2</a>\n",
            AbxXml.decodeToXml(bytes)
        )
        assertArrayEquals(bytes, AbxXml.write(AbxXml.parse(bytes)))
    }

    @Test
    fun emojiAndNulAsArtWritesThem() {
        val text = "a\u0000ñ€😀"
        val doc = AbxXml.Document(mutableListOf(AbxXml.Element("e").apply {
            attributes += AbxXml.Attribute("v", AbxXml.TYPE_STRING, text)
        }))
        val bytes = AbxXml.write(doc)
        // a, C0 80, C3 B1, E2 82 AC, F0 9F 98 80: 12 bytes after the u16 length.
        val expected = byteArrayOf(0, 12, 0x61, 0xC0.toByte(), 0x80.toByte(), 0xC3.toByte(), 0xB1.toByte(),
            0xE2.toByte(), 0x82.toByte(), 0xAC.toByte(), 0xF0.toByte(), 0x9F.toByte(), 0x98.toByte(), 0x80.toByte())
        val at = (0..bytes.size - expected.size).first { i -> expected.indices.all { bytes[i + it] == expected[it] } }
        assertTrue(at > 0)
        assertEquals(text, AbxXml.parse(bytes).root!!.attribute("v")!!.text)
    }

    @Test
    fun rejectsOtherFiles() {
        assertFalse(AbxXml.isAbx("<?xml".toByteArray()))
        assertFalse(AbxXml.isAbx(byteArrayOf(0x41, 0x42)))
        val broken = handWritten().copyOf(40)
        assertTrue(runCatching { AbxXml.parse(broken) }.isFailure)
    }
}
