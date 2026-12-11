/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import com.reandroid.apk.ApkModule
import com.reandroid.archive.ByteInputSource
import java.io.File

/**
 * Protected APKs (NP Manager's newer protection, a548) ship a binary AndroidManifest.xml or
 * resources.arsc whose string pool says it holds more strings than its offset table has room
 * for: the table then runs into the string data. Android reads only the offsets of the strings
 * the file uses, so it installs; ARSCLib and OM's own readers read them all and stop with
 * "Offset 7077893 is out of range 11556" (0x006C0005: the bytes of a UTF-16 string, read as an
 * offset). This trims each pool to the offsets that really fit and points any offset outside the
 * string data at the first string, so every reader gets the file Android sees.
 */
object ResChunkSanitizer {

    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_TABLE_TYPE = 0x0002
    private const val RES_XML_TYPE = 0x0003
    private const val RES_TABLE_PACKAGE_TYPE = 0x0200
    private const val STRING_POOL_HEADER_SIZE = 28

    /** [bytes] with the string pools repaired, or [bytes] itself when nothing needed it. */
    fun sanitize(bytes: ByteArray): ByteArray {
        if (bytes.size < 8) return bytes
        val type = u16(bytes, 0)
        if (type != RES_XML_TYPE && type != RES_TABLE_TYPE) return bytes
        val headerSize = u16(bytes, 2)
        if (headerSize < 8 || headerSize > bytes.size) return bytes
        val out = bytes.copyOf()
        var changed = false
        // A total size past the end of the file: the real end is the file's.
        val declared = i32(out, 4)
        if (declared < 0 || declared > out.size) {
            putI32(out, 4, out.size)
            changed = true
        }
        if (walk(out, headerSize, minOf(i32(out, 4), out.size))) changed = true
        return if (changed) out else bytes
    }

    /**
     * Loads [apkFile] like [ApkModule.loadApkFile], with its manifest and resource table
     * repaired by [sanitize] when they need it.
     */
    fun loadApkModule(apkFile: File): ApkModule {
        val module = ApkModule.loadApkFile(apkFile)
        try {
            sanitizeEntries(module)
        } catch (e: Exception) {
            module.close()
            throw e
        }
        return module
    }

    /** Swaps [module]'s AndroidManifest.xml and resources.arsc for repaired copies if needed. */
    fun sanitizeEntries(module: ApkModule) {
        val map = module.zipEntryMap
        for (name in arrayOf("AndroidManifest.xml", "resources.arsc")) {
            val source = map.getInputSource(name) ?: continue
            val original = source.openStream().use { it.readBytes() }
            val fixed = sanitize(original)
            if (fixed !== original) {
                map.add(ByteInputSource(fixed, name).apply { method = source.method })
            }
        }
    }

    /** Repairs the string pools among the chunks in [start, end); packages are walked into. */
    private fun walk(bytes: ByteArray, start: Int, end: Int): Boolean {
        var changed = false
        var p = start
        while (p + 8 <= end) {
            val type = u16(bytes, p)
            val headerSize = u16(bytes, p + 2)
            val size = i32(bytes, p + 4)
            if (size < 8 || headerSize < 8 || headerSize > size || p.toLong() + size > end) break
            when (type) {
                RES_STRING_POOL_TYPE -> if (fixPool(bytes, p, headerSize, size)) changed = true
                RES_TABLE_PACKAGE_TYPE -> if (walk(bytes, p + headerSize, p + size)) changed = true
            }
            p += size
        }
        return changed
    }

    private fun fixPool(bytes: ByteArray, p: Int, headerSize: Int, size: Int): Boolean {
        if (headerSize < STRING_POOL_HEADER_SIZE) return false
        var changed = false
        val count = i32(bytes, p + 8).toLong() and 0xFFFFFFFFL
        val styles = i32(bytes, p + 12).toLong() and 0xFFFFFFFFL
        val stringsStart = i32(bytes, p + 20)
        var stylesStart = i32(bytes, p + 24)
        // The offsets end where the strings begin (or with the chunk when there are none).
        val tableEnd = if (count > 0 && stringsStart in headerSize..size) stringsStart else size
        val slots = ((tableEnd - headerSize) / 4).toLong()
        var newCount = count
        var newStyles = styles
        if (count + styles > slots) {
            newCount = minOf(count, slots)
            newStyles = minOf(styles, slots - newCount)
            putI32(bytes, p + 8, newCount.toInt())
            putI32(bytes, p + 12, newStyles.toInt())
            changed = true
        }
        if (newStyles > 0 && stylesStart !in stringsStart until size) {
            newStyles = 0
            stylesStart = 0
            putI32(bytes, p + 12, 0)
            putI32(bytes, p + 24, 0)
            changed = true
        }
        if (newCount > 0) {
            val dataEnd = if (newStyles > 0) stylesStart else size
            val table = p + headerSize
            for (i in 0 until newCount.toInt()) {
                val off = i32(bytes, table + i * 4)
                if (off < 0 || stringsStart.toLong() + off >= dataEnd) {
                    putI32(bytes, table + i * 4, 0)
                    changed = true
                }
            }
        }
        if (newStyles > 0) {
            val table = p + headerSize + (newCount * 4).toInt()
            for (i in 0 until newStyles.toInt()) {
                val off = i32(bytes, table + i * 4)
                if (off < 0 || stylesStart.toLong() + off >= size) {
                    // A style is only formatting: without it the string still reads.
                    putI32(bytes, p + 12, 0)
                    putI32(bytes, p + 24, 0)
                    changed = true
                    break
                }
            }
        }
        return changed
    }

    private fun u16(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    private fun i32(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)

    private fun putI32(b: ByteArray, at: Int, value: Int) {
        b[at] = value.toByte()
        b[at + 1] = (value shr 8).toByte()
        b[at + 2] = (value shr 16).toByte()
        b[at + 3] = (value shr 24).toByte()
    }
}
