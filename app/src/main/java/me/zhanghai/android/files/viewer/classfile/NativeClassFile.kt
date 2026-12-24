/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.classfile

import java.io.IOException

/** Java class files as text and back: Krakatau, in native/om-extract/src/classfile.rs. */
object NativeClassFile {
    private val isAvailable: Boolean by lazy {
        try {
            System.loadLibrary("omextract")
            true
        } catch (_: Throwable) {
            false
        }
    }

    @Throws(IOException::class)
    fun disassemble(classFile: ByteArray): String {
        if (!isAvailable) throw IOException("the native library is missing")
        return String(result(nativeDisassemble(classFile)), Charsets.UTF_8)
    }

    /** The class file of [text]; the message of the exception starts with `fileName:line:column`. */
    @Throws(IOException::class)
    fun assemble(fileName: String, text: String): ByteArray {
        if (!isAvailable) throw IOException("the native library is missing")
        return result(nativeAssemble(fileName, text.toByteArray(Charsets.UTF_8)))
    }

    /** The first byte says whether the rest is the result or a message. */
    private fun result(answer: ByteArray?): ByteArray {
        if (answer == null || answer.isEmpty()) throw IOException("not enough memory")
        val rest = answer.copyOfRange(1, answer.size)
        if (answer[0].toInt() != 1) throw IOException(String(rest, Charsets.UTF_8))
        return rest
    }

    @JvmStatic
    private external fun nativeDisassemble(classFile: ByteArray): ByteArray?

    @JvmStatic
    private external fun nativeAssemble(fileName: String, text: ByteArray): ByteArray?
}
