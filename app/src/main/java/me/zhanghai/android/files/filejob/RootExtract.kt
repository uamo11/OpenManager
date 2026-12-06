/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

/**
 * Root mode of the native extractor: the internal storage the apps see
 * (/storage/emulated/<user>) is a FUSE layer over /data/media/<user>, which costs a round trip per
 * file operation. With root the same engine runs on the real folder, then gives the new files
 * the owner, mode and SELinux label of the folder they were put in, so the media storage and the
 * other apps read them normally.
 */
object RootExtract {

    private val emulated = Regex("^/storage/emulated/(\\d+)(/.*)?$")
    private val sdcard = Regex("^/(?:sdcard|storage/self/primary)(/.*)?$")

    /** The real path below FUSE, or null when [path] is not on the internal storage. */
    fun toDataMedia(path: String): String? {
        emulated.matchEntire(path)?.let { m ->
            return "/data/media/${m.groupValues[1]}${m.groupValues[2]}"
        }
        sdcard.matchEntire(path)?.let { m ->
            return "/data/media/0${m.groupValues[1]}"
        }
        return null
    }

    fun isOnInternalStorage(path: String): Boolean = toDataMedia(path) != null

    fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /**
     * The script fed to `su` on stdin: it prints its PID (to cancel it), refuses to run when the
     * real folder is missing, and replaces itself with the launcher. The password goes through
     * the environment, never argv.
     */
    fun script(
        launcher: String,
        src: String,
        dest: String,
        threads: Int,
        ownerLike: String?,
        keepPerms: Boolean,
        password: String?,
        mustExist: List<String>
    ): String = buildString {
        append("echo \"PID $$\"\n")
        for (dir in mustExist) {
            append("[ -d ${quote(dir)} ] || { echo 'E missing ${dir.replace("'", "")}'; exit 3; }\n")
        }
        if (password != null) {
            append("export OM_EXTRACT_PASSWORD=${quote(password)}\n")
        }
        append("exec ${quote(launcher)} extract ${quote(src)} ${quote(dest)} --threads $threads")
        if (ownerLike != null) append(" --owner-like ${quote(ownerLike)}")
        if (keepPerms) append(" --keep-perms")
        append("\n")
    }

    /**
     * Runs [script] as root. [onProgress] gets each `P` line (files, total files, bytes, total
     * bytes) and returns false to cancel. Null when root did not run the extractor (no `R`
     * line): the caller then extracts without root.
     */
    @Throws(IOException::class)
    fun run(script: String, onProgress: (LongArray) -> Boolean): NativeExtractor.Result? {
        val process = try {
            ProcessBuilder("su").redirectErrorStream(true).start()
        } catch (e: IOException) {
            return null
        }
        var pid: String? = null
        var result: NativeExtractor.Result? = null
        var cancelled = false
        try {
            process.outputStream.bufferedWriter().use { it.write(script) }
            process.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    when {
                        line.startsWith("PID ") -> pid = line.substring(4).trim().takeIf { p -> p.all(Char::isDigit) }
                        line.startsWith("P ") -> {
                            val p = line.substring(2).split(' ').mapNotNull { it.toLongOrNull() }
                            if (p.size == 4 && !cancelled && (!onProgress(p.toLongArray()) || Thread.currentThread().isInterrupted)) {
                                cancelled = true
                                pid?.let { kill(it) }
                            }
                        }
                        line.startsWith("R ") -> result = NativeExtractor.Result.parseLine(line)
                    }
                }
            }
            process.waitFor(5, TimeUnit.SECONDS)
        } catch (e: InterruptedIOException) {
            pid?.let { kill(it) }
            throw e
        } finally {
            process.destroy()
        }
        if (cancelled && result == null) {
            throw InterruptedIOException()
        }
        return result
    }

    private fun kill(pid: String) {
        try {
            ProcessBuilder("su", "-c", "kill -TERM $pid").start().waitFor(3, TimeUnit.SECONDS)
        } catch (e: Exception) {
            // The launcher also stops when its output is closed.
        }
    }
}
