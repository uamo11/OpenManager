/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive

import android.content.Context
import android.util.Log
import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.root.isRunningAsRoot
import me.zhanghai.android.files.provider.root.rootContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest

/**
 * An archive inside another one (an APK in a ZIP) is unpacked once into the app's cache: its
 * listing and its files are then read from a real file, instead of decompressing the outer entry
 * again for each of them.
 */
internal object NestedArchiveCache {
    private const val TAG = "OMNestedArchive"

    /** Free space that is always left on the phone. */
    private const val RESERVED_BYTES = 64L * 1024 * 1024

    /** Older copies are deleted above this. */
    private const val MAX_CACHED_BYTES = 512L * 1024 * 1024

    private const val PART_SUFFIX = ".part"

    private val startedMillis = System.currentTimeMillis()

    /** The root process has no start-up of its own to do it in. */
    private val deleteOldRootCopies by lazy { deleteOldCopies() }

    // The root process keeps its own folder: the app could not replace files that root wrote.
    private fun directory(): File {
        val context: Context = if (isRunningAsRoot) rootContext else application
        return File(context.cacheDir, if (isRunningAsRoot) "nested_archives_root" else "nested_archives")
    }

    /** Where to read [archiveFile] from: its copy, or the entry itself when there is no room. */
    @Throws(IOException::class)
    fun readablePath(archiveFile: ArchivePath): Path {
        if (isRunningAsRoot) deleteOldRootCopies
        val attributes = archiveFile.readAttributes(BasicFileAttributes::class.java)
        val outer = archiveFile.outermostArchiveFile.readAttributes(BasicFileAttributes::class.java)
        val key = key(
            archiveFile.toUri().toString(), outer.size(), outer.lastModifiedTime().toMillis(),
            attributes.size(), attributes.lastModifiedTime().toMillis()
        )
        val directory = directory()
        val copy = getOrCopy(
            directory, fileName(key, archiveFile.fileName.toString()), attributes.size(),
            { directory.usableSpace }
        ) { archiveFile.newInputStream() }
        if (BuildConfig.DEBUG) Log.d(TAG, "$archiveFile read from ${copy ?: "the outer archive"}")
        return if (copy != null) Paths.get(copy.path) else archiveFile
    }

    /** Deletes what an earlier run of the app left. */
    fun deleteOldCopies() {
        val directory = directory()
        for (file in directory.listFiles().orEmpty()) {
            if (file.lastModified() < startedMillis) file.delete()
        }
    }

    internal fun key(uri: String, vararg stamps: Long): String =
        MessageDigest.getInstance("SHA-256")
            .digest((listOf(uri) + stamps.map { it.toString() }).joinToString("\n").toByteArray())
            .take(16)
            .joinToString("") { "%02x".format(it) }

    /** The end of the name is kept: some formats are told apart by their extension. */
    internal fun fileName(key: String, name: String): String =
        key + "-" + name.takeLast(32).replace(Regex("[^A-Za-z0-9._-]"), "_")

    /**
     * The copy called [name] in [directory], made from [open] if it is not there yet. Null when
     * the phone has no room for it.
     */
    @Throws(IOException::class)
    internal fun getOrCopy(
        directory: File,
        name: String,
        size: Long,
        usableSpace: () -> Long,
        maxCachedBytes: Long = MAX_CACHED_BYTES,
        open: () -> InputStream
    ): File? {
        val file = File(directory, name)
        if (file.isFile) {
            file.setLastModified(System.currentTimeMillis())
            return file
        }
        directory.mkdirs()
        // The copies are still open where they are being read: deleting them does not stop that.
        val others = directory.listFiles().orEmpty()
            .filter { !it.name.endsWith(PART_SUFFIX) }
            .sortedBy { it.lastModified() }
        var cached = others.sumOf { it.length() }
        for (other in others) {
            if (cached + size <= maxCachedBytes && usableSpace() >= size + RESERVED_BYTES) break
            cached -= other.length()
            other.delete()
        }
        if (usableSpace() < size + RESERVED_BYTES) return null
        val part = File.createTempFile("copy", PART_SUFFIX, directory)
        var successful = false
        try {
            var copied = 0L
            var checked = 0L
            open().use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        if (Thread.interrupted()) throw InterruptedIOException()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        // An entry that does not say its size may not fit either.
                        if (copied > size && copied - checked >= RESERVED_BYTES / 4) {
                            checked = copied
                            if (usableSpace() < RESERVED_BYTES) return null
                        }
                    }
                }
            }
            if (!part.renameTo(file)) throw IOException("Cannot rename $part to $file")
            successful = true
            return file
        } finally {
            if (!successful) part.delete()
        }
    }
}
