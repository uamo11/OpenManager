/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive

import android.content.Context
import com.reandroid.apk.ApkModule
import com.reandroid.archive.ByteInputSource
import com.reandroid.archive.writer.ZipAligner
import java8.nio.file.Path
import me.zhanghai.android.files.file.AxmlDecoder
import me.zhanghai.android.files.filelist.XmlCompiler
import me.zhanghai.android.files.provider.linux.isLinuxPath
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry

/**
 * Saves a file edited inside a ZIP-family archive (APK, ZIP, JAR, AAR) back into it, as MT
 * Manager does. The archive file system is read only, so saving there failed with
 * "UnsupportedOperationException: WRITE" (user logs, v2.0.55-2.0.56).
 *
 * Only the edited entry changes: every other entry is copied as it is (same bytes, same
 * compression), stored entries are aligned as in an APK (4 bytes, native libraries 16 KB). An
 * entry that was binary XML (AndroidManifest.xml, res XML) is compiled from the edited text with
 * the archive's own resources.arsc. An APK loses its signature, which no longer matches: the
 * caller offers to sign it.
 */
object ArchiveWriteBack {
    private val ZIP_EXTENSIONS = setOf("apk", "zip", "jar", "aar")

    data class Result(val archive: File, val entryName: String, val isApk: Boolean, val compiledXml: Boolean)

    /** A file inside an archive this class can write back into. */
    fun isSupported(path: Path): Boolean =
        try {
            path is ArchivePath && path.archiveFile.isLinuxPath &&
                path.archiveFile.toFile().let { it.isFile && it.extension.lowercase() in ZIP_EXTENSIONS }
        } catch (_: Throwable) {
            false
        }

    private fun entryName(path: Path): String =
        (0 until path.nameCount).joinToString("/") { path.getName(it).toString() }

    @Throws(IOException::class)
    fun write(context: Context, path: Path, bytes: ByteArray): Result {
        if (!isSupported(path)) throw IOException("not inside a ZIP, APK, JAR or AAR")
        val archive = path.archiveFile.toFile()
        val name = entryName(path)
        val isApk = archive.extension.equals("apk", true)
        var compiled = false
        val module = ApkModule.loadApkFile(archive)
        val temp = try {
            File.createTempFile(".${archive.name}.", ".om-tmp", archive.parentFile)
        } catch (_: IOException) {
            File.createTempFile("archive_", ".om-tmp", context.cacheDir)
        }
        try {
            val map = module.zipEntryMap
            val old = map.getInputSource(name)
            var data = bytes
            if (old != null && XmlCompiler.isCompiledXmlPath(name) && XmlCompiler.isTextXml(bytes)) {
                val oldBytes = old.openStream().use { it.readBytes() }
                if (AxmlDecoder.isAxml(oldBytes)) {
                    val arsc = map.getInputSource("resources.arsc")?.openStream()?.use { it.readBytes() }
                    // A protected APK's resources.arsc may not parse ("Offset … is out of
                    // range", a350) while Android still reads it: the XML is then compiled with
                    // the framework only (android:… attributes and @android: references), and
                    // resources.arsc stays as it is.
                    val table = try {
                        XmlCompiler.loadTable(arsc)
                    } catch (e: Exception) {
                        android.util.Log.w("OMWriteBack", "resources.arsc unreadable, framework only", e)
                        XmlCompiler.loadTable(null as ByteArray?)
                    }
                    data = XmlCompiler.compile(String(bytes, Charsets.UTF_8), table)
                    compiled = true
                }
            }
            val source = ByteInputSource(data, name)
            source.method = old?.method ?: ZipEntry.DEFLATED
            map.add(source)
            if (isApk) runCatching { module.setApkSignatureBlock(null) }
            module.createApkFileWriter(temp).use { writer ->
                writer.zipAligner = if (isApk) {
                    ZipAligner.apkAligner().apply {
                        clearFileAlignment()
                        setDefaultAlignment(4)
                        setFileAlignment(ZipAligner.PREDICATE_NATIVE_LIBS, 16384)
                    }
                } else {
                    ZipAligner.noAlignment()
                }
                writer.write()
            }
        } catch (t: Throwable) {
            temp.delete()
            throw if (t is IOException) t else IOException(t.message ?: t.javaClass.simpleName, t)
        } finally {
            runCatching { module.close() }
        }
        // Same folder: an atomic rename; otherwise copy over the archive.
        if (temp.parentFile == archive.parentFile) {
            if (!temp.renameTo(archive)) {
                temp.copyTo(archive, overwrite = true)
                temp.delete()
            }
        } else {
            temp.copyTo(archive, overwrite = true)
            temp.delete()
        }
        runCatching { path.archiveRefresh() }
        return Result(archive, name, isApk, compiled)
    }
}
