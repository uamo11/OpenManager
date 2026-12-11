/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.arsc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ArscEngineTest {

    private fun createMinimalArscTable(strings: List<String>): ByteArray {
        val headerSize = 12
        // Package Count = 0
        val packageCount = 0

        val stringPoolBytes = buildMockStringPool(strings)
        val totalSize = headerSize + stringPoolBytes.size

        val bb = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(ArscEngine.RES_TABLE_TYPE)
        bb.putShort(headerSize.toShort())
        bb.putInt(totalSize)
        bb.putInt(packageCount)
        bb.put(stringPoolBytes)

        return bb.array()
    }

    private fun buildMockStringPool(strings: List<String>): ByteArray {
        val stringCount = strings.size
        val poolHeaderSize = 28
        val offsetsSize = stringCount * 4
        val stringsStart = poolHeaderSize + offsetsSize

        val dataStream = java.io.ByteArrayOutputStream()
        val offsets = IntArray(stringCount)

        for (i in 0 until stringCount) {
            offsets[i] = dataStream.size()
            val utf8 = strings[i].toByteArray(Charsets.UTF_8)
            dataStream.write(strings[i].length) // charLen
            dataStream.write(utf8.size) // byteLen
            dataStream.write(utf8)
            dataStream.write(0) // null
        }

        val raw = dataStream.toByteArray()
        val pad = (4 - (raw.size % 4)) % 4
        val paddedSize = raw.size + pad
        val totalPoolSize = stringsStart + paddedSize

        val bb = ByteBuffer.allocate(totalPoolSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(ArscEngine.RES_STRING_POOL_TYPE)
        bb.putShort(poolHeaderSize.toShort())
        bb.putInt(totalPoolSize)
        bb.putInt(stringCount)
        bb.putInt(0) // styleCount
        bb.putInt(ArscEngine.UTF8_FLAG)
        bb.putInt(stringsStart)
        bb.putInt(0) // stylesStart

        for (off in offsets) {
            bb.putInt(off)
        }
        bb.put(raw)
        for (p in 0 until pad) {
            bb.put(0.toByte())
        }

        return bb.array()
    }

    @Test
    fun testParseAndRebuildArsc() {
        val originalStrings = listOf("OpenManager", "app_name", "version_1.0", "settings")
        val arscBytes = createMinimalArscTable(originalStrings)

        val model = ArscEngine.parse(arscBytes)
        assertNotNull(model)
        assertEquals(4, model.strings.size)
        assertEquals("OpenManager", model.strings[0].value)
        assertEquals("app_name", model.strings[1].value)
        assertEquals("version_1.0", model.strings[2].value)
        assertEquals("settings", model.strings[3].value)

        // Modify strings
        val modified = listOf("OpenManager Pro", "app_name", "v2.0-mt", "settings")
        val rebuiltBytes = ArscEngine.rebuildWithModifiedStrings(arscBytes, modified)
        assertTrue(rebuiltBytes.size > 0)

        // Re-parse and verify
        val newModel = ArscEngine.parse(rebuiltBytes)
        assertEquals(4, newModel.strings.size)
        assertEquals("OpenManager Pro", newModel.strings[0].value)
        assertEquals("app_name", newModel.strings[1].value)
        assertEquals("v2.0-mt", newModel.strings[2].value)
        assertEquals("settings", newModel.strings[3].value)
    }

    /** A pool with one style on string 0: <b> (string 1) over chars 0..1. */
    private fun styledPool(strings: List<String>): ByteArray {
        val plain = buildMockStringPool(strings)
        val bb = ByteBuffer.wrap(plain).order(ByteOrder.LITTLE_ENDIAN)
        val stringsStart = bb.getInt(20) + 4
        val data = plain.copyOfRange(bb.getInt(20), plain.size)
        val style = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(1).putInt(0).putInt(1).putInt(-1).putInt(-1).putInt(-1).putInt(-1).array()
        val size = 28 + strings.size * 4 + 4 + data.size + style.size
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(ArscEngine.RES_STRING_POOL_TYPE); putShort(28); putInt(size)
            putInt(strings.size); putInt(1); putInt(ArscEngine.UTF8_FLAG)
            putInt(stringsStart); putInt(stringsStart + data.size)
            for (k in strings.indices) putInt(bb.getInt(28 + k * 4))
            putInt(0)
            put(data); put(style)
        }.array()
    }

    private fun packageChunk(): ByteArray {
        val types = buildMockStringPool(listOf("string"))
        val keys = buildMockStringPool(listOf("app_name", "count"))
        val configSize = 64
        val typeHeader = 20 + configSize
        val entries = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).apply {
            // app_name = string #0, count = 42
            putShort(8); putShort(0); putInt(0); putShort(8); put(0); put(0x03); putInt(0)
            putShort(8); putShort(0); putInt(1); putShort(8); put(0); put(0x10); putInt(42)
        }.array()
        val typeSize = typeHeader + 8 + entries.size
        val type = ByteBuffer.allocate(typeSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0201); putShort(typeHeader.toShort()); putInt(typeSize)
            put(1); put(0); putShort(0); putInt(2); putInt(typeHeader + 8)
            putInt(configSize); putInt(0); put('e'.code.toByte()); put('s'.code.toByte())
            position(typeHeader)
            putInt(0); putInt(16)
            put(entries)
        }.array()
        val size = 288 + types.size + keys.size + type.size
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(ArscEngine.RES_TABLE_PACKAGE_TYPE); putShort(288); putInt(size)
            putInt(0x7f)
            "com.example".forEach { putChar(it) }
            position(8 + 4 + 256)
            putInt(288); putInt(1); putInt(288 + types.size); putInt(2); putInt(0)
            put(types); put(keys); put(type)
        }.array()
    }

    @Test
    fun resourcesHaveTypesIdsAndValuesAndStylesSurviveSaving() {
        val pool = styledPool(listOf("Hola", "b"))
        val pkg = packageChunk()
        val size = 12 + pool.size + pkg.size
        val arsc = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(ArscEngine.RES_TABLE_TYPE); putShort(12); putInt(size); putInt(1)
            put(pool); put(pkg)
        }.array()

        val model = ArscEngine.parse(arsc)
        assertEquals(listOf("Hola", "b"), model.strings.map { it.value })
        assertEquals("com.example", model.packages.single().name)
        val (appName, count) = model.resources
        assertEquals("string", appName.type)
        assertEquals("app_name", appName.key)
        assertEquals(0x7f010000, appName.id)
        assertEquals(listOf(ArscValue("es", ArscEngine.TYPE_STRING, 0)), appName.values)
        assertEquals(0, appName.stringValues.single().data)
        assertEquals(0x7f010001, count.id)
        assertEquals("42", ArscEngine.formatValue(count.values.single(), listOf()))
        assertEquals("Hola", ArscEngine.formatValue(appName.values.single(), listOf("Hola", "b")))

        val saved = ArscEngine.rebuildWithModifiedStrings(arsc, listOf("Hola mundo", "b"))
        val again = ArscEngine.parse(saved)
        assertEquals(listOf("Hola mundo", "b"), again.strings.map { it.value })
        assertEquals(model.resources, again.resources)
        val bb = ByteBuffer.wrap(saved).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, bb.getInt(12 + 12)) // styleCount kept
        val stylesStart = 12 + bb.getInt(12 + 24)
        assertEquals(1, bb.getInt(stylesStart)) // span name: "b"
        assertEquals(0, bb.getInt(stylesStart + 4))
        assertEquals(1, bb.getInt(stylesStart + 8))
        assertEquals(-1, bb.getInt(stylesStart + 12))
        assertEquals(saved.size, bb.getInt(4))
    }

    @Test
    fun formatsCommonValueTypes() {
        assertEquals("16dp", ArscEngine.formatValue(ArscValue("default", ArscEngine.TYPE_DIMENSION, (16 shl 8) or 1), listOf()))
        assertEquals("#FF112233", ArscEngine.formatValue(ArscValue("default", 0x1c, 0xFF112233.toInt()), listOf()))
        assertEquals("true", ArscEngine.formatValue(ArscValue("default", ArscEngine.TYPE_INT_BOOLEAN, -1), listOf()))
        assertEquals("@0x7f020001", ArscEngine.formatValue(ArscValue("default", ArscEngine.TYPE_REFERENCE, 0x7f020001), listOf()))
    }
}
