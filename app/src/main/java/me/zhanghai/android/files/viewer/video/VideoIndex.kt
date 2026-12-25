package me.zhanghai.android.files.viewer.video

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile

/**
 * Where each key frame of a video starts, found by walking its container when the file has no index
 * of its own: recordings cut short, streams saved as they came and what many downloaders write
 * (Matroska without Cues, fragmented MP4 without sidx or mfra, FLV without a keyframe list). Without
 * it the player can only start them over.
 *
 * Only the headers are read, not the frames.
 */
class VideoIndex private constructor(
    val positions: LongArray,
    val timesUs: LongArray,
    val durationUs: Long
) {
    companion object {
        /** Null if the container is another one, or there is nothing to jump to. */
        fun scan(file: File, isCancelled: () -> Boolean = { false }): VideoIndex? =
            Input(file, isCancelled).use { input ->
                val points = Points()
                when {
                    input.length < 16 -> return null
                    input.uint32(0) == EBML -> MatroskaScan(input, points).run()
                    input.uint32(0) ushr 8 == FLV -> scanFlv(input, points)
                    input.uint32(4) in MP4_FIRST_BOXES -> Mp4Scan(input, points).run()
                    else -> return null
                }
                if (points.size < 2) return null
                VideoIndex(points.positions(), points.times(), maxOf(points.endUs, points.lastUs))
            }

        private const val EBML = 0x1A45DFA3L
        private const val FLV = 0x464C56L
        private val MP4_FIRST_BOXES = listOf("ftyp", "styp", "moov", "free", "skip").map { box(it) }

        internal fun box(name: String): Long = name.fold(0L) { value, char -> (value shl 8) or char.code.toLong() }

        private fun scanFlv(input: Input, points: Points) {
            var position = input.uint32(5) + 4
            // The player counts from the first frame unless the file states its duration.
            var firstMs = -1L
            var hasDuration = false
            while (position + 11 <= input.length && !input.isCancelled()) {
                val type = input.uint8(position)
                val size = input.uint24(position + 1)
                val timeMs = input.uint24(position + 4) or (input.uint8(position + 7) shl 24).toLong()
                val data = position + 11
                if (type == 18 && firstMs < 0) {
                    hasDuration = input.contains(data, minOf(size, 4096L).toInt(), "duration")
                } else if ((type == 8 || type == 9) && size > 1 && data + size <= input.length) {
                    val first = input.uint8(data)
                    val second = input.uint8(data + 1)
                    val isEnhanced = type == 9 && first and 0x80 != 0
                    // Decoder settings, not a frame.
                    val isHeader = when {
                        type == 8 -> first shr 4 == 10 && second == 0
                        isEnhanced -> first and 0x0F == 0
                        else -> (first and 0x0F == 7 || first and 0x0F == 12) && second == 0
                    }
                    if (!isHeader) {
                        if (firstMs < 0) firstMs = if (hasDuration) 0 else timeMs
                        val timeUs = (timeMs - firstMs) * 1000
                        val frameType = if (isEnhanced) (first shr 4) and 7 else first shr 4
                        if (type == 9 && frameType == 1) points.add(position, timeUs)
                        points.endUs = maxOf(points.endUs, timeUs)
                    }
                }
                position = data + size + 4
            }
        }
    }

    internal class Points {
        private var positions = LongArray(256)
        private var times = LongArray(256)
        var size = 0
            private set
        var endUs = 0L
        val lastUs: Long
            get() = if (size == 0) 0 else times[size - 1]

        /** Times have to grow for the player to search them. */
        fun add(position: Long, timeUs: Long) {
            if (timeUs < 0 || (size > 0 && timeUs <= times[size - 1])) return
            if (size == positions.size) {
                positions = positions.copyOf(size * 2)
                times = times.copyOf(size * 2)
            }
            positions[size] = position
            times[size++] = timeUs
        }

        fun positions(): LongArray = positions.copyOf(size)
        fun times(): LongArray = times.copyOf(size)
    }

    /** Reads small pieces far apart: a small buffer, so that skipping frames does not read them. */
    internal class Input(file: File, val isCancelled: () -> Boolean) : Closeable {
        private val file = RandomAccessFile(file, "r")
        val length: Long = this.file.length()
        private val buffer = ByteArray(4096)
        private var start = 0L
        private var count = 0

        fun uint8(position: Long): Int {
            if (position < start || position >= start + count) {
                if (position < 0 || position >= length) throw EOFException()
                file.seek(position)
                count = file.read(buffer).coerceAtLeast(0)
                start = position
                if (count == 0) throw EOFException()
            }
            return buffer[(position - start).toInt()].toInt() and 0xFF
        }

        fun uint(position: Long, bytes: Int): Long {
            var value = 0L
            for (i in 0 until bytes) value = (value shl 8) or uint8(position + i).toLong()
            return value
        }

        fun uint24(position: Long): Long = uint(position, 3)
        fun uint32(position: Long): Long = uint(position, 4)

        fun contains(position: Long, size: Int, text: String): Boolean {
            val end = minOf(position + size, length) - text.length
            var at = position
            while (at <= end) {
                if (text.indices.all { uint8(at + it) == text[it].code }) return true
                at++
            }
            return false
        }

        override fun close() = file.close()
    }

    private class MatroskaScan(private val input: Input, private val points: Points) {
        private var timecodeScale = 1_000_000L
        private var videoTrack = -1L
        private var elementId = 0L
        private var elementSize = 0L

        private var cluster = -1L
        private var clusterTime = -1L
        private var isClusterKnown = false
        /** End of the cluster being walked, if it says so; and where walking the last one stopped. */
        private var clusterEnd = -1L
        private var skippedFrom = -1L

        fun run() {
            walk(0, input.length)
            // The length of the video: the last frame of the last cluster.
            if (skippedFrom >= 0 && !input.isCancelled()) {
                clusterEnd = -1
                walk(skippedFrom, input.length)
            }
        }

        private fun walk(from: Long, to: Long) {
            // Segment and the clusters of a live recording have no size: their children are walked
            // as if they were on the same level, which works for those with one too.
            var position = from
            while (position < to && !input.isCancelled()) {
                val data = try {
                    readHeader(position)
                } catch (e: EOFException) {
                    break
                }
                if (data < 0) break
                val isUnknown = elementSize == UNKNOWN
                val end = if (isUnknown) input.length else data + elementSize
                try {
                    when (elementId) {
                        SEGMENT -> { position = data; continue }
                        CLUSTER -> {
                            cluster = position
                            clusterTime = -1
                            isClusterKnown = false
                            clusterEnd = if (isUnknown) -1 else end
                            skippedFrom = -1
                            position = data
                            continue
                        }
                        INFO -> children(data, end) { id, at, size ->
                            if (id == TIMECODE_SCALE) timecodeScale = input.uint(at, size.toInt())
                        }
                        TRACKS -> children(data, end) { id, at, size ->
                            if (id == TRACK_ENTRY) readTrack(at, at + size)
                        }
                        TIMECODE -> clusterTime = input.uint(data, elementSize.toInt())
                        SIMPLE_BLOCK -> readBlock(data, end, true)
                        BLOCK_GROUP -> readGroup(data, end)
                    }
                } catch (e: EOFException) {
                    // Cut short here: what was found so far still counts.
                    break
                }
                if (isUnknown) break
                position = end
                // Its other frames are not needed.
                if (isClusterKnown && clusterEnd > position) {
                    skippedFrom = position
                    position = clusterEnd
                }
            }
        }

        /** Returns where the data starts, or -1 if this is not an element. */
        private fun readHeader(position: Long): Long {
            val first = input.uint8(position)
            val idLength = Integer.numberOfLeadingZeros(first) - 23
            if (idLength > 4) return -1
            elementId = input.uint(position, idLength)
            val at = position + idLength
            val sizeLength = Integer.numberOfLeadingZeros(input.uint8(at)) - 23
            if (sizeLength > 8) return -1
            val mask = (1L shl (7 * sizeLength)) - 1
            val size = input.uint(at, sizeLength) and mask
            elementSize = if (size == mask) UNKNOWN else size
            return at + sizeLength
        }

        private inline fun children(from: Long, to: Long, action: (Long, Long, Long) -> Unit) {
            var position = from
            while (position < to) {
                val data = readHeader(position)
                if (data < 0 || elementSize == UNKNOWN) return
                val size = elementSize
                action(elementId, data, size)
                position = data + size
            }
        }

        private fun readTrack(from: Long, to: Long) {
            var number = -1L
            var type = -1L
            children(from, to) { id, at, size ->
                if (id == TRACK_NUMBER) number = input.uint(at, size.toInt())
                if (id == TRACK_TYPE) type = input.uint(at, size.toInt())
            }
            if (type == 1L && videoTrack < 0) videoTrack = number
        }

        private fun readGroup(from: Long, to: Long) {
            var block = -1L
            var blockEnd = -1L
            var isKey = true
            children(from, to) { id, at, size ->
                if (id == BLOCK) {
                    block = at
                    blockEnd = at + size
                }
                if (id == REFERENCE) isKey = false
            }
            if (block >= 0) readBlock(block, blockEnd, false, isKey)
        }

        private fun readBlock(data: Long, end: Long, isSimple: Boolean, isKeyGroup: Boolean = false) {
            val numberLength = Integer.numberOfLeadingZeros(input.uint8(data)) - 23
            if (numberLength > 8 || clusterTime < 0 || data + numberLength + 3 > end) return
            val track = input.uint(data, numberLength) and ((1L shl (7 * numberLength)) - 1)
            val time = clusterTime + input.uint(data + numberLength, 2).toShort()
            val timeUs = time * timecodeScale / 1000
            if (end <= input.length) points.endUs = maxOf(points.endUs, timeUs)
            if (isClusterKnown || (videoTrack >= 0 && track != videoTrack)) return
            // The first frame of the cluster says whether playing can start there.
            isClusterKnown = true
            val isKey = if (isSimple) input.uint8(data + numberLength + 2) and 0x80 != 0 else isKeyGroup
            if (isKey) points.add(cluster, timeUs)
        }

        companion object {
            private const val UNKNOWN = -1L
            private const val SEGMENT = 0x18538067L
            private const val CLUSTER = 0x1F43B675L
            private const val INFO = 0x1549A966L
            private const val TIMECODE_SCALE = 0x2AD7B1L
            private const val TRACKS = 0x1654AE6BL
            private const val TRACK_ENTRY = 0xAEL
            private const val TRACK_NUMBER = 0xD7L
            private const val TRACK_TYPE = 0x83L
            private const val TIMECODE = 0xE7L
            private const val SIMPLE_BLOCK = 0xA3L
            private const val BLOCK_GROUP = 0xA0L
            private const val BLOCK = 0xA1L
            private const val REFERENCE = 0xFBL
        }
    }

    private class Mp4Scan(private val input: Input, private val points: Points) {
        private var trackId = -1L
        private var timescale = 0L
        private var isVideo = false

        fun run() {
            try {
                boxes(0, input.length) { type, position, data, end ->
                    if (type == MOOV) {
                        boxes(data, end) { child, _, from, to -> if (child == TRAK) readTrack(from, to) }
                    } else if (type == MOOF && timescale > 0) {
                        boxes(data, end) { child, _, from, to -> if (child == TRAF) readFragment(position, from, to) }
                    }
                }
            } catch (e: EOFException) {
                // Cut short here: what was found so far still counts.
            }
        }

        private inline fun boxes(from: Long, to: Long, action: (Long, Long, Long, Long) -> Unit) {
            var position = from
            while (position + 8 <= to && !input.isCancelled()) {
                var size = input.uint32(position)
                val type = input.uint32(position + 4)
                var data = position + 8
                if (size == 1L) {
                    size = input.uint(position + 8, 8)
                    data += 8
                } else if (size == 0L) {
                    size = to - position
                }
                if (size < data - position) return
                action(type, position, data, minOf(position + size, to))
                position += size
            }
        }

        private fun readTrack(from: Long, to: Long) {
            var id = -1L
            var scale = 0L
            var video = false
            boxes(from, to) { type, _, data, end ->
                if (type == TKHD) id = input.uint32(data + if (input.uint8(data) == 1) 20 else 12)
                if (type == MDIA) boxes(data, end) { child, _, at, _ ->
                    if (child == MDHD) scale = input.uint32(at + if (input.uint8(at) == 1) 20 else 12)
                    if (child == HDLR) video = input.uint32(at + 8) == VIDE
                }
            }
            if (scale > 0 && (trackId < 0 || (video && !isVideo))) {
                trackId = id
                timescale = scale
                isVideo = video
            }
        }

        private fun readFragment(moof: Long, from: Long, to: Long) {
            var id = -1L
            var time = -1L
            var defaultDuration = 0L
            var defaultFlags = 0L
            var duration = 0L
            var isFirstRun = true
            var isKey = true
            boxes(from, to) { type, _, data, _ ->
                val flags = input.uint24(data + 1).toInt()
                when (type) {
                    TFHD -> {
                        id = input.uint32(data + 4)
                        var at = data + 8
                        if (flags and 0x01 != 0) at += 8
                        if (flags and 0x02 != 0) at += 4
                        if (flags and 0x08 != 0) { defaultDuration = input.uint32(at); at += 4 }
                        if (flags and 0x10 != 0) at += 4
                        if (flags and 0x20 != 0) defaultFlags = input.uint32(at)
                    }
                    TFDT -> time = if (input.uint8(data) == 1) input.uint(data + 4, 8) else input.uint32(data + 4)
                    TRUN -> if (id == trackId) {
                        val count = input.uint32(data + 4)
                        var at = data + 8
                        if (flags and 0x001 != 0) at += 4
                        var sampleFlags = defaultFlags
                        val hasFirstFlags = flags and 0x004 != 0
                        if (hasFirstFlags) { sampleFlags = input.uint32(at); at += 4 }
                        val hasDuration = flags and 0x100 != 0
                        val hasSize = flags and 0x200 != 0
                        val hasFlags = flags and 0x400 != 0
                        if (hasFlags && !hasFirstFlags && count > 0) {
                            sampleFlags = input.uint32(at + (if (hasDuration) 4 else 0) + if (hasSize) 4 else 0)
                        }
                        if (isFirstRun) {
                            isKey = !isVideo || sampleFlags and NOT_KEY == 0L
                            isFirstRun = false
                        }
                        if (hasDuration) {
                            val step = 4L * (1 + (if (hasSize) 1 else 0) + (if (hasFlags) 1 else 0) +
                                if (flags and 0x800 != 0) 1 else 0)
                            for (i in 0 until count) duration += input.uint32(at + i * step)
                        } else {
                            duration += count * defaultDuration
                        }
                    }
                }
            }
            // Without its time the player could not tell where it is after the jump either.
            if (id != trackId || time < 0) return
            if (isKey && !isFirstRun) points.add(moof, toUs(time))
            points.endUs = maxOf(points.endUs, toUs(time + duration))
        }

        private fun toUs(time: Long): Long = time / timescale * 1_000_000 + time % timescale * 1_000_000 / timescale

        companion object {
            private const val NOT_KEY = 0x10000L
            private val MOOV = box("moov")
            private val TRAK = box("trak")
            private val TKHD = box("tkhd")
            private val MDIA = box("mdia")
            private val MDHD = box("mdhd")
            private val HDLR = box("hdlr")
            private val VIDE = box("vide")
            private val MOOF = box("moof")
            private val TRAF = box("traf")
            private val TFHD = box("tfhd")
            private val TFDT = box("tfdt")
            private val TRUN = box("trun")
        }
    }
}
