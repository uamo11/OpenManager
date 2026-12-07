/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import android.os.SystemClock
import android.util.Log
import java8.nio.file.Path
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.provider.linux.isLinuxPath
import java.io.InterruptedIOException

/**
 * Search by name and folder sizes with om-extract's walker (getdents64 with a 64 KB buffer,
 * fstatat relative to the folder, several folders at once): on /storage/emulated every call is a
 * round trip to the FUSE daemon, and the old walk stat'ed every entry one at a time even when
 * only its name mattered (a284: scanning took very long). False/null: walk the old way (not a
 * local path, an unreadable root, no library).
 */
object NativeWalk {
    private const val CODE_OK = 0L
    private const val CODE_CANCELLED = 2L

    @Throws(InterruptedIOException::class)
    fun search(directory: Path, query: String, intervalMillis: Long, listener: (List<Path>) -> Unit): Boolean {
        if (!directory.isLinuxPath || !NativeExtractor.isAvailable) return false
        val started = SystemClock.elapsedRealtime()
        val fileSystem = directory.fileSystem
        val row = NativeExtractor.search(
            directory.toString(), query, intervalMillis,
            object : NativeExtractor.BatchListener {
                override fun onBatch(paths: Array<String>): Boolean {
                    if (paths.isNotEmpty()) listener(paths.map { fileSystem.getPath(it) })
                    return !Thread.currentThread().isInterrupted
                }
            }
        ) ?: return false
        if (BuildConfig.DEBUG) {
            Log.d("OMWalk", "engine=native op=search code=${row[0]} matches=${row[1]} ms=${SystemClock.elapsedRealtime() - started} root=$directory")
        }
        return when (row[0]) {
            CODE_OK -> true
            CODE_CANCELLED -> throw InterruptedIOException()
            else -> false
        }
    }

    /**
     * [files, dirs, bytes] under [directory] (the folder itself not counted), or null. [onProgress]
     * gets the running totals; false cancels (null is then returned).
     */
    fun dirSize(directory: Path, onProgress: (files: Long, dirs: Long, bytes: Long) -> Boolean): LongArray? {
        if (!directory.isLinuxPath || !NativeExtractor.isAvailable) return null
        val started = SystemClock.elapsedRealtime()
        val row = NativeExtractor.dirSize(directory.toString(), object : NativeExtractor.Listener {
            override fun onProgress(files: Long, totalFiles: Long, bytes: Long, totalBytes: Long): Boolean =
                onProgress(files, totalFiles, bytes)

            override fun onError(message: String) {}
        }) ?: return null
        if (BuildConfig.DEBUG) {
            Log.d(
                "OMWalk", "engine=native op=size code=${row[0]} files=${row[1]} dirs=${row[2]} bytes=${row[3]} " +
                    "unreadable=${row[4]} ms=${SystemClock.elapsedRealtime() - started} root=$directory"
            )
        }
        return if (row[0] == CODE_OK) longArrayOf(row[1], row[2], row[3]) else null
    }
}
