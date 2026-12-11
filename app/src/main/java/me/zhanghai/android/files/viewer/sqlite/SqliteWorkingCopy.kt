/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.sqlite

import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.PosixFileAttributeView
import me.zhanghai.android.files.provider.common.PosixFileMode
import me.zhanghai.android.files.provider.common.PosixFileModeBit
import me.zhanghai.android.files.provider.common.PosixGroup
import me.zhanghai.android.files.provider.common.PosixUser
import me.zhanghai.android.files.provider.common.deleteIfExists
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.getFileAttributeView
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.ByteString
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * A database is never opened where it lives: an app's database in /data/data is copied, with its
 * -wal (the latest writes, not yet in the .db), -shm and -journal, to a folder of our own; saving
 * writes the merged .db back and gives it its owner, group, mode and SELinux context again, so the
 * app that owns it can still open it.
 */
object SqliteWorkingCopy {

    /** The files SQLite keeps next to a database, by suffix. */
    val SIDECARS = listOf("-wal", "-shm", "-journal")

    /** rw-rw----: what Android gives an app's databases, for when the original mode is unknown. */
    const val APP_DATABASE_MODE = 0b110_110_000

    /** Copies [source] and its sidecars into [dir], under the same names; returns the copy. */
    fun copyIn(source: Path, dir: File): File {
        dir.mkdirs()
        val name = source.fileName.toString()
        val main = File(dir, name)
        copy(source, main)
        for (suffix in SIDECARS) {
            val sidecar = source.resolveSibling(name + suffix)
            if (runCatching { sidecar.exists() }.getOrDefault(false)) {
                runCatching { copy(sidecar, File(dir, name + suffix)) }
            }
        }
        return main
    }

    private fun copy(from: Path, to: File) {
        from.newInputStream().use { input ->
            FileOutputStream(to).use { output -> input.copyTo(output, 65536) }
        }
    }

    /**
     * Bytes 18 and 19 of the header: 2 and 2 for a WAL database, 1 and 1 for the rollback journal.
     * Android may switch the journal mode when it opens a copy for writing; saving puts these back
     * so the owning app finds the database in the mode it left it.
     */
    fun readJournalHeader(file: File): ByteArray? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < 100) return null
            raf.seek(18)
            ByteArray(2).also { raf.readFully(it) }
        }
    }.getOrNull()

    fun writeJournalHeader(file: File, header: ByteArray?) {
        if (header == null || header.size != 2 || header.any { it != 1.toByte() && it != 2.toByte() }) return
        RandomAccessFile(file, "rw").use { raf ->
            if (raf.length() < 100) return
            raf.seek(18)
            raf.write(header)
        }
    }

    /** What the database had before it was saved over. */
    class Ownership(
        val owner: PosixUser?,
        val group: PosixGroup?,
        val mode: Set<PosixFileModeBit>?,
        val seLinuxContext: ByteString?
    )

    fun readOwnership(target: Path): Ownership? = runCatching {
        val attributes = target.getFileAttributeView(PosixFileAttributeView::class.java)
            ?.readAttributes() ?: return null
        Ownership(
            attributes.owner(), attributes.group(), attributes.mode(), attributes.seLinuxContext()
        )
    }.getOrNull()

    /**
     * Writes [copy] (closed, so its -wal is already in it) over [target], removes the target's old
     * -wal and -shm (they belong to the old file and would be replayed over the new one) and puts
     * back [ownership]: the owner, group, mode (660 when unknown) and SELinux context.
     */
    fun copyOut(copy: File, target: Path, ownership: Ownership?) {
        FileInputStream(copy).use { input ->
            target.newOutputStream().use { output -> input.copyTo(output, 65536) }
        }
        val name = target.fileName.toString()
        for (suffix in listOf("-wal", "-shm")) {
            runCatching { target.resolveSibling(name + suffix).deleteIfExists() }
        }
        val view = target.getFileAttributeView(PosixFileAttributeView::class.java) ?: return
        // Each may be refused where it means nothing (shared storage): the others still apply.
        ownership?.owner?.let { runCatching { view.setOwner(it) } }
        ownership?.group?.let { runCatching { view.setGroup(it) } }
        val mode = ownership?.mode?.takeIf { it.isNotEmpty() } ?: PosixFileMode.fromInt(APP_DATABASE_MODE)
        runCatching { view.setMode(mode) }
        val context = ownership?.seLinuxContext
        if (context != null && !context.isEmpty()) {
            runCatching { view.setSeLinuxContext(context) }
        } else {
            runCatching { view.restoreSeLinuxContext() }
        }
    }
}
