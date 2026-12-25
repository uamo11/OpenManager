package me.zhanghai.android.files.util

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.Charset

class LineEndingsTest {
    @Test
    fun everyLineEndingBecomesLf() {
        assertEquals("a\nb\nc\n\nd", String(LineEndings.toLf("a\r\nb\rc\n\r\nd".toByteArray())))
        assertEquals("\n\n\n", String(LineEndings.toLf("\r\r\n\r".toByteArray())))
    }

    @Test
    fun otherEncodingsKeepTheirBytes() {
        for ((name, text) in listOf(
            "GBK" to "echo 你好", "Shift_JIS" to "echo 表示ソ", "ISO-8859-1" to "echo señal",
            "windows-1251" to "echo привет"
        )) {
            val charset = Charset.forName(name)
            assertArrayEquals(
                name, "$text\n$text\n".toByteArray(charset),
                LineEndings.toLf("$text\r\n$text\r\n".toByteArray(charset))
            )
        }
    }

    @Test
    fun nothingToChangeReturnsTheSameArray() {
        val lf = "a\nb\n".toByteArray()
        assertSame(lf, LineEndings.toLf(lf))
        val binary = byteArrayOf(0x7F, 0x45, 0, 0x0D, 0x0A, 1)
        assertSame(binary, LineEndings.toLf(binary))
        val utf16 = "a\r\nb".toByteArray(Charsets.UTF_16LE)
        assertSame(utf16, LineEndings.toLf(utf16))
    }

    @Test
    fun linesAreCountedAcrossReads() {
        // One byte per read: the CR and the LF of a pair never come together.
        val slow = object : InputStream() {
            private val source = ByteArrayInputStream("a\r\nb\nc".toByteArray())
            override fun read(): Int = source.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = source.read(b, off, 1)
        }
        val summary = LineEndings.summarize(slow)
        assertEquals(2, summary.lineCount)
        assertTrue(summary.hasCrlf)
        val single = LineEndings.summarize("one line".byteInputStream())
        assertEquals(1, single.lineCount)
        assertFalse(single.hasCrlf)
        assertEquals(0, LineEndings.summarize("".byteInputStream()).lineCount)
    }
}
