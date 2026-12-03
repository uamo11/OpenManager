/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.detections

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * Trackers in an app's code, as Exodus Privacy finds them: the class names of every classes*.dex
 * of every APK (base and splits) against each tracker's code signature. Streaming: only the
 * DEX header, string and type tables and the type names' bytes are read, never the whole DEX.
 * A match means the library is in the app, not that it runs.
 */
object TrackerScanner {

    /** [signatures] are class or package name prefixes, as in Exodus's database. */
    class Tracker(val id: Int, val name: String, val categories: List<String>, val signatures: List<String>)

    /** Signature (without a trailing dot) to the trackers that use it, for prefix lookups. */
    class Index(trackers: List<Tracker>) {
        val byId = trackers.associateBy { it.id }
        private val bySignature = HashMap<String, MutableList<Int>>().apply {
            for (t in trackers) for (s in t.signatures) {
                val key = s.trim().trimEnd('.')
                if (key.isNotEmpty()) getOrPut(key) { mutableListOf() } += t.id
            }
        }

        /** Every prefix at a dot ("a", "a.b", "a.b.C") of a class name, looked up. */
        fun matchClass(dotted: String, into: MutableSet<Int>) {
            var i = dotted.indexOf('.')
            while (i > 0) {
                bySignature[dotted.substring(0, i)]?.let { into += it }
                i = dotted.indexOf('.', i + 1)
            }
            bySignature[dotted]?.let { into += it }
        }
    }

    /** Exodus's list as shipped in the assets (ODbL 1.0, see its "attribution"). */
    fun parseList(json: String): List<Tracker> {
        val list = org.json.JSONObject(json).getJSONArray("trackers")
        return (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            val cats = o.optJSONArray("categories")
            val sigs = o.getJSONArray("signatures")
            Tracker(
                o.getInt("id"), o.getString("name"),
                (0 until (cats?.length() ?: 0)).map { cats!!.getString(it) },
                (0 until sigs.length()).map { sigs.getString(it) }
            )
        }
    }

    /** Each class of one DEX stream, dotted ("com.google.firebase.analytics.FirebaseAnalytics"). */
    @Throws(IOException::class)
    fun classesOfDex(input: InputStream, onClass: (String) -> Unit) {
        val reader = Sequential(input)
        val header = reader.bytes(0x70)
        if (header[0] != 'd'.code.toByte() || header[1] != 'e'.code.toByte() || header[2] != 'x'.code.toByte()) {
            throw IOException("Not a DEX file")
        }
        fun u32(at: Int): Long = (header[at].toLong() and 0xFF) or ((header[at + 1].toLong() and 0xFF) shl 8) or
            ((header[at + 2].toLong() and 0xFF) shl 16) or ((header[at + 3].toLong() and 0xFF) shl 24)
        val stringIdsSize = u32(0x38).toInt()
        val stringIdsOff = u32(0x3C)
        val typeIdsSize = u32(0x40).toInt()
        val typeIdsOff = u32(0x44)
        if (stringIdsSize < 0 || typeIdsSize < 0 || stringIdsOff > typeIdsOff) throw IOException("Odd DEX header")
        reader.skipTo(stringIdsOff)
        val stringOffsets = IntArray(stringIdsSize) { reader.u32().toInt() }
        reader.skipTo(typeIdsOff)
        // The offsets of the type names, in file order, to read them going forward only.
        val typeOffsets = LongArray(typeIdsSize) { stringOffsets[reader.u32().toInt()].toLong() and 0xFFFFFFFFL }
        typeOffsets.sort()
        var last = -1L
        for (offset in typeOffsets) {
            if (offset == last || offset < reader.position) continue
            last = offset
            reader.skipTo(offset)
            reader.uleb128()
            val name = reader.cString()
            // "Lcom/google/firebase/analytics/FirebaseAnalytics;" -> dotted, inner classes kept.
            if (name.length > 2 && name[0] == 'L' && name.endsWith(';')) {
                onClass(name.substring(1, name.length - 1).replace('/', '.'))
            }
        }
    }

    /** Ids of the trackers found in the classes*.dex of these APKs (base and splits). */
    fun scanApks(apks: List<String>, index: Index, checkCancelled: () -> Unit = {}): Set<Int> {
        val found = HashSet<Int>()
        for (apk in apks) {
            runCatching {
                ZipFile(File(apk)).use { zip ->
                    for (entry in zip.entries()) {
                        if (!DEX_NAME.matches(entry.name)) continue
                        checkCancelled()
                        runCatching {
                            zip.getInputStream(entry).use { classesOfDex(it) { c -> index.matchClass(c, found) } }
                        }.onFailure { if (it is java.util.concurrent.CancellationException) throw it }
                    }
                }
            }.onFailure { if (it is java.util.concurrent.CancellationException) throw it }
        }
        return found
    }

    private val DEX_NAME = Regex("classes\\d*\\.dex")

    /** Forward-only reads with the position kept, over a zip entry stream. */
    private class Sequential(private val input: InputStream) {
        var position = 0L
            private set

        fun bytes(n: Int): ByteArray {
            val b = ByteArray(n)
            var read = 0
            while (read < n) {
                val r = input.read(b, read, n - read)
                if (r < 0) throw EOFException()
                read += r
            }
            position += n
            return b
        }

        fun byte(): Int {
            val b = input.read()
            if (b < 0) throw EOFException()
            position++
            return b
        }

        fun u32(): Long = (byte().toLong()) or (byte().toLong() shl 8) or (byte().toLong() shl 16) or
            (byte().toLong() shl 24)

        fun uleb128(): Int {
            var result = 0
            var shift = 0
            while (true) {
                val b = byte()
                result = result or ((b and 0x7F) shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
                if (shift > 28) throw IOException("Bad uleb128")
            }
        }

        /** Type names are ASCII in practice; other bytes are kept as Latin-1, enough to match. */
        fun cString(): String {
            val sb = StringBuilder()
            while (true) {
                val b = byte()
                if (b == 0) return sb.toString()
                sb.append(b.toChar())
                if (sb.length > 4096) throw IOException("Type name too long")
            }
        }

        fun skipTo(target: Long) {
            if (target < position) throw IOException("Cannot go back to $target from $position")
            var left = target - position
            while (left > 0) {
                val skipped = input.skip(left)
                if (skipped <= 0) {
                    if (input.read() < 0) throw EOFException()
                    left--
                } else {
                    left -= skipped
                }
            }
            position = target
        }
    }
}
