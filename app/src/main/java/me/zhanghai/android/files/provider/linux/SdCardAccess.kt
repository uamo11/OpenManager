/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.linux

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Looper
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.StandardCopyOption
import kotlinx.coroutines.runBlocking
import me.zhanghai.android.files.app.BackgroundActivityStarter
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.contentResolver
import me.zhanghai.android.files.compat.DocumentsContractCompat
import me.zhanghai.android.files.compat.stateCompat
import me.zhanghai.android.files.compat.uuidCompat
import me.zhanghai.android.files.provider.common.ByteString
import me.zhanghai.android.files.provider.common.WatchServicePathObservable
import me.zhanghai.android.files.provider.common.deleteIfExists
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.linux.syscall.Syscall
import me.zhanghai.android.files.provider.linux.syscall.SyscallException
import me.zhanghai.android.files.provider.root.LibSuFileServiceLauncher
import me.zhanghai.android.files.provider.root.isRunningAsRoot
import me.zhanghai.android.files.storage.StorageVolumeListLiveData
import me.zhanghai.android.files.util.hasBits
import me.zhanghai.android.files.util.valueCompat
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.coroutines.suspendCoroutine

/**
 * Writing on an SD card. Up to Android 10 an app reads /storage/XXXX-XXXX directly but every
 * write there fails with "Permission denied": only the system's document provider can change a
 * card, once the user has allowed it for that card. The paths stay the same and everything that
 * works directly stays direct; only a write Android refuses goes through the provider here.
 */
object SdCardAccess {
    private const val AUTHORITY = DocumentsContractCompat.EXTERNAL_STORAGE_PROVIDER_AUTHORITY
    private const val MIME_TYPE_DEFAULT = "application/octet-stream"
    private const val STORAGE = "/storage/"

    /** A place in a card: [volume] is its XXXX-XXXX, [path] is relative to it ("" for its root). */
    internal data class Location(val volume: String, val path: String) {
        val documentId: String
            get() = "$volume:$path"
        val name: String
            get() = path.substringAfterLast('/')
        val parent: Location?
            get() = if (path.isEmpty()) null else Location(volume, path.substringBeforeLast('/', ""))
    }

    /** Where [path] is in a card, or null when it is not in one (the internal storage neither). */
    internal fun locate(path: String): Location? {
        if (!path.startsWith(STORAGE)) return null
        val segments = path.substring(STORAGE.length).split('/').filter { it.isNotEmpty() }
        val volume = segments.firstOrNull() ?: return null
        if (volume == "emulated" || volume == "self" || segments.any { it == "." || it == ".." }) return null
        return Location(volume, segments.drop(1).joinToString("/"))
    }

    /** Whether a grant for the folder [treeId] ("XXXX-XXXX:folder") also covers [location]. */
    internal fun covers(treeId: String, location: Location): Boolean {
        if (treeId.substringBefore(':') != location.volume || ':' !in treeId) return false
        val folder = treeId.substringAfter(':').trim('/')
        return folder.isEmpty() || location.path == folder || location.path.startsWith("$folder/")
    }

    /** The folders the user has allowed; read again after a new grant or a refusal. */
    @Volatile
    private var allowedTrees: List<Uri>? = null

    private fun treeFor(vararg locations: Location): Uri? {
        val trees = allowedTrees ?: contentResolver.persistedUriPermissions
            .filter { it.isWritePermission && it.uri.authority == AUTHORITY && DocumentsContractCompat.isTreeUri(it.uri) }
            .map { it.uri }
            .also { allowedTrees = it }
        return trees.firstOrNull { tree ->
            val treeId = DocumentsContract.getTreeDocumentId(tree)
            locations.all { covers(treeId, it) }
        }
    }

    /** Called with a new grant kept: whether the whole card [volume] can be changed now. */
    internal fun onPermissionTaken(volume: String): Boolean {
        allowedTrees = null
        return treeFor(Location(volume, "")) != null
    }

    internal fun volumeOf(uuid: String): StorageVolume? =
        StorageVolumeListLiveData.valueCompat.find { it.uuidCompat == uuid }

    /**
     * Whether the user can allow writing at [location]. Android 11+ with "all files access" writes
     * on cards directly, and does not let anybody choose a whole card.
     */
    private fun canAsk(location: Location): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R &&
            volumeOf(location.volume)?.stateCompat == Environment.MEDIA_MOUNTED

    /** Whether [file] is in a card this app can write on, now or once the user allows it. */
    fun isWritable(file: File): Boolean {
        val location = locate(file.path) ?: return false
        return !isRunningAsRoot && (treeFor(location) != null || canAsk(location))
    }

    /** Whether java.io and native code cannot write in [directory] because it is in a card. */
    fun isBlocked(directory: File): Boolean =
        locate(directory.path) != null && !isRunningAsRoot && !directory.canWrite()

    /** What to ask the user before writing in [directory], or null when there is nothing to ask. */
    fun missingPermission(directory: File): SdCardPermissionRequiredException? {
        val location = locate(directory.path) ?: return null
        if (!isBlocked(directory) || treeFor(location) != null || !canAsk(location)) return null
        // Root writes there without asking for anything (if it is refused, the write itself asks).
        if (LibSuFileServiceLauncher.isSuAvailable()) return null
        return SdCardPermissionRequiredException(directory.path, location.volume)
    }

    /**
     * Asks for the card of [directory] if that is needed, and waits for the answer. For work
     * outside a file job (those ask by themselves); not on the main thread.
     */
    @Throws(IOException::class)
    fun requirePermission(directory: File) {
        val exception = missingPermission(directory) ?: return
        val context: Context = application
        if (Looper.myLooper() == Looper.getMainLooper()) throw exception
        val allowed = runBlocking {
            suspendCoroutine<Boolean> { continuation ->
                val action = exception.getUserAction(continuation, context)
                BackgroundActivityStarter.startActivity(action.intent, action.title, action.message, context)
            }
        }
        if (!allowed) throw exception
    }

    /**
     * Runs [write] with the file to write for [target]: [target] itself, or a temporary one that
     * is then put in the card (unless [write] returns false).
     */
    inline fun <T> writing(target: File, write: (File) -> T): T {
        val file = stagingFileFor(target)
        if (file == target) return write(target)
        try {
            val result = write(file)
            if ((result as Any?) != false && file.length() > 0) replace(file, target)
            return result
        } finally {
            file.delete()
        }
    }

    @Throws(IOException::class)
    fun stagingFileFor(target: File): File {
        val directory = target.parentFile ?: return target
        if (!isBlocked(directory)) return target
        requirePermission(directory)
        val staging = File(application.externalCacheDir ?: application.cacheDir, "sd_card").apply { mkdirs() }
        return File(staging, "${System.nanoTime()}_${target.name}")
    }

    /** Puts the finished file [temp] in the place of [target], in the same folder or not. */
    @Throws(IOException::class)
    fun replace(temp: File, target: File) {
        if (isBlocked(target.parentFile ?: target)) {
            // Beside it first: a full card or a card taken out must not leave the old file cut.
            val path = Paths.get(target.path)
            val copy = path.resolveSibling(".${target.name}.om-tmp")
            try {
                copy.newOutputStream().use { output -> temp.inputStream().use { it.copyTo(output) } }
                copy.moveTo(path, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: IOException) {
                // Once the old file is gone the copy is the only one: it stays.
                if (path.exists()) runCatching { copy.deleteIfExists() }
                throw e
            }
            temp.delete()
        } else if (temp.parentFile != target.parentFile || !temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
    }

    /**
     * Tells the open panels that [file] changed: what the provider writes goes below the mount
     * this app sees, so inotify says nothing.
     */
    internal fun notifyChanged(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || locate(file.path) == null) return
        WatchServicePathObservable.notifyChanged(file.parent ?: return)
    }

    // The same as the Syscall functions, for changes: tried directly first.

    @Throws(SyscallException::class, IOException::class)
    fun open(path: ByteString, flags: Int, mode: Int): FileDescriptor =
        try {
            Syscall.open(path, flags, mode)
        } catch (e: SyscallException) {
            val create = flags.hasBits(OsConstants.O_CREAT)
            val isWrite = create || flags and OsConstants.O_ACCMODE != OsConstants.O_RDONLY
            val location = (if (isWrite) refusedLocation(e, path, create) else null) ?: throw e
            val tree = treeOrAsk(e, path, location, location.parent ?: throw e)
            document("open") {
                var uri = tree.document(location)
                if (exists(uri)) {
                    if (create && flags.hasBits(OsConstants.O_EXCL)) throw SyscallException("open", OsConstants.EEXIST, e)
                } else {
                    if (!create) throw SyscallException("open", OsConstants.ENOENT, e)
                    uri = create(tree, location, mimeTypeOf(location.name))
                }
                val openMode = if (flags.hasBits(OsConstants.O_TRUNC)) "rwt" else "rw"
                val fd = contentResolver.openFileDescriptor(uri, openMode)?.use { Os.dup(it.fileDescriptor) }
                    ?: throw FileNotFoundException(uri.toString())
                if (flags.hasBits(OsConstants.O_APPEND)) {
                    Syscall.fcntl(fd, OsConstants.F_SETFL, Syscall.fcntl(fd, OsConstants.F_GETFL) or OsConstants.O_APPEND)
                }
                fd
            }
        }

    @Throws(SyscallException::class, IOException::class)
    fun mkdir(path: ByteString, mode: Int) {
        try {
            Syscall.mkdir(path, mode)
        } catch (e: SyscallException) {
            val location = refusedLocation(e, path, true) ?: throw e
            val tree = treeOrAsk(e, path, location, location.parent ?: throw e)
            document("mkdir") {
                if (exists(tree.document(location))) throw SyscallException("mkdir", OsConstants.EEXIST, e)
                create(tree, location, DocumentsContract.Document.MIME_TYPE_DIR)
            }
        }
    }

    @Throws(SyscallException::class, IOException::class)
    fun remove(path: ByteString) {
        try {
            Syscall.remove(path)
        } catch (e: SyscallException) {
            val location = refusedLocation(e, path, false) ?: throw e
            val tree = treeOrAsk(e, path, location, location.parent ?: throw e)
            val file = File(path.toString())
            // The provider deletes a folder with everything inside; remove() must not.
            if (file.isDirectory && (file.list() ?: throw e).isNotEmpty()) {
                throw SyscallException("remove", OsConstants.ENOTEMPTY, e)
            }
            document("remove") {
                val uri = tree.document(location)
                if (!exists(uri)) throw SyscallException("remove", OsConstants.ENOENT, e)
                if (!DocumentsContract.deleteDocument(contentResolver, uri)) {
                    throw SyscallException("remove", OsConstants.EIO, e)
                }
            }
        }
    }

    /**
     * Renames or moves inside one card. What the provider cannot do in one step fails with EXDEV,
     * like a rename between two disks: the caller then copies and deletes.
     */
    @Throws(SyscallException::class, IOException::class)
    fun rename(source: ByteString, target: ByteString) {
        try {
            Syscall.rename(source, target)
        } catch (e: SyscallException) {
            val from = refusedLocation(e, source, false) ?: throw e
            val to = locate(target.toString()) ?: throw e
            val fromParent = from.parent ?: throw e
            val toParent = to.parent ?: throw e
            if (from.volume != to.volume) throw SyscallException("rename", OsConstants.EXDEV, e)
            val tree = treeOrAsk(e, source, fromParent, toParent)
            document("rename") {
                requireValidName(to.name)
                val uri = tree.document(from)
                val onlyCase = from.path.equals(to.path, ignoreCase = true)
                if (!onlyCase && exists(tree.document(to))) throw SyscallException("rename", OsConstants.EEXIST, e)
                if (fromParent == toParent) {
                    renameTo(uri, from, to.name)
                } else {
                    val moved = Location(to.volume, if (toParent.path.isEmpty()) from.name else "${toParent.path}/${from.name}")
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N ||
                        moved != to && exists(tree.document(moved))
                    ) {
                        throw SyscallException("rename", OsConstants.EXDEV, e)
                    }
                    try {
                        DocumentsContract.moveDocument(
                            contentResolver, uri, tree.document(fromParent), tree.document(toParent)
                        ) ?: throw SyscallException("rename", OsConstants.EXDEV, e)
                    } catch (e2: Exception) {
                        if (!isThereInsteadOf(moved, from)) throw e2
                    }
                    if (moved != to) renameTo(tree.document(moved), moved, to.name)
                }
            }
        }
    }

    /** Where in a card [path] is, if [e] is Android refusing to change it there. */
    private fun refusedLocation(e: SyscallException, path: ByteString, isCreation: Boolean): Location? {
        // EEXIST: a file just deleted by the provider can still look there for a few seconds.
        val refused = e.errno == OsConstants.EACCES || e.errno == OsConstants.EPERM ||
            (isCreation && e.errno == OsConstants.EEXIST)
        return if (refused && !isRunningAsRoot) locate(path.toString()) else null
    }

    private fun treeOrAsk(e: SyscallException, path: ByteString, vararg locations: Location): Uri {
        treeFor(*locations)?.let { return it }
        if (e.errno == OsConstants.EEXIST || !canAsk(locations.first())) throw e
        throw SdCardPermissionRequiredException(path.toString(), locations.first().volume).apply { initCause(e) }
    }

    private fun Uri.document(location: Location): Uri =
        DocumentsContract.buildDocumentUriUsingTree(this, location.documentId)

    /** Runs [block] with the provider's failures as the system call [function] would report them. */
    private inline fun <T> document(function: String, block: () -> T): T =
        try {
            block()
        } catch (e: SyscallException) {
            throw e
        } catch (e: FileNotFoundException) {
            throw SyscallException(function, OsConstants.ENOENT, e)
        } catch (e: SecurityException) {
            // The user took the permission back: look at what is left the next time.
            allowedTrees = null
            throw SyscallException(function, OsConstants.EACCES, e)
        } catch (e: Exception) {
            throw SyscallException(function, OsConstants.EIO, e)
        }

    private fun exists(uri: Uri): Boolean =
        try {
            contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { it.moveToFirst() } ?: false
        } catch (e: SecurityException) {
            throw e
        } catch (_: Exception) {
            // "Missing file": the provider throws for a document that is not there.
            false
        }

    private fun create(tree: Uri, location: Location, mimeType: String): Uri {
        requireValidName(location.name)
        val uri = DocumentsContract.createDocument(
            contentResolver, tree.document(location.parent!!), mimeType, location.name
        ) ?: throw IOException("createDocument() returned null")
        val name = nameOf(uri)
        if (name != location.name) renameTo(uri, Location(location.volume, "${location.path.dropLast(location.name.length)}$name"), location.name)
        return tree.document(location)
    }

    /** The provider changes a name instead of failing ("a (1).txt"): then the old one goes back. */
    private fun renameTo(uri: Uri, from: Location, name: String) {
        val renamed = try {
            DocumentsContract.renameDocument(contentResolver, uri, name) ?: uri
        } catch (e: Exception) {
            val to = Location(from.volume, "${from.path.dropLast(from.name.length)}$name")
            if (isThereInsteadOf(to, from)) return
            throw e
        }
        if (nameOf(renamed) == name) return
        runCatching { DocumentsContract.renameDocument(contentResolver, renamed, from.name) }
        throw SyscallException("rename", OsConstants.EEXIST)
    }

    /**
     * Whether [from] is really at [to] now. Android 9 renames the file and then fails with
     * "Missing file" because it looks for the old name again. Listed, since a lookup may be stale.
     */
    private fun isThereInsteadOf(to: Location, from: Location): Boolean =
        to.isListed() && !from.isListed()

    private fun Location.isListed(): Boolean =
        File("$STORAGE$volume/${parent?.path.orEmpty()}").list()?.contains(name) ?: false

    private fun nameOf(uri: Uri): String =
        DocumentsContract.getDocumentId(uri).substringAfter(':').substringAfterLast('/')

    private fun requireValidName(name: String) {
        if (!isValidName(name)) throw SyscallException("open", OsConstants.EINVAL)
    }

    /** What FAT takes; the provider would write "_" instead of the other characters. */
    internal fun isValidName(name: String): Boolean =
        name.isNotEmpty() && name.none { it < ' ' || it == '\u007f' || it in "\"*/:<>?\\|" }

    /** The type the provider works out from the name, or it adds another extension to it. */
    private fun mimeTypeOf(name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot < 0) return MIME_TYPE_DEFAULT
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).lowercase())
            ?: MIME_TYPE_DEFAULT
    }

    /** [missingPermission] of a folder of any kind of path. */
    fun missingPermission(directory: Path?): SdCardPermissionRequiredException? =
        if (directory != null && directory.isLinuxPath) missingPermission(directory.toFile()) else null
}
