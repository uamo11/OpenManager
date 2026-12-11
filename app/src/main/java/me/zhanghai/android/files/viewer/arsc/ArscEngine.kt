/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.arsc

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

data class ArscStringItem(
    val index: Int,
    var value: String,
    val originalValue: String = value
) {
    val isModified: Boolean get() = value != originalValue
}

data class ArscPackageItem(
    val id: Int,
    val name: String
)

/** One value of a resource in one configuration ("default", "es", "night-xhdpi"…). */
data class ArscValue(
    val config: String,
    /** Res_value's dataType; [ArscEngine.TYPE_BAG] for styles, arrays and plurals. */
    val dataType: Int,
    val data: Int
)

data class ArscResourceItem(
    val type: String,
    val key: String,
    val id: Int = 0,
    val values: List<ArscValue> = emptyList()
) {
    /** Global string pool indexes this resource's values point at, by configuration. */
    val stringValues: List<ArscValue>
        get() = values.filter { it.dataType == ArscEngine.TYPE_STRING }
}

data class ArscModel(
    val strings: List<ArscStringItem>,
    val packages: List<ArscPackageItem>,
    val resources: List<ArscResourceItem>,
    val isUtf8: Boolean,
    val stringPoolOffset: Int,
    val stringPoolSize: Int
)

object ArscEngine {

    const val RES_STRING_POOL_TYPE: Short = 0x0001
    const val RES_TABLE_TYPE: Short = 0x0002
    const val RES_TABLE_PACKAGE_TYPE: Short = 0x0200
    const val UTF8_FLAG: Int = 0x0100
    const val RES_TABLE_TYPE_TYPE: Short = 0x0201

    const val TYPE_NULL = 0x00
    const val TYPE_REFERENCE = 0x01
    const val TYPE_ATTRIBUTE = 0x02
    const val TYPE_STRING = 0x03
    const val TYPE_FLOAT = 0x04
    const val TYPE_DIMENSION = 0x05
    const val TYPE_FRACTION = 0x06
    const val TYPE_INT_DEC = 0x10
    const val TYPE_INT_HEX = 0x11
    const val TYPE_INT_BOOLEAN = 0x12
    const val TYPE_FIRST_COLOR = 0x1c
    const val TYPE_LAST_COLOR = 0x1f
    /** Not a Res_value type: a map entry (style, array, plurals); data is its item count. */
    const val TYPE_BAG = -1

    fun parse(bytes: ByteArray): ArscModel {
        if (bytes.size < 12) {
            throw IllegalArgumentException("File is too small to be a valid ARSC file.")
        }

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val type = bb.short
        val headerSize = bb.short
        val tableSize = bb.int

        if (type != RES_TABLE_TYPE) {
            throw IllegalArgumentException("Invalid ARSC header (type: 0x${type.toString(16)})")
        }

        // Global String Pool
        val poolOffset = headerSize.toInt()
        bb.position(poolOffset)

        val poolType = bb.short
        val poolHeaderSize = bb.short
        val poolSize = bb.int
        val stringCount = bb.int
        val styleCount = bb.int
        val flags = bb.int
        val stringsStart = bb.int
        val stylesStart = bb.int

        if (poolType != RES_STRING_POOL_TYPE) {
            throw IllegalArgumentException("Invalid StringPool in ARSC (type: 0x${poolType.toString(16)})")
        }

        val isUtf8 = (flags and UTF8_FLAG) != 0
        val stringsList = mutableListOf<ArscStringItem>()

        val stringOffsets = IntArray(stringCount)
        for (i in 0 until stringCount) {
            stringOffsets[i] = bb.int
        }

        val stringsAbsoluteBase = poolOffset + stringsStart

        for (i in 0 until stringCount) {
            val strPos = stringsAbsoluteBase + stringOffsets[i]
            if (strPos in 0 until bytes.size) {
                val str = if (isUtf8) {
                    readUtf8String(bytes, strPos)
                } else {
                    readUtf16String(bytes, strPos)
                }
                stringsList.add(ArscStringItem(i, str))
            } else {
                stringsList.add(ArscStringItem(i, ""))
            }
        }

        // Parse Packages
        val packagesList = mutableListOf<ArscPackageItem>()
        val resourcesList = mutableListOf<ArscResourceItem>()

        var currentOffset = poolOffset + poolSize
        while (currentOffset + 8 <= bytes.size) {
            bb.position(currentOffset)
            val chunkType = bb.short
            val chunkHeaderSize = bb.short
            val chunkSize = bb.int

            if (chunkSize <= 0 || currentOffset + chunkSize > bytes.size) break

            if (chunkType == RES_TABLE_PACKAGE_TYPE && chunkHeaderSize >= 288) {
                val pkgId = bb.int
                val nameChars = CharArray(128)
                for (j in 0 until 128) {
                    nameChars[j] = bb.char
                }
                val pkgName = String(nameChars).trimEnd('\u0000')
                packagesList.add(ArscPackageItem(pkgId, pkgName))

                // Type and key names, then every entry of every configuration.
                val typeStringsOff = bb.int
                bb.int // lastPublicType
                val keyStringsOff = bb.int
                try {
                    val typeNames = readPool(bytes, currentOffset + typeStringsOff)
                    val keyNames = readPool(bytes, currentOffset + keyStringsOff)
                    parseTypes(
                        bytes, currentOffset + chunkHeaderSize, currentOffset + chunkSize, pkgId,
                        typeNames, keyNames, resourcesList
                    )
                } catch (ignored: Exception) {}
            }

            currentOffset += chunkSize
        }

        return ArscModel(
            strings = stringsList,
            packages = packagesList,
            resources = resourcesList,
            isUtf8 = isUtf8,
            stringPoolOffset = poolOffset,
            stringPoolSize = poolSize
        )
    }

    /** The strings of the pool chunk at [pos] (empty when it is not one). */
    private fun readPool(bytes: ByteArray, pos: Int): List<String> {
        if (pos < 0 || pos + 28 > bytes.size) return emptyList()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.position(pos)
        if (bb.short != RES_STRING_POOL_TYPE) return emptyList()
        bb.short
        val size = bb.int
        val count = bb.int
        bb.int // styleCount
        val flags = bb.int
        val stringsStart = bb.int
        if (count < 0 || count > (size - 28) / 4 || pos + 28 + count * 4 > bytes.size) return emptyList()
        val utf8 = (flags and UTF8_FLAG) != 0
        val base = pos + stringsStart
        return List(count) { i ->
            val at = base + bb.getInt(pos + 28 + i * 4)
            when {
                at !in bytes.indices -> ""
                utf8 -> readUtf8String(bytes, at)
                else -> readUtf16String(bytes, at)
            }
        }
    }

    /** Reads the type chunks in [start, end) of package [pkgId] into [out], one item per resource id. */
    private fun parseTypes(
        bytes: ByteArray, start: Int, end: Int, pkgId: Int,
        typeNames: List<String>, keyNames: List<String>, out: MutableList<ArscResourceItem>
    ) {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val byId = java.util.TreeMap<Int, Pair<Pair<String, String>, MutableList<ArscValue>>>()
        var p = start
        while (p + 8 <= end) {
            val type = bb.getShort(p)
            val headerSize = bb.getShort(p + 2).toInt() and 0xFFFF
            val size = bb.getInt(p + 8 - 4)
            if (size < 8 || p + size > end) break
            if (type == RES_TABLE_TYPE_TYPE && headerSize >= 20) {
                try {
                    val typeId = bytes[p + 8].toInt() and 0xFF
                    val flags = bytes[p + 9].toInt() and 0xFF
                    val entryCount = bb.getInt(p + 12)
                    val entriesStart = bb.getInt(p + 16)
                    val config = configName(bytes, p + 20, p + headerSize)
                    val typeName = typeNames.getOrNull(typeId - 1) ?: "type$typeId"
                    val sparse = (flags and 0x01) != 0
                    val offset16 = (flags and 0x02) != 0
                    for (i in 0 until entryCount) {
                        val index: Int
                        val offset: Int
                        when {
                            sparse -> {
                                val at = p + headerSize + i * 4
                                index = bb.getShort(at).toInt() and 0xFFFF
                                offset = (bb.getShort(at + 2).toInt() and 0xFFFF) * 4
                            }
                            offset16 -> {
                                val raw = bb.getShort(p + headerSize + i * 2).toInt() and 0xFFFF
                                if (raw == 0xFFFF) continue
                                index = i
                                offset = raw * 4
                            }
                            else -> {
                                val raw = bb.getInt(p + headerSize + i * 4)
                                if (raw == -1) continue
                                index = i
                                offset = raw
                            }
                        }
                        val e = p + entriesStart + offset
                        if (e < p || e + 8 > p + size) continue
                        val entrySize = bb.getShort(e).toInt() and 0xFFFF
                        val entryFlags = bb.getShort(e + 2).toInt() and 0xFFFF
                        val key: Int
                        val value: ArscValue
                        when {
                            // Android 14's compact entries: key, then the type in the flags' high byte.
                            (entryFlags and 0x0008) != 0 -> {
                                key = entrySize
                                value = ArscValue(config, entryFlags ushr 8, bb.getInt(e + 4))
                            }
                            (entryFlags and 0x0001) != 0 -> {
                                key = bb.getInt(e + 4)
                                val count = if (e + 16 <= p + size) bb.getInt(e + 12) else 0
                                value = ArscValue(config, TYPE_BAG, count)
                            }
                            else -> {
                                key = bb.getInt(e + 4)
                                val v = e + entrySize
                                if (v + 8 > p + size) continue
                                value = ArscValue(config, bytes[v + 3].toInt() and 0xFF, bb.getInt(v + 4))
                            }
                        }
                        val id = (pkgId shl 24) or (typeId shl 16) or index
                        val keyName = keyNames.getOrNull(key) ?: "0x" + Integer.toHexString(id)
                        byId.getOrPut(id) { (typeName to keyName) to mutableListOf() }.second += value
                    }
                } catch (ignored: Exception) {}
            }
            p += size
        }
        for ((id, entry) in byId) {
            out += ArscResourceItem(entry.first.first, entry.first.second, id, entry.second)
        }
    }

    /** "default", or the qualifiers that matter for reading: language, night, sw, density, version. */
    internal fun configName(bytes: ByteArray, pos: Int, end: Int): String {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val size = minOf(bb.getInt(pos), end - pos)
        fun u8(at: Int) = if (at < size) bytes[pos + at].toInt() and 0xFF else 0
        fun u16(at: Int) = if (at + 2 <= size) bb.getShort(pos + at).toInt() and 0xFFFF else 0
        val parts = mutableListOf<String>()
        val mcc = u16(4)
        if (mcc != 0) parts += "mcc$mcc"
        val language = unpackLocale(u8(8), u8(9), 'a')
        if (language.isNotEmpty()) {
            val region = unpackLocale(u8(10), u8(11), '0')
            parts += if (region.isNotEmpty()) "$language-r$region" else language
        }
        val sw = u16(30)
        if (sw != 0) parts += "sw${sw}dp"
        when (u8(12)) {
            1 -> parts += "port"
            2 -> parts += "land"
        }
        when (u8(29) and 0x30) {
            0x10 -> parts += "notnight"
            0x20 -> parts += "night"
        }
        when (val density = u16(14)) {
            0 -> {}
            120 -> parts += "ldpi"
            160 -> parts += "mdpi"
            213 -> parts += "tvdpi"
            240 -> parts += "hdpi"
            320 -> parts += "xhdpi"
            480 -> parts += "xxhdpi"
            640 -> parts += "xxxhdpi"
            0xFFFE -> parts += "anydpi"
            0xFFFF -> parts += "nodpi"
            else -> parts += "${density}dpi"
        }
        val sdk = u16(24)
        if (sdk != 0) parts += "v$sdk"
        return if (parts.isEmpty()) "default" else parts.joinToString("-")
    }

    private fun unpackLocale(in0: Int, in1: Int, base: Char): String {
        if (in0 == 0) return ""
        if ((in0 and 0x80) == 0) {
            return if (in1 == 0) in0.toChar().toString() else "${in0.toChar()}${in1.toChar()}"
        }
        // Three letters packed in two bytes.
        val first = in1 and 0x1f
        val second = ((in1 and 0xe0) shr 5) + ((in0 and 0x03) shl 3)
        val third = (in0 and 0x7c) shr 2
        return "${base + first}${base + second}${base + third}"
    }

    /** A value as aapt2 dump shows it, with [strings] (the global pool) for strings. */
    fun formatValue(value: ArscValue, strings: List<String>): String {
        val data = value.data
        return when (value.dataType) {
            TYPE_STRING -> strings.getOrNull(data) ?: "#$data"
            TYPE_REFERENCE -> if (data == 0) "@null" else String.format("@0x%08x", data)
            TYPE_ATTRIBUTE -> String.format("?0x%08x", data)
            TYPE_NULL -> if (data == 1) "@empty" else "@null"
            TYPE_INT_DEC -> data.toString()
            TYPE_INT_HEX -> "0x" + Integer.toHexString(data)
            TYPE_INT_BOOLEAN -> (data != 0).toString()
            TYPE_FLOAT -> java.lang.Float.intBitsToFloat(data).toString()
            TYPE_DIMENSION -> trim(complexToFloat(data)) +
                (listOf("px", "dp", "sp", "pt", "in", "mm").getOrNull(data and 0xF) ?: "")
            TYPE_FRACTION -> trim(complexToFloat(data) * 100) + if ((data and 0xF) == 1) "%p" else "%"
            in TYPE_FIRST_COLOR..TYPE_LAST_COLOR -> String.format("#%08X", data)
            TYPE_BAG -> "{…} ($data)"
            else -> String.format("0x%08x", data)
        }
    }

    private fun complexToFloat(data: Int): Float {
        val mantissa = (data and 0xFFFFFF00.toInt()).toFloat()
        val radix = (data shr 4) and 0x3
        val mult = floatArrayOf(1f / (1 shl 8), 1f / (1 shl 15), 1f / (1 shl 23), 1f / (1L shl 31).toFloat())
        return mantissa * mult[radix]
    }

    private fun trim(value: Float): String {
        val rounded = Math.round(value * 1000) / 1000f
        return if (rounded == rounded.toLong().toFloat()) rounded.toLong().toString() else rounded.toString()
    }

    private fun readUtf8String(bytes: ByteArray, offset: Int): String {
        var pos = offset
        if (pos >= bytes.size) return ""

        // Skip UTF-16 length ULEB
        var charLen = bytes[pos].toInt() and 0xFF
        if ((charLen and 0x80) != 0) {
            pos++
            if (pos >= bytes.size) return ""
            charLen = ((charLen and 0x7F) shl 8) or (bytes[pos].toInt() and 0xFF)
        }
        pos++
        if (pos >= bytes.size) return ""

        // Read UTF-8 byte length ULEB
        var byteLen = bytes[pos].toInt() and 0xFF
        if ((byteLen and 0x80) != 0) {
            pos++
            if (pos >= bytes.size) return ""
            byteLen = ((byteLen and 0x7F) shl 8) or (bytes[pos].toInt() and 0xFF)
        }
        pos++

        if (pos + byteLen > bytes.size) {
            byteLen = (bytes.size - pos).coerceAtLeast(0)
        }

        return String(bytes, pos, byteLen, StandardCharsets.UTF_8)
    }

    private fun readUtf16String(bytes: ByteArray, offset: Int): String {
        var pos = offset
        if (pos + 2 > bytes.size) return ""

        val b0 = bytes[pos].toInt() and 0xFF
        val b1 = bytes[pos + 1].toInt() and 0xFF
        var len = b0 or (b1 shl 8)
        pos += 2

        if ((len and 0x8000) != 0) {
            if (pos + 2 > bytes.size) return ""
            val b2 = bytes[pos].toInt() and 0xFF
            val b3 = bytes[pos + 1].toInt() and 0xFF
            val high = b2 or (b3 shl 8)
            len = ((len and 0x7FFF) shl 16) or high
            pos += 2
        }

        val byteLen = len * 2
        if (pos + byteLen > bytes.size) {
            return ""
        }

        return String(bytes, pos, byteLen, StandardCharsets.UTF_16LE)
    }

    fun rebuildWithModifiedStrings(originalBytes: ByteArray, modifiedStrings: List<String>): ByteArray {
        val model = parse(originalBytes)
        val poolOffset = model.stringPoolOffset
        val oldPoolSize = model.stringPoolSize

        // The styles (bold, links… of formatted strings) only point at string indexes, which keep
        // their order: copy them as they are.
        val ob = ByteBuffer.wrap(originalBytes).order(ByteOrder.LITTLE_ENDIAN)
        val oldHeaderSize = ob.getShort(poolOffset + 2).toInt() and 0xFFFF
        val oldCount = ob.getInt(poolOffset + 8)
        val styleCount = ob.getInt(poolOffset + 12)
        val oldStylesStart = ob.getInt(poolOffset + 24)
        var styleOffsets = IntArray(0)
        var styleData = ByteArray(0)
        if (styleCount > 0 && oldStylesStart in 1 until oldPoolSize) {
            val at = poolOffset + oldHeaderSize + oldCount * 4
            styleOffsets = IntArray(styleCount) { ob.getInt(at + it * 4) }
            styleData = originalBytes.copyOfRange(poolOffset + oldStylesStart, poolOffset + oldPoolSize)
        }
        val newPoolBytes = buildStringPool(modifiedStrings, useUtf8 = true, styleOffsets, styleData)
        val newPoolSize = newPoolBytes.size

        val sizeDiff = newPoolSize - oldPoolSize
        val newTotalSize = originalBytes.size + sizeDiff

        val result = ByteArray(newTotalSize)

        // 1. Copy table header (0 until poolOffset)
        System.arraycopy(originalBytes, 0, result, 0, poolOffset)

        // 2. Copy new string pool
        System.arraycopy(newPoolBytes, 0, result, poolOffset, newPoolSize)

        // 3. Copy remainder of original file (after old string pool)
        val restOffset = poolOffset + oldPoolSize
        val restLen = originalBytes.size - restOffset
        if (restLen > 0) {
            System.arraycopy(originalBytes, restOffset, result, poolOffset + newPoolSize, restLen)
        }

        // 4. Update root table total size at offset 4
        val bb = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(4, newTotalSize)

        return result
    }

    private fun buildStringPool(
        strings: List<String>,
        useUtf8: Boolean,
        styleOffsets: IntArray = IntArray(0),
        styleData: ByteArray = ByteArray(0)
    ): ByteArray {
        val stringCount = strings.size
        val headerSize = 28
        val offsetsSize = (stringCount + styleOffsets.size) * 4
        val stringsStart = headerSize + offsetsSize

        val stringDataStream = ByteArrayOutputStream()
        val offsets = IntArray(stringCount)

        for (i in 0 until stringCount) {
            offsets[i] = stringDataStream.size()
            val str = strings[i]
            if (useUtf8) {
                val utf8Bytes = str.toByteArray(StandardCharsets.UTF_8)
                val charLen = str.length
                val byteLen = utf8Bytes.size

                writeUleb128(stringDataStream, charLen)
                writeUleb128(stringDataStream, byteLen)
                stringDataStream.write(utf8Bytes)
                stringDataStream.write(0) // Null terminator
            } else {
                val utf16Bytes = str.toByteArray(StandardCharsets.UTF_16LE)
                val charLen = str.length

                if (charLen <= 0x7FFF) {
                    stringDataStream.write(charLen and 0xFF)
                    stringDataStream.write((charLen shr 8) and 0xFF)
                } else {
                    val high = ((charLen shr 16) and 0x7FFF) or 0x8000
                    val low = charLen and 0xFFFF
                    stringDataStream.write(high and 0xFF)
                    stringDataStream.write((high shr 8) and 0xFF)
                    stringDataStream.write(low and 0xFF)
                    stringDataStream.write((low shr 8) and 0xFF)
                }
                stringDataStream.write(utf16Bytes)
                stringDataStream.write(0)
                stringDataStream.write(0) // 2-byte null terminator
            }
        }

        val rawStringData = stringDataStream.toByteArray()
        // Pad strings to 4 bytes boundary
        val pad = (4 - (rawStringData.size % 4)) % 4
        val paddedStringDataSize = rawStringData.size + pad

        val stylesStart = if (styleOffsets.isEmpty()) 0 else stringsStart + paddedStringDataSize
        val totalChunkSize = stringsStart + paddedStringDataSize +
            if (styleOffsets.isEmpty()) 0 else styleData.size

        val bb = ByteBuffer.allocate(totalChunkSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(RES_STRING_POOL_TYPE)
        bb.putShort(headerSize.toShort())
        bb.putInt(totalChunkSize)
        bb.putInt(stringCount)
        bb.putInt(styleOffsets.size)
        bb.putInt(if (useUtf8) UTF8_FLAG else 0)
        bb.putInt(stringsStart)
        bb.putInt(stylesStart)

        for (off in offsets) {
            bb.putInt(off)
        }
        for (off in styleOffsets) {
            bb.putInt(off)
        }

        bb.put(rawStringData)
        for (p in 0 until pad) {
            bb.put(0.toByte())
        }
        if (styleOffsets.isNotEmpty()) bb.put(styleData)

        return bb.array()
    }

    private fun writeUleb128(os: ByteArrayOutputStream, value: Int) {
        if (value <= 0x7F) {
            os.write(value)
        } else {
            val b0 = ((value shr 8) and 0x7F) or 0x80
            val b1 = value and 0xFF
            os.write(b0)
            os.write(b1)
        }
    }
}
