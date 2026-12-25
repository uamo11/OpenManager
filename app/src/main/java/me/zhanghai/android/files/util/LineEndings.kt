/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import java8.nio.file.Files
import java8.nio.file.Path
import java.io.IOException
import java.io.InputStream

/**
 * Line endings, byte by byte. The text is never decoded: a script in GBK, Shift JIS or Latin-1 keeps
 * every other byte as it was (0x0D and 0x0A are never the second byte of a character in them).
 */
object LineEndings {
    private const val CR = 0x0D.toByte()
    private const val LF = 0x0A.toByte()

    class Summary(val lineCount: Int, val hasCrlf: Boolean)

    /** Reads to the end with a small buffer, whatever the size of the file. */
    @Throws(IOException::class)
    fun summarize(input: InputStream): Summary {
        val buffer = ByteArray(64 * 1024)
        var lines = 0
        var hasCrlf = false
        var isEmpty = true
        var previous: Byte = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            if (read > 0) isEmpty = false
            for (i in 0..<read) {
                val byte = buffer[i]
                if (byte == LF) {
                    lines++
                    if (previous == CR) hasCrlf = true
                }
                previous = byte
            }
        }
        return Summary(if (lines == 0 && !isEmpty) 1 else lines, hasCrlf)
    }

    /**
     * [bytes] with CRLF and lone CR turned into LF. The same array when there is nothing to change,
     * and also when it is not text in a one-byte-unit encoding (UTF-16, binary files).
     */
    fun toLf(bytes: ByteArray): ByteArray {
        if (CR !in bytes || 0.toByte() in bytes) return bytes
        val out = ByteArray(bytes.size)
        var size = 0
        for (i in bytes.indices) {
            val byte = bytes[i]
            if (byte == CR) {
                out[size++] = LF
            } else if (byte != LF || i == 0 || bytes[i - 1] != CR) {
                out[size++] = byte
            }
        }
        return out.copyOf(size)
    }

    /** Converts the file and returns its new size. A file with nothing to change is not written. */
    @Throws(IOException::class)
    fun convertToLf(path: Path): Long {
        val bytes = Files.readAllBytes(path)
        val converted = toLf(bytes)
        if (converted !== bytes) {
            Files.write(path, converted)
        }
        return converted.size.toLong()
    }
}
