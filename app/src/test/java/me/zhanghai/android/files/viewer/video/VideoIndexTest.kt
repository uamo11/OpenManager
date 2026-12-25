package me.zhanghai.android.files.viewer.video

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/** Videos without an index, built byte by byte: 20 s, a key frame every 2 s and 10 frames between them. */
class VideoIndexTest {
    private val random = java.util.Random(7)

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private fun number(value: Long, size: Int) = ByteArray(size) { (value shr (8 * (size - 1 - it))).toByte() }
    private fun frame(size: Int) = ByteArray(size).also { random.nextBytes(it) }
    private fun join(vararg parts: ByteArray) = ByteArrayOutputStream().apply { parts.forEach { write(it) } }.toByteArray()

    private fun scan(content: ByteArray): VideoIndex? {
        val file = File.createTempFile("om_index", ".bin")
        try {
            file.writeBytes(content)
            return VideoIndex.scan(file)
        } finally {
            file.delete()
        }
    }

    private val expectedTimes = LongArray(10) { it * 2_000_000L }

    private class Built(val content: ByteArray, val positions: LongArray)

    // Matroska

    private fun element(id: Long, content: ByteArray, isSizeKnown: Boolean = true): ByteArray {
        var idSize = 4
        while (idSize > 1 && id shr (8 * (idSize - 1)) == 0L) idSize--
        val size = if (isSizeKnown) number((1L shl 56) or content.size.toLong(), 8) else bytes(1, 255, 255, 255, 255, 255, 255, 255)
        return join(number(id, idSize), size, content)
    }

    private fun block(track: Int, timeMs: Int, isKey: Boolean, inGroup: Boolean): ByteArray {
        val head = join(bytes(0x80 or track), number(timeMs.toLong() and 0xFFFF, 2))
        val data = frame(300 + random.nextInt(6000))
        if (!inGroup) return element(0xA3, join(head, bytes(if (isKey) 0x80 else 0), data))
        val reference = if (isKey) ByteArray(0) else element(0xFB, bytes(0x81))
        return element(0xA0, join(element(0xA1, join(head, bytes(0), data)), reference))
    }

    private fun matroska(isSizeKnown: Boolean, inGroups: Boolean): Built {
        val head = join(
            element(0x1549A966, element(0x2AD7B1, number(1_000_000, 3))),
            element(
                0x1654AE6B, join(
                    element(0xAE, join(element(0xD7, bytes(1)), element(0x83, bytes(2)))),
                    element(0xAE, join(element(0xD7, bytes(2)), element(0x83, bytes(1))))
                )
            )
        )
        val start = join(element(0x1A45DFA3, element(0x4282, "webm".toByteArray())), bytes(0x18, 0x53, 0x80, 0x67, 1, 255, 255, 255, 255, 255, 255, 255), head)
        val out = ByteArrayOutputStream().apply { write(start) }
        val positions = ArrayList<Long>()
        for (second in 0 until 20) {
            // The clusters of the odd seconds start in between key frames: not a place to jump to.
            val isKeyCluster = second % 2 == 0
            if (isKeyCluster) positions.add(out.size().toLong())
            var content = element(0xE7, number(second * 1000L, 2))
            for (i in 0 until 5) {
                content = join(content, block(1, i * 200, true, inGroups), block(2, i * 200, isKeyCluster && i == 0, inGroups))
            }
            out.write(element(0x1F43B675, content, isSizeKnown))
        }
        return Built(out.toByteArray(), positions.toLongArray())
    }

    @Test
    fun matroskaWithoutCues() {
        for (isSizeKnown in listOf(true, false)) for (inGroups in listOf(false, true)) {
            val built = matroska(isSizeKnown, inGroups)
            val index = scan(built.content)!!
            assertArrayEquals(built.positions, index.positions)
            assertArrayEquals(expectedTimes, index.timesUs)
            assertEquals(19_800_000L, index.durationUs)
        }
    }

    @Test
    fun aRecordingCutShortKeepsWhatItHas() {
        val built = matroska(true, false)
        val end = built.positions[6].toInt() + 3000
        val index = scan(built.content.copyOf(end))!!
        assertArrayEquals(built.positions.copyOf(index.positions.size), index.positions)
        assert(index.positions.size in 6..7)
    }

    // FLV

    private fun tag(type: Int, timeMs: Int, content: ByteArray) = join(
        bytes(type), number(content.size.toLong(), 3), number(timeMs.toLong() and 0xFFFFFF, 3), bytes(timeMs ushr 24, 0, 0, 0),
        content, number(content.size + 11L, 4)
    )

    private fun flv(startMs: Int, metadata: ByteArray?): Built {
        val out = ByteArrayOutputStream()
        out.write(join("FLV".toByteArray(), bytes(1, 5), number(9, 4), number(0, 4)))
        metadata?.let { out.write(tag(18, 0, it)) }
        out.write(tag(9, startMs, bytes(0x17, 0, 0, 0, 0, 1)))
        out.write(tag(8, startMs, bytes(0xAF, 0, 0x12, 0x10)))
        val positions = ArrayList<Long>()
        for (i in 0 until 100) {
            val isKey = i % 10 == 0
            if (isKey) positions.add(out.size().toLong())
            out.write(tag(9, startMs + i * 200, join(bytes(if (isKey) 0x17 else 0x27, 1, 0, 0, 0), frame(200 + random.nextInt(9000)))))
            out.write(tag(8, startMs + i * 200, join(bytes(0xAF, 1), frame(200))))
        }
        return Built(out.toByteArray(), positions.toLongArray())
    }

    @Test
    fun flvWithoutKeyframeList() {
        // Without its duration the player counts from the first frame, whatever its time is.
        for (built in listOf(flv(0, null), flv(20_000_000, null), flv(0, "onMetaData duration".toByteArray()))) {
            val index = scan(built.content)!!
            assertArrayEquals(built.positions, index.positions)
            assertArrayEquals(expectedTimes, index.timesUs)
            assertEquals(19_800_000L, index.durationUs)
        }
    }

    // MP4

    private fun box(name: String, vararg content: ByteArray): ByteArray {
        val joined = join(*content)
        return join(number(joined.size + 8L, 4), name.toByteArray(), joined)
    }

    private fun track(id: Int, scale: Long, handler: String) = box(
        "trak",
        box("tkhd", number(0, 4), number(0, 8), number(id.toLong(), 4), number(0, 60)),
        box(
            "mdia", box("mdhd", number(0, 4), number(0, 8), number(scale, 4), number(0, 8)),
            box("hdlr", number(0, 4), number(0, 4), handler.toByteArray(), number(0, 13))
        )
    )

    private fun fragment(id: Int, time: Long, count: Int, duration: Long, isKey: Boolean) = box(
        "traf",
        box("tfhd", number(0x020008L, 4), number(id.toLong(), 4), number(duration, 4)),
        box("tfdt", number(0x01000000L, 4), number(time, 8)),
        box("trun", number(0x000004L, 4), number(count.toLong(), 4), number(if (isKey) 0x02000000L else 0x01010000L, 4))
    )

    @Test
    fun fragmentedMp4WithoutSidx() {
        val out = ByteArrayOutputStream()
        out.write(box("ftyp", "iso5".toByteArray(), number(0, 4)))
        out.write(box("moov", track(1, 48_000, "soun"), track(2, 90_000, "vide")))
        val positions = ArrayList<Long>()
        for (second in 0 until 20) {
            val isKey = second % 2 == 0
            if (isKey) positions.add(out.size().toLong())
            out.write(
                box(
                    "moof", fragment(1, second * 48_000L, 5, 9_600, true),
                    fragment(2, second * 90_000L, 5, 18_000, isKey)
                )
            )
            out.write(box("mdat", frame(9000)))
        }
        val index = scan(out.toByteArray())!!
        assertArrayEquals(positions.toLongArray(), index.positions)
        assertArrayEquals(expectedTimes, index.timesUs)
        assertEquals(20_000_000L, index.durationUs)
    }

    @Test
    fun otherFilesHaveNoIndex() {
        assertNull(scan(ByteArray(0)))
        assertNull(scan(ByteArray(5000)))
        assertNull(scan("Just some text that is longer than a header".toByteArray()))
        // Broken after the start: neither an error nor an endless loop.
        for (seed in 0 until 300) {
            val built = if (seed % 2 == 0) matroska(seed % 4 == 0, false) else flv(0, null)
            val broken = built.content.copyOf(20_000)
            repeat(40) { broken[20 + random.nextInt(broken.size - 20)] = random.nextInt(256).toByte() }
            scan(broken)
        }
    }
}
