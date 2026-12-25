/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.extensions

import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

/**
 * Code a plugin brings for the app itself to run. It can do all the app can, so it is not enough
 * that a repository publishes it: only the code whose SHA-256 is written here is installed, and
 * nobody who gets into a repository can change what the app runs.
 */
object OmPluginCode {
    const val FILE_NAME = "code.jar"
    const val JAVA_TOOLS = "java_tools"

    /** The SHA-256 of the [FILE_NAME] that this version of the app was tested with. */
    internal var trusted: Map<String, String> = mapOf(
        JAVA_TOOLS to "b02933769b0dce8c18e50ae5db94a0555aa02082fed627a69684342e0b6213b7"
    )

    private const val DIR = "code"
    private const val DONE = "sha256"
    private val DEX = Regex("classes\\d*\\.dex")

    fun verify(name: String, content: ByteArray?) {
        val sha256 = trusted[name] ?: throw OmSecurityException("Unknown code \"$name\"")
        if (content == null) throw OmFormatException("$FILE_NAME is missing")
        if (!OmPackageSecurity.matchesSha256(content, sha256)) {
            throw OmSecurityException("The code of \"$name\" is not the one this version of OpenManager works with")
        }
    }

    /**
     * Leaves the DEX files of the verified [FILE_NAME] ready in the plugin's [folder]: read from
     * inside a compressed file, Android would hold them whole in memory.
     */
    fun unpack(folder: File, name: String) {
        val jar = File(folder, FILE_NAME)
        val dir = File(folder, DIR)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create $dir")
        ZipInputStream(jar.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!DEX.matches(entry.name)) continue
                val dex = File(dir, entry.name)
                dex.outputStream().use { zip.copyTo(it) }
                // Android 14 does not load code that can be written.
                dex.setReadOnly()
            }
        }
        if (dexFiles(folder).isEmpty()) throw OmFormatException("$FILE_NAME has no code")
        jar.delete()
        File(dir, DONE).writeText(trusted.getValue(name))
    }

    /** Whether the code in [folder] is the one this version of the app works with. */
    fun isReady(folder: File, name: String): Boolean =
        runCatching { File(File(folder, DIR), DONE).readText() == trusted[name] }.getOrDefault(false)

    fun dexFiles(folder: File): List<File> = generateSequence(1) { it + 1 }
        .map { File(File(folder, DIR), if (it == 1) "classes.dex" else "classes$it.dex") }
        .takeWhile { it.isFile }
        .toList()
}
