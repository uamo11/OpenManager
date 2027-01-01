/*
 * Copyright (c) 2027 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * RAR with a password. libarchive unpacks RAR but does not decrypt it, so it is given the same
 * archive without its encryption: [plan] reads the headers and describes that archive, and [View]
 * makes its bytes when they are asked for, deciphering only those. Nothing is written to disk.
 *
 * Both formats are read (RAR 5, and RAR 3 and 4), with their names encrypted or not, and in several
 * volumes, which come out as a single one. Written from the published description of the formats.
 */
internal object RarDecryptor {
    /** The password is needed, or it is not that one. */
    class PasswordException(val isWrong: Boolean) : IOException(if (isWrong) "Wrong password" else "Password required")

    /** What was decrypted is not what was stored. */
    class ChecksumException : IOException("RAR: wrong checksum")

    /** What the archive is read from, at any place of it. */
    interface Input {
        val size: Long

        /** Reads up to [length] bytes: fewer only at the end. */
        fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int
    }

    /** The places of a volume in an [Input]. */
    class Volume(val start: Long, val end: Long)

    private val SIGNATURE = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07)
    private val SIGNATURE_4 = SIGNATURE + 0
    private val SIGNATURE_5 = SIGNATURE + byteArrayOf(1, 0)

    private const val BLOCK = 16
    private const val CHUNK = 64 * 1024
    private const val MAX_HEADER = 2 * 1024 * 1024
    /** Of unrar. A bigger one would only be there to keep the phone busy. */
    private const val MAX_KDF_SHIFT = 24
    /** What follows the padded data of a file: see PaddedData. */
    private const val FILLER = 2 * BLOCK

    fun isRar(head: ByteArray): Boolean = SIGNATURE.indices.all { it < head.size && head[it] == SIGNATURE[it] }

    /** Whether not even the names can be read without the password. */
    fun hasEncryptedNames(input: Input): Boolean {
        val head = ByteArray(32)
        val size = input.read(0, head, 0, head.size)
        if (startsWith(head, SIGNATURE_5)) {
            val reader = Fields(head, 12, size)
            return try { reader.vint(); reader.vint() == 4L } catch (e: IOException) { false }
        }
        return startsWith(head, SIGNATURE_4) && size >= 12 && head[9].toInt() == 0x73 && u16(head, 10) and 0x80 != 0
    }

    private fun startsWith(bytes: ByteArray, start: ByteArray): Boolean =
        bytes.size >= start.size && start.indices.all { bytes[it] == start[it] }

    /** A file whose data was encrypted, by its place among the entries. */
    class DecryptedFile internal constructor(
        internal val crc: Int?, internal val hashKey: ByteArray?,
        /** RAR 4 has nothing to check a password with: a wrong one only gives wrong data. */
        val isPasswordUnsure: Boolean
    ) {
        /** [input], failing at its end when it is not what was stored. */
        fun checked(input: InputStream): InputStream = if (crc == null) input else CheckedInput(input, this)
    }

    private class CheckedInput(private val input: InputStream, private val file: DecryptedFile) : InputStream() {
        private val crc = CRC32()

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) == 1) one[0].toInt() and 0xFF else -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = input.read(b, off, len)
            if (count > 0) {
                crc.update(b, off, count)
            } else if (count == -1) {
                val value = crc.value.toInt()
                val key = file.hashKey
                if ((if (key == null) value else macOfCrc(value, key)) != file.crc) throw ChecksumException()
            }
            return count
        }

        override fun available(): Int = input.available()

        override fun close() = input.close()
    }

    /** The archive without its encryption. It has no state: many can read it at once. */
    class Plan internal constructor(internal val segments: List<Segment>, val files: List<DecryptedFile?>) {
        internal val starts = LongArray(segments.size + 1)

        init {
            segments.forEachIndexed { i, segment -> starts[i + 1] = starts[i] + segment.size }
        }

        val size: Long
            get() = starts.last()
    }

    /** A piece of the archive that [View] gives. */
    internal abstract class Segment(val size: Long) {
        /** Copies from [position] of it, at least one byte. */
        abstract fun read(view: View, position: Long, buffer: ByteArray, offset: Int, length: Int): Int
    }

    private class Bytes(size: Int, private val make: (View) -> ByteArray) : Segment(size.toLong()) {
        constructor(bytes: ByteArray) : this(bytes.size, { bytes })

        override fun read(view: View, position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            val bytes = make(view)
            val count = minOf(length, bytes.size - position.toInt())
            bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
            return count
        }
    }

    /** The data of a file, that can be in several volumes, as one. */
    internal class Data(size: Long, val parts: List<Volume>, val key: ByteArray?, val iv: ByteArray?) : Segment(size) {
        val storedSize = parts.sumOf { it.end - it.start }

        /** What the data of a compressed RAR 5 file takes, without what fills its last block. */
        @Volatile
        private var exactSize = -1L

        override fun read(view: View, position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            val wanted = minOf(length.toLong(), size - position).toInt()
            if (key == null) return stored(view.input, position, buffer, offset, wanted)
            val start = position - position % BLOCK
            val chunk = view.chunk(this, start)
            val count = minOf(wanted, chunk.size - (position - start).toInt())
            if (count <= 0) throw EOFException()
            chunk.copyInto(buffer, offset, (position - start).toInt(), (position - start).toInt() + count)
            return count
        }

        private fun stored(input: Input, position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            var before = 0L
            for (part in parts) {
                val partSize = part.end - part.start
                if (position < before + partSize) {
                    val from = position - before
                    val count = input.read(part.start + from, buffer, offset, minOf(length.toLong(), partSize - from).toInt())
                    if (count <= 0) throw EOFException()
                    return count
                }
                before += partSize
            }
            throw EOFException()
        }

        /** [length] bytes from [start], both by blocks, or what there is of them. */
        fun decrypt(input: Input, start: Long, length: Int): ByteArray {
            val before = if (start == 0L) 0 else BLOCK
            val end = minOf(start + length, storedSize - storedSize % BLOCK)
            if (end <= start) return ByteArray(0)
            val bytes = ByteArray((end - start).toInt() + before)
            var done = 0
            while (done < bytes.size) done += stored(input, start - before + done, bytes, done, bytes.size - done)
            val cipher = aes(key!!, if (before == 0) iv!! else bytes.copyOf(BLOCK))
            return cipher.doFinal(bytes, before, bytes.size - before)
        }

        /** Follows the blocks that the data is made of, each with its size, to the last one. */
        fun exactSize(input: Input): Long {
            if (exactSize >= 0) return exactSize
            var position = 0L
            while (true) {
                val start = position - position % BLOCK
                val bytes = decrypt(input, start, FILLER)
                val at = (position - start).toInt()
                if (at + 3 > bytes.size) break
                val flags = bytes[at].toInt() and 0xFF
                val sizeBytes = (flags shr 3 and 3) + 1
                if (sizeBytes == 4 || at + 2 + sizeBytes > bytes.size) break
                var size = 0
                var sum = 0x5A xor flags
                for (i in 0 until sizeBytes) {
                    val byte = bytes[at + 2 + i].toInt() and 0xFF
                    size = size or (byte shl 8 * i)
                    sum = sum xor byte
                }
                if (sum != bytes[at + 1].toInt() and 0xFF) break
                position += 2 + sizeBytes + size
                if (position > storedSize) break
                if (flags and 0x40 != 0) return position.also { exactSize = it }
            }
            // It is damaged: whoever unpacks it will say so.
            return storedSize.also { exactSize = it }
        }
    }

    /**
     * Reads a [Plan]. Not thread-safe. [isForData]: the data will be unpacked, not just listed, so
     * the exact size of each file is needed, which takes going over its blocks.
     */
    class View(private val plan: Plan, internal val input: Input, internal val isForData: Boolean) {
        private var chunkOwner: Data? = null
        private var chunkStart = 0L
        private var chunk = ByteArray(0)

        val size: Long
            get() = plan.size

        fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= size) return -1
            if (length == 0) return 0
            var index = plan.starts.binarySearch(position)
            if (index < 0) index = -index - 2
            // Those with nothing in them start where the next one does.
            while (plan.segments[index].size == 0L) ++index
            return plan.segments[index].read(this, position - plan.starts[index], buffer, offset, length)
        }

        /** What is decrypted of [data] from [start]. */
        internal fun chunk(data: Data, start: Long): ByteArray {
            if (chunkOwner === data && start >= chunkStart && start < chunkStart + chunk.size) {
                if (start == chunkStart) return chunk
                return chunk.copyOfRange((start - chunkStart).toInt(), chunk.size)
            }
            // Little by little at a new place, where perhaps only the beginning is wanted.
            val isNext = chunkOwner === data && start == chunkStart + chunk.size
            chunk = data.decrypt(input, start, if (isNext) CHUNK else CHUNK / 8)
            chunkOwner = data
            chunkStart = start
            return chunk
        }
    }

    /** The archive in [volumes] without its encryption, or null when it has none. */
    @Throws(IOException::class)
    fun plan(input: Input, volumes: List<Volume>, passwords: List<String>): Plan? {
        val head = ByteArray(8)
        input.read(volumes.first().start, head, 0, head.size)
        return when {
            startsWith(head, SIGNATURE_5) -> Rar5(input, passwords).plan(volumes)
            startsWith(head, SIGNATURE_4) -> Rar4(input, passwords).plan(volumes)
            else -> null
        }
    }

    // What both formats have in common.

    private fun damaged(): Nothing = throw IOException("RAR: damaged header")

    private fun u16(b: ByteArray, i: Int): Int = (b[i].toInt() and 0xFF) or (b[i + 1].toInt() and 0xFF shl 8)

    private fun i32(b: ByteArray, i: Int): Int = u16(b, i) or (u16(b, i + 2) shl 16)

    private fun u32(b: ByteArray, i: Int): Long = i32(b, i).toLong() and 0xFFFFFFFFL

    private fun putLittle(b: ByteArray, i: Int, value: Long, size: Int) {
        for (k in 0 until size) b[i + k] = (value ushr 8 * k).toByte()
    }

    private fun crc32(b: ByteArray, from: Int, to: Int): Int = CRC32().apply { update(b, from, to - from) }.value.toInt()

    private fun aes(key: ByteArray, iv: ByteArray): Cipher =
        Cipher.getInstance("AES/CBC/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        }

    private fun padded(size: Int): Int = (size + BLOCK - 1) / BLOCK * BLOCK

    private fun Input.exactly(position: Long, size: Int): ByteArray {
        val bytes = ByteArray(size)
        var done = 0
        while (done < size) {
            val count = read(position + done, bytes, done, size - done)
            if (count <= 0) throw EOFException()
            done += count
        }
        return bytes
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }

    /** Reads the fields of a header, never past its [end]. */
    private class Fields(val bytes: ByteArray, var at: Int, val end: Int) {
        fun skip(count: Int): Int {
            if (count < 0 || count > end - at) damaged()
            return at.also { at += count }
        }

        fun byte(): Int = bytes[skip(1)].toInt() and 0xFF

        fun int(): Int = i32(bytes, skip(4))

        fun take(count: Int): ByteArray = skip(count).let { bytes.copyOfRange(it, it + count) }

        /** A number of variable size. */
        fun vint(): Long {
            var value = 0L
            for (i in 0 until 10) {
                val byte = byte()
                value = value or ((byte and 0x7F).toLong() shl 7 * i)
                if (byte and 0x80 == 0) return value
            }
            damaged()
        }
    }

    // RAR 5.

    private class Keys5(val key: ByteArray, val hashKey: ByteArray, val check: ByteArray)

    /** PBKDF2 with HMAC-SHA256 and three results: after all the rounds, 16 more and another 16. */
    private fun keys5(password: String, salt: ByteArray, shift: Int): Keys5 {
        val mac = Mac.getInstance("HmacSHA256")
        val bytes = password.toByteArray(Charsets.UTF_8)
        // An empty key is not accepted, and one of zeros is the same.
        mac.init(SecretKeySpec(if (bytes.isEmpty()) ByteArray(1) else bytes, "HmacSHA256"))
        mac.update(salt)
        var last = mac.doFinal(byteArrayOf(0, 0, 0, 1))
        val sum = last.copyOf()
        fun rounds(count: Int): ByteArray {
            for (i in 0 until count) {
                if (i and 0xFFF == 0) checkInterrupted()
                last = mac.doFinal(last)
                for (k in sum.indices) sum[k] = (sum[k].toInt() xor last[k].toInt()).toByte()
            }
            return sum.copyOf()
        }
        val key = rounds((1 shl shift) - 1)
        val hashKey = rounds(16)
        val long = rounds(16)
        val check = ByteArray(8)
        for (i in long.indices) check[i % 8] = (check[i % 8].toInt() xor long[i].toInt()).toByte()
        return Keys5(key, hashKey, check)
    }

    /** With a password, RAR 5 does not store the checksum itself, which would tell about the file. */
    private fun macOfCrc(crc: Int, hashKey: ByteArray): Int {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(hashKey, "HmacSHA256")) }
        val digest = mac.doFinal(ByteArray(4).also { putLittle(it, 0, crc.toLong(), 4) })
        var value = 0
        for (i in digest.indices) value = value xor (digest[i].toInt() and 0xFF shl 8 * (i and 3))
        return value
    }

    private class Rar5(private val input: Input, private val passwords: List<String>) {
        private class File(val header: Fields, val extraSize: Int) {
            val parts = ArrayList<Volume>()
        }

        private val segments = ArrayList<Segment>()
        private val files = ArrayList<DecryptedFile?>()
        private val known = HashMap<String, Keys5>()
        private var isEncrypted = false
        private var isKeySure = false
        private var hasMain = false

        /** Keys from the salt, and null when none of the passwords is that one. */
        private fun keys(salt: ByteArray, shift: Int, check: ByteArray?): Keys5? {
            if (shift > MAX_KDF_SHIFT) damaged()
            for (password in passwords.asReversed()) {
                val keys = known.getOrPut("$shift ${salt.joinToString()} $password") { keys5(password, salt, shift) }
                if (check == null || check.contentEquals(keys.check)) return keys
            }
            return null
        }

        /** The value to check the password with, if it is not damaged itself. */
        private fun readCheck(fields: Fields): ByteArray? {
            val check = fields.take(8)
            val sum = fields.take(4)
            val digest = MessageDigest.getInstance("SHA-256").digest(check)
            return check.takeIf { sum.indices.all { sum[it] == digest[it] } }
        }

        fun plan(volumes: List<Volume>): Plan? {
            segments += Bytes(SIGNATURE_5)
            var split: File? = null
            for (volume in volumes) {
                var position = volume.start + SIGNATURE_5.size
                if (!input.exactly(volume.start, SIGNATURE_5.size).contentEquals(SIGNATURE_5)) damaged()
                var headerKey: ByteArray? = null
                while (position < volume.end) {
                    checkInterrupted()
                    val (header, next) = header(position, headerKey)
                    val type = header.vint().toInt()
                    val flags = header.vint().toInt()
                    val extraSize = if (flags and 1 != 0) header.vint() else 0
                    val dataSize = if (flags and 2 != 0) header.vint() else 0
                    if (extraSize < 0 || extraSize > header.end - header.at || dataSize < 0) damaged()
                    val dataEnd = minOf(next + dataSize, volume.end)
                    when (type) {
                        1 -> main(header)
                        2 -> {
                            val file = if (flags and 8 != 0) split ?: damaged() else File(header, extraSize.toInt())
                            file.parts += Volume(next, dataEnd)
                            split = file
                            if (flags and 0x10 == 0) {
                                add(file, header, extraSize.toInt())
                                split = null
                            }
                        }
                        4 -> {
                            isEncrypted = true
                            headerKey = headerKey(header)
                        }
                    }
                    // What is after it is not of the archive.
                    if (type == 5) break
                    position = next + dataSize
                }
            }
            // The last volume is missing: what there is of the file.
            split?.let { add(it, it.header, it.extraSize) }
            if (!isEncrypted) return null
            segments += Bytes(block(byteArrayOf(5, 0, 0)))
            return Plan(segments, files)
        }

        private fun headerKey(header: Fields): ByteArray {
            if (header.vint() != 0L) damaged()
            val hasCheck = header.vint().toInt() and 1 != 0
            val shift = header.byte()
            val salt = header.take(16)
            val check = if (hasCheck) readCheck(header) else null
            if (passwords.isEmpty()) throw PasswordException(false)
            if (check != null) isKeySure = true
            return (keys(salt, shift, check) ?: throw PasswordException(true)).key
        }

        /** The header at [position], at its type, and where it ends. */
        private fun header(position: Long, key: ByteArray?): Pair<Fields, Long> {
            val start: ByteArray
            var cipher: Cipher? = null
            if (key == null) {
                start = ByteArray(FILLER)
                if (input.read(position, start, 0, start.size) < 7) throw EOFException()
            } else {
                cipher = aes(key, input.exactly(position, BLOCK))
                start = cipher.update(input.exactly(position + BLOCK, BLOCK))
            }
            val fields = Fields(start, 4, 4 + 3)
            val size = fields.vint()
            if (size <= 0 || size > MAX_HEADER) damaged()
            val end = fields.at + size.toInt()
            val bytes: ByteArray
            val next: Long
            if (cipher == null) {
                bytes = input.exactly(position, end)
                next = position + end
            } else {
                val all = padded(end)
                bytes = if (all == BLOCK) start else start + cipher.update(input.exactly(position + 2 * BLOCK, all - BLOCK))
                next = position + BLOCK + all
            }
            // Without a value to check it with, this is where a wrong password is noticed.
            if (crc32(bytes, 4, end) != i32(bytes, 0)) {
                if (key != null && !isKeySure) throw PasswordException(true)
                damaged()
            }
            if (key != null) isKeySure = true
            return Fields(bytes, fields.at, end) to next
        }

        private fun main(header: Fields) {
            if (hasMain) return
            hasMain = true
            // Of all it says, only that it is solid: it has no volumes now.
            val flags = header.vint().toInt() and 4
            val main = block(byteArrayOf(1, 0, flags.toByte()))
            // To list it, not even that: libarchive would unpack every file to get to the next one.
            val mainToList = block(byteArrayOf(1, 0, 0))
            segments += Bytes(main.size) { if (it.isForData) main else mainToList }
        }

        /** [header] is the last one of the file, with its checksum; the first has how it is encrypted. */
        private fun add(file: File, header: Fields, extraSize: Int) {
            val crypt = Extras(file.header, file.extraSize).crypt
            if (crypt != null) isEncrypted = true
            val extras = Extras(header, extraSize)
            // That of a part that is not the last is of the part itself, and as it is.
            val hasTweakedCrc = extras.crypt?.run { vint(); vint() }?.let { it.toInt() and 2 != 0 } ?: false
            val body = Fields(header.bytes, header.at, header.end - extraSize)
            var fileFlags = body.vint().toInt()
            val unpackedSize = body.vint()
            val attributes = body.vint()
            val time = if (fileFlags and 2 != 0) body.take(4) else ByteArray(0)
            val crc = if (fileFlags and 4 != 0) body.int() else null
            val rest = body.take(body.end - body.at)
            val method = Fields(rest, 0, rest.size).vint().toInt() shr 7 and 7

            var keys: Keys5? = null
            var iv: ByteArray? = null
            var isTweaked = false
            var isSure = false
            if (crypt != null) {
                if (crypt.vint() != 0L) damaged()
                val flags = crypt.vint().toInt()
                isTweaked = hasTweakedCrc
                val shift = crypt.byte()
                val salt = crypt.take(16)
                iv = crypt.take(16)
                val check = if (flags and 1 != 0) readCheck(crypt) else null
                isSure = check != null
                keys = keys(salt, shift, check)
            }
            if (keys == null) isTweaked = false
            val stored = file.parts.sumOf { it.end - it.start }
            val isStored = method == 0 && fileFlags and 8 == 0
            // What fills the last block is at its end, and what is stored is as long as it is.
            val size = if (keys != null && isStored) minOf(stored, unpackedSize) else stored
            val data = Data(size, file.parts, keys?.key, iv)
            if (isTweaked) fileFlags = fileFlags and 4.inv()

            val out = ByteArrayOutputStream()
            out.write(vint(fileFlags.toLong()))
            out.write(vint(unpackedSize))
            out.write(vint(attributes))
            out.write(time)
            if (crc != null && !isTweaked) out.write(ByteArray(4).also { putLittle(it, 0, crc.toLong(), 4) })
            out.write(rest)
            val fields = out.toByteArray()
            val extra = extras.without(isCrypt = keys != null, isHash = isTweaked)
            val isPadded = keys != null && !isStored && size > 0
            // Each file also says that it goes on from the one before: see main().
            val fieldsToList = fields.copyOf()
            (fields.size - rest.size).let { fieldsToList[it] = (fields[it].toInt() and 0x40.inv()).toByte() }
            fun header(size: Long, view: View?) = block(
                byteArrayOf(2, if (extra.isEmpty()) 2 else 3) +
                    (if (extra.isEmpty()) extra else vint(extra.size.toLong())) + wideVint(size) +
                    (if (view?.isForData == false) fieldsToList else fields) + extra
            )
            val headerSize = header(size, null).size
            if (isPadded) {
                val padded = PaddedData(data)
                segments += Bytes(headerSize) { header(padded.sizeIn(it), it) }
                segments += padded
            } else {
                segments += Bytes(headerSize) { header(size, it) }
                segments += data
            }
            files += if (keys == null) null else DecryptedFile(
                crc.takeIf { isTweaked }, keys.hashKey.takeIf { isTweaked }, !isSure
            )
        }

        /** The records at the end of a header. */
        private class Extras(header: Fields, size: Int) {
            private val records = ArrayList<Pair<Long, ByteArray>>()

            init {
                val fields = Fields(header.bytes, header.end - size, header.end)
                while (fields.at < fields.end) {
                    val start = fields.at
                    val length = fields.vint()
                    if (length <= 0 || length > fields.end - fields.at) damaged()
                    val end = fields.at + length.toInt()
                    records += fields.vint() to fields.bytes.copyOfRange(start, end)
                    fields.at = end
                }
            }

            /** How the data is encrypted, or null. */
            val crypt: Fields?
                get() = records.firstOrNull { it.first == 1L }?.second?.let { record ->
                    Fields(record, 0, record.size).apply { vint(); vint() }
                }

            fun without(isCrypt: Boolean, isHash: Boolean): ByteArray {
                val out = ByteArrayOutputStream()
                for ((type, record) in records) if (!(type == 1L && isCrypt || type == 2L && isHash)) out.write(record)
                return out.toByteArray()
            }
        }

        /**
         * Compressed data that is padded. The header says how long it is without what fills its last
         * block, and there begin other blocks, that nobody has to understand, up to the next file.
         */
        private class PaddedData(private val data: Data) : Segment(data.size + FILLER) {
            override fun read(view: View, position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
                val dataSize = sizeIn(view)
                if (position < dataSize) {
                    return data.read(view, position, buffer, offset, minOf(length.toLong(), dataSize - position).toInt())
                }
                val bytes = filling((size - dataSize).toInt())
                val from = (position - dataSize).toInt()
                val count = minOf(length, bytes.size - from)
                bytes.copyInto(buffer, offset, from, from + count)
                return count
            }

            fun sizeIn(view: View): Long = if (view.isForData) data.exactSize(view.input) else data.size
        }

        companion object {
            /** A block with [body], from its type on: its checksum and its size go before. */
            fun block(body: ByteArray): ByteArray {
                val size = vint(body.size.toLong())
                val bytes = ByteArray(4) + size + body
                putLittle(bytes, 0, crc32(bytes, 4, bytes.size).toLong(), 4)
                return bytes
            }

            /**
             * [size] bytes of unknown blocks to skip. Each has only its type and its flags, and it is
             * the type that takes more or less: libarchive does not skip anything else there is in
             * them, and would read it as the next header.
             */
            fun filling(size: Int): ByteArray {
                val count = (size + 13) / 14
                val out = ByteArrayOutputStream(size)
                for (i in 0 until count) {
                    val typeSize = size * (i + 1) / count - size * i / count - 6
                    val type = ByteArray(typeSize) { if (it < typeSize - 1) 0x80.toByte() else 0 }
                    type[0] = (type[0].toInt() or 0x7F).toByte()
                    out.write(block(type + 4))
                }
                return out.toByteArray()
            }

            fun vint(value: Long): ByteArray {
                val out = ByteArrayOutputStream()
                var left = value
                do {
                    val byte = (left and 0x7F).toInt()
                    left = left ushr 7
                    out.write(if (left != 0L) byte or 0x80 else byte)
                } while (left != 0L)
                return out.toByteArray()
            }

            /** Always of the same size, whatever the number. */
            fun wideVint(value: Long): ByteArray =
                ByteArray(8) { i -> ((value ushr 7 * i and 0x7F).toInt() or if (i < 7) 0x80 else 0).toByte() }
        }
    }

    // RAR 3 and 4.

    private class Keys4(val key: ByteArray, val iv: ByteArray)

    private fun keys4(password: String, salt: ByteArray): Keys4 {
        val seed = password.toByteArray(Charsets.UTF_16LE) + salt
        val digest = MessageDigest.getInstance("SHA-1")
        val iv = ByteArray(16)
        val rounds = 0x40000
        val group = 0x100
        // From 64 bytes on, those programs spoil the password while they digest it.
        val spoiler = if (seed.size >= 64) Spoiler(seed) else null
        val bytes = ByteArray((seed.size + 3) * group)
        var at = 0
        for (i in 0 until rounds) {
            if (spoiler != null) spoiler.next(bytes, at) else seed.copyInto(bytes, at)
            at += seed.size
            putLittle(bytes, at, i.toLong(), 3)
            at += 3
            val isMark = i % (rounds / 16) == 0
            if (isMark || at == bytes.size) {
                digest.update(bytes, 0, at)
                at = 0
                if (isMark) {
                    checkInterrupted()
                    iv[i / (rounds / 16)] = (digest.clone() as MessageDigest).digest()[19]
                }
            }
        }
        digest.update(bytes, 0, at)
        val result = digest.digest()
        return Keys4(ByteArray(16) { result[it / 4 * 4 + 3 - it % 4] }, iv)
    }

    /**
     * The SHA-1 of RAR 3 writes what it works with over the blocks of 64 bytes that it takes straight
     * from the password, which changes it for the next round.
     */
    private class Spoiler(private val seed: ByteArray) {
        private var count = 0L
        private val words = IntArray(80)

        fun next(bytes: ByteArray, at: Int) {
            seed.copyInto(bytes, at)
            val used = (count and 63).toInt()
            count += seed.size + 3
            var i = 64 - used
            // The first block is completed in a copy, which stays as it was.
            if (used + seed.size <= 63) return
            while (i + 63 < seed.size) {
                for (k in 0 until 16) words[k] = Integer.reverseBytes(i32(seed, i + 4 * k))
                for (k in 16 until 80) {
                    words[k] = Integer.rotateLeft(words[k - 3] xor words[k - 8] xor words[k - 14] xor words[k - 16], 1)
                }
                for (k in 0 until 16) putLittle(seed, i + 4 * k, words[64 + k].toLong(), 4)
                i += 64
            }
        }
    }

    private class Rar4(private val input: Input, private val passwords: List<String>) {
        private class File(val header: ByteArray) {
            val parts = ArrayList<Volume>()
        }

        private val segments = ArrayList<Segment>()
        private val files = ArrayList<DecryptedFile?>()
        private val known = HashMap<String, Keys4>()
        private var password: String? = null
        private var isEncrypted = false
        private var hasMain = false

        private fun keys(password: String, salt: ByteArray): Keys4 =
            known.getOrPut("${salt.joinToString()} $password") { keys4(password, salt) }

        fun plan(volumes: List<Volume>): Plan? {
            segments += Bytes(SIGNATURE_4)
            var split: File? = null
            for (volume in volumes) {
                var position = volume.start + SIGNATURE_4.size
                if (!input.exactly(volume.start, SIGNATURE_4.size).contentEquals(SIGNATURE_4)) damaged()
                var hasEncryptedHeaders = false
                while (position + 7 <= volume.end) {
                    checkInterrupted()
                    val (header, next) = if (hasEncryptedHeaders) encryptedHeader(position) else plainHeader(position)
                    val type = header[2].toInt() and 0xFF
                    val flags = u16(header, 3)
                    val isFile = type == 0x74 || type == 0x7A
                    if (isFile && header.size < if (flags and 0x100 != 0) 40 else 32) damaged()
                    val dataSize = when {
                        isFile -> u32(header, 7) or if (flags and 0x100 != 0) u32(header, 32) shl 32 else 0
                        flags and 0x8000 != 0 && header.size >= 11 -> u32(header, 7)
                        else -> 0
                    }
                    if (dataSize < 0) damaged()
                    if (type == 0x73) {
                        hasEncryptedHeaders = flags and 0x80 != 0
                        if (hasEncryptedHeaders) {
                            isEncrypted = true
                            if (passwords.isEmpty()) throw PasswordException(false)
                        }
                        main(flags)
                    } else if (type == 0x74) {
                        val file = if (flags and 1 != 0) split ?: damaged() else File(header)
                        file.parts += Volume(next, minOf(next + dataSize, volume.end))
                        split = file
                        if (flags and 2 == 0) {
                            add(file, header)
                            split = null
                        }
                    }
                    if (type == 0x7B) break
                    position = next + dataSize
                }
            }
            split?.let { add(it, it.header) }
            if (!isEncrypted) return null
            segments += Bytes(finish(byteArrayOf(0, 0, 0x7B, 0, 0x40, 0, 0)))
            return Plan(segments, files)
        }

        private fun plainHeader(position: Long): Pair<ByteArray, Long> {
            val size = u16(input.exactly(position, 7), 5)
            if (size < 7) damaged()
            val header = input.exactly(position, size)
            if (header[2].toInt() == 0x74 && !isIntact(header, size)) damaged()
            return header to position + size
        }

        private fun isIntact(header: ByteArray, size: Int) = crc32(header, 2, size) and 0xFFFF == u16(header, 0)

        private fun encryptedHeader(position: Long): Pair<ByteArray, Long> {
            val salt = input.exactly(position, 8)
            val first = input.exactly(position + 8, BLOCK)
            // The one that opened the header before this, if there was one.
            for (password in password?.let { listOf(it) } ?: passwords.asReversed()) {
                val keys = keys(password, salt)
                val cipher = aes(keys.key, keys.iv)
                val start = cipher.update(first)
                val size = u16(start, 5)
                val all = padded(size)
                if (size < 7 || position + 8 + all > input.size) continue
                val header = if (all == BLOCK) start else start + cipher.update(input.exactly(position + 8 + BLOCK, all - BLOCK))
                if (!isIntact(header, size)) continue
                this.password = password
                return header.copyOf(size) to position + 8 + all
            }
            if (password != null) damaged()
            throw PasswordException(true)
        }

        private fun main(flags: Int) {
            if (hasMain) return
            hasMain = true
            fun header(flags: Int) = finish(ByteArray(13).apply {
                this[2] = 0x73
                this[3] = flags.toByte()
            })
            val main = header(flags and 8)
            // libarchive does not unpack the solid ones, but it can list them.
            val mainToList = header(0)
            segments += Bytes(main.size) { if (it.isForData) main else mainToList }
        }

        /** Sets the size and the checksum of [header]. */
        private fun finish(header: ByteArray): ByteArray {
            putLittle(header, 5, header.size.toLong(), 2)
            putLittle(header, 0, crc32(header, 2, header.size).toLong(), 2)
            return header
        }

        private fun add(file: File, last: ByteArray) {
            val first = file.header
            val isLocked = u16(first, 3) and 4 != 0
            if (isLocked) isEncrypted = true
            // Older ones are encrypted in another way.
            val password = (password ?: passwords.lastOrNull()).takeIf { isLocked && first[24].toInt() and 0xFF >= 29 }
            var flags = u16(last, 3)
            val isLarge = flags and 0x100 != 0
            val fieldsEnd = if (isLarge) 40 else 32
            val nameEnd = fieldsEnd + u16(last, 26)
            val saltEnd = nameEnd + if (flags and 0x400 != 0) 8 else 0
            if (saltEnd > last.size) damaged()
            val keys = password?.let { keys(it, saltOf(first)) }
            val unpackedSize = u32(last, 11) or if (isLarge) u32(last, 36) shl 32 else 0
            val stored = file.parts.sumOf { it.end - it.start }
            val isStored = last[25].toInt() == 0x30
            val size = if (keys != null && isStored) minOf(stored, unpackedSize) else stored
            flags = flags and 3.inv() or 0x100
            if (keys != null) flags = flags and 0x404.inv()
            val high = ByteArray(8)
            putLittle(high, 0, size ushr 32, 4)
            putLittle(high, 4, unpackedSize ushr 32, 4)
            val name = last.copyOfRange(fieldsEnd, if (keys != null) nameEnd else saltEnd)
            val header = last.copyOf(32) + high + name + last.copyOfRange(saltEnd, last.size)
            putLittle(header, 3, flags.toLong(), 2)
            putLittle(header, 7, size, 4)
            finish(header)
            // Each file also says that it goes on from the one before: see main().
            val headerToList = header.copyOf()
            putLittle(headerToList, 3, (flags and 0x10.inv()).toLong(), 2)
            finish(headerToList)
            segments += Bytes(header.size) { if (it.isForData) header else headerToList }
            segments += Data(size, file.parts, keys?.key, keys?.iv)
            files += if (keys == null) null else DecryptedFile(i32(last, 16), null, true)
        }

        private fun saltOf(header: ByteArray): ByteArray {
            val flags = u16(header, 3)
            if (flags and 0x400 == 0) return ByteArray(0)
            val start = (if (flags and 0x100 != 0) 40 else 32) + u16(header, 26)
            if (start + 8 > header.size) damaged()
            return header.copyOfRange(start, start + 8)
        }
    }
}
