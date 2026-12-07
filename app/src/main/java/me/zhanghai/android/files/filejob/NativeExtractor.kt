/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import android.content.Context
import androidx.annotation.Keep
import java.io.File

/**
 * om-extract (native/om-extract, Rust): extracts ZIP in parallel (pread, no read locks,
 * min(cores, 4) workers, zlib-rs), and tar, tar.gz/bz2/xz/zst and 7z by streaming, with strict
 * anti Zip Slip rules, cancellation and a free space check. Shipped as lib/<abi>/libomextract.so
 * (loaded here through JNI) plus libomextractbin.so, a small launcher of the same engine that
 * the root shell runs on /data/media to skip the FUSE layer.
 */
object NativeExtractor {

    const val LIBRARY_NAME = "libomextract.so"
    const val LAUNCHER_NAME = "libomextractbin.so"

    const val FLAG_KEEP_PERMS = 1
    const val FLAG_NO_TIMES = 2
    const val FLAG_NO_SPACE_CHECK = 4

    const val CODE_OK = 0
    const val CODE_UNSUPPORTED = 1
    const val CODE_CANCELLED = 2
    const val CODE_NO_SPACE = 3
    const val CODE_CORRUPT = 4
    const val CODE_PASSWORD_REQUIRED = 5
    const val CODE_WRONG_PASSWORD = 6
    const val CODE_IO = 7
    const val CODE_DEST_EXISTS = 8
    const val CODE_INTERNAL = 9

    /** E2E only (debug builds): extractions stop as if cancelled after this many bytes. */
    @Volatile
    var debugCancelAfterBytes: Long = 0

    private val loaded: Boolean by lazy {
        try {
            System.loadLibrary("omextract")
            true
        } catch (t: Throwable) {
            false
        }
    }

    val isAvailable: Boolean
        get() = loaded

    /** The launcher for this phone's CPU (root mode), or null when this build has none. */
    fun launcherPath(context: Context): String? {
        val dir = context.applicationInfo.nativeLibraryDir ?: return null
        val launcher = File(dir, LAUNCHER_NAME)
        return if (launcher.isFile && File(dir, LIBRARY_NAME).isFile) launcher.absolutePath else null
    }

    /** Format code (1 zip, 2 tar, 3 tar.gz, 4 tar.bz2, 5 tar.xz, 6 tar.zst, 7 7z) or 0. */
    fun detect(path: String): Int = if (loaded) nativeDetect(path) else 0

    @Keep
    interface Listener {
        /** Every ~80 ms on the calling thread; false cancels. */
        fun onProgress(files: Long, totalFiles: Long, bytes: Long, totalBytes: Long): Boolean

        fun onError(message: String)
    }

    class Result(row: LongArray) {
        val code: Int = row.getOrElse(0) { CODE_INTERNAL.toLong() }.toInt()
        val format: Int = row.getOrElse(1) { 0 }.toInt()
        val files: Long = row.getOrElse(2) { 0 }
        val dirs: Long = row.getOrElse(3) { 0 }
        val symlinks: Long = row.getOrElse(4) { 0 }
        val bytes: Long = row.getOrElse(5) { 0 }
        val unsafeSkipped: Long = row.getOrElse(6) { 0 }
        val conflicts: Long = row.getOrElse(7) { 0 }
        val need: Long = row.getOrElse(8) { 0 }
        val free: Long = row.getOrElse(9) { 0 }

        val isSuccess: Boolean
            get() = code == CODE_OK

        /** The old extractor should take over (it asks for passwords, decodes other formats). */
        val shouldFallBack: Boolean
            get() = code == CODE_UNSUPPORTED || code == CODE_PASSWORD_REQUIRED ||
                code == CODE_WRONG_PASSWORD || code == CODE_DEST_EXISTS || code == CODE_INTERNAL

        companion object {
            /** The `R …` line of the launcher. */
            fun parseLine(line: String): Result? {
                if (!line.startsWith("R ")) return null
                val row = line.substring(2).trim().split(' ').mapNotNull { it.toLongOrNull() }
                return if (row.size >= 10) Result(row.toLongArray()) else null
            }
        }
    }

    /** Blocking: extracts [src] into [dest] (made here, it must not exist or be empty). */
    fun extract(
        src: String,
        dest: String,
        password: String?,
        threads: Int,
        flags: Int,
        listener: Listener
    ): Result = Result(nativeExtract(src, dest, password, threads, flags, listener) ?: longArrayOf(CODE_INTERNAL.toLong()))

    /** [code, files, dirs, symlinks, bytesIn, bytesOut, parts] of [zip]. */
    class ZipResult(row: LongArray) {
        val code: Int = row.getOrElse(0) { CODE_INTERNAL.toLong() }.toInt()
        val files: Long = row.getOrElse(1) { 0 }
        val dirs: Long = row.getOrElse(2) { 0 }
        val symlinks: Long = row.getOrElse(3) { 0 }
        val bytesIn: Long = row.getOrElse(4) { 0 }
        val bytesOut: Long = row.getOrElse(5) { 0 }
        val parts: Long = row.getOrElse(6) { 0 }
    }

    /** MDict dictionaries (.mdx text, .mdd resources): only om-extract unpacks and packs them. */
    fun isMdictName(name: String): Boolean =
        name.endsWith(".mdx", ignoreCase = true) || name.endsWith(".mdd", ignoreCase = true)

    /** "Create archive" format of an MDict dictionary (not a libarchive format). */
    const val FORMAT_MDICT = -0x4D44

    /** [code, entries, bytesIn, bytesOut] of [packMdict]. */
    class MdictResult(row: LongArray) {
        val code: Int = row.getOrElse(0) { CODE_INTERNAL.toLong() }.toInt()
        val entries: Long = row.getOrElse(1) { 0 }
        val bytesIn: Long = row.getOrElse(2) { 0 }
        val bytesOut: Long = row.getOrElse(3) { 0 }
    }

    /**
     * Blocking: an MDict dictionary at [dest] (must not exist): .mdx from one MdxBuilder text
     * file (keyword line, HTML, "</>" line), .mdd from files and folders (keys "\folder\file").
     * Progress comes as onProgress(0, 0, bytesDone, bytesTotal).
     */
    fun packMdict(sources: List<String>, dest: String, listener: Listener): MdictResult =
        if (!loaded) {
            MdictResult(longArrayOf(CODE_UNSUPPORTED.toLong()))
        } else {
            MdictResult(nativeMdictPack(sources.toTypedArray(), dest, listener) ?: longArrayOf(CODE_INTERNAL.toLong()))
        }

    @JvmStatic
    private external fun nativeMdictPack(sources: Array<String>, dest: String, listener: Listener): LongArray?

    /** Receives search results in batches; false stops the search. */
    interface BatchListener {
        fun onBatch(paths: Array<String>): Boolean
    }

    /** [code, matches] of a name search; null when the library is missing. */
    fun search(root: String, query: String, intervalMillis: Long, listener: BatchListener): LongArray? =
        if (!loaded) null else nativeSearch(root, query, intervalMillis, listener)

    /** [code, files, dirs, bytes, unreadable]; progress as onProgress(files, dirs, bytes, 0). */
    fun dirSize(root: String, listener: Listener): LongArray? =
        if (!loaded) null else nativeDirSize(root, listener)

    /**
     * Duplicate groups as lines ("S\t<scanned>", then "G\t<size>" and "<mtimeMs>\t<path>" per
     * file); null when the root cannot be walked or on cancel. Progress: onProgress(phase,
     * scanned, done, total).
     */
    fun duplicates(root: String, recursive: Boolean, minSize: Long, extensions: String, listener: Listener): Array<String>? =
        if (!loaded) null else nativeDuplicates(root, recursive, minSize, extensions, listener)

    @JvmStatic
    private external fun nativeSearch(root: String, query: String, intervalMillis: Long, listener: BatchListener): LongArray?

    @JvmStatic
    private external fun nativeDirSize(root: String, listener: Listener): LongArray?

    @JvmStatic
    private external fun nativeDuplicates(
        root: String,
        recursive: Boolean,
        minSize: Long,
        extensions: String,
        listener: Listener
    ): Array<String>?

    /** E2E only (debug builds): "Create archive" uses libarchive, to compare both. */
    @Volatile
    var debugForceClassicArchive: Boolean = false

    /**
     * Blocking: a ZIP of [sources] (each by its own name, folders recursively) at [dest], which
     * must not exist. [level]: -1 default, 0 stored, 1–9 deflate. [threads] 0: min(cores, 4).
     */
    fun zip(sources: List<String>, dest: String, threads: Int, level: Int, listener: Listener): ZipResult =
        if (!loaded) {
            ZipResult(longArrayOf(CODE_UNSUPPORTED.toLong()))
        } else {
            ZipResult(nativeZip(sources.toTypedArray(), dest, threads, level, listener) ?: longArrayOf(CODE_INTERNAL.toLong()))
        }

    @JvmStatic
    private external fun nativeZip(
        sources: Array<String>,
        dest: String,
        threads: Int,
        level: Int,
        listener: Listener
    ): LongArray?

    @JvmStatic
    private external fun nativeDetect(path: String): Int

    @JvmStatic
    private external fun nativeExtract(
        src: String,
        dest: String,
        password: String?,
        threads: Int,
        flags: Int,
        listener: Listener
    ): LongArray?
}
