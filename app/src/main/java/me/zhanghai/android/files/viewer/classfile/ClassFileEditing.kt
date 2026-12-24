/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.classfile

import android.content.Context
import android.content.Intent
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.zip.ZipFile
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.provider.archive.ArchiveWriteBack
import me.zhanghai.android.files.provider.archive.archiveFile
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.linux.SdCardAccess
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.viewer.dex.DexSmaliEditing.CompileException
import me.zhanghai.android.files.viewer.text.TextEditorActivity
import org.objectweb.asm.ClassReader

/**
 * A `.class` file, loose or inside a JAR, in the code editor: its bytecode as text, which is
 * assembled into the class again on save, and its Java, only to read.
 */
object ClassFileEditing {
    private const val DIR = "class_text"
    private const val BYTECODE = ".j"
    private const val TARGET_SUFFIX = ".target"
    private const val MAX_AGE_MS = 3L * 24 * 60 * 60 * 1000

    /** The bytecode of [path] as text, in a file for the editor; call off the main thread. */
    @Throws(IOException::class)
    fun prepareBytecode(context: Context, path: Path): File {
        val text = NativeClassFile.disassemble(read(path))
        val file = File(folder(context, path), simpleName(path) + BYTECODE)
        file.writeText(text)
        File(file.parentFile, file.name + TARGET_SUFFIX).writeText(path.toUri().toString())
        return file
    }

    /** The Java of [path], in a file for the editor; call off the main thread. */
    @Throws(IOException::class)
    fun prepareJava(context: Context, path: Path): File {
        val bytes = read(path)
        val name = try {
            ClassReader(bytes).className
        } catch (e: RuntimeException) {
            throw IOException(e.message ?: "not a class file", e)
        }
        val java = ClassFolder(path, name).use { others ->
            onBigStack { JavaSource.decompile(name) { if (it == name) bytes else others.read(it) } }
        }
        val file = File(folder(context, path), simpleName(path) + ".java")
        file.writeText(java)
        return file
    }

    fun editorIntent(context: Context, file: File): Intent =
        Intent(context, TextEditorActivity::class.java).apply {
            extraPath = Paths.get(file.absolutePath)
            if (!file.name.endsWith(BYTECODE)) putExtra(TextEditorActivity.EXTRA_ONLY_TO_READ, true)
        }

    /** The class a text of [prepareBytecode] stands for, or null for any other file. */
    fun targetFor(path: Path): Path? {
        if (!path.isLinuxPath) return null
        val file = runCatching { path.toFile() }.getOrNull() ?: return null
        if (!file.name.endsWith(BYTECODE) || file.parentFile?.parentFile?.name != DIR) return null
        return runCatching {
            Paths.get(URI(File(file.parentFile, file.name + TARGET_SUFFIX).readText()))
        }.getOrNull()
    }

    /**
     * Assembles [text] over the class [target]; throws [CompileException] with the assembler's own
     * messages. The result is that of the JAR when the class is inside one.
     */
    @Throws(IOException::class)
    fun compile(context: Context, file: File, target: Path, text: String): ArchiveWriteBack.Result? {
        val bytes = try {
            NativeClassFile.assemble(file.name, text)
        } catch (e: IOException) {
            val message = e.message.orEmpty()
            throw CompileException(message, errorLine(file.name, message))
        }
        val result = when {
            ArchiveWriteBack.isSupported(target) -> ArchiveWriteBack.write(context, target, bytes)
            target.isLinuxPath && target.toFile().canWrite() -> {
                SdCardAccess.writing(target.toFile()) { it.writeBytes(bytes) }
                null
            }
            else -> {
                target.newOutputStream().use { it.write(bytes) }
                null
            }
        }
        if (me.zhanghai.android.files.BuildConfig.DEBUG) {
            android.util.Log.i("OMClass", "Assembled ${bytes.size} bytes into ${target.fileName}")
        }
        return result
    }

    /** The line of the first `fileName:line:column` in [message], or 0. */
    internal fun errorLine(fileName: String, message: String): Int =
        Regex(Regex.escape(fileName) + ":(\\d+):").find(message)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    private fun read(path: Path): ByteArray = path.newInputStream().use { it.readBytes() }

    private fun simpleName(path: Path): String = path.fileName.toString().removeSuffix(".class").removeSuffix(".CLASS")

    /** One folder per class, so the editor shows the class's own name. */
    private fun folder(context: Context, path: Path): File {
        val root = File(context.cacheDir, DIR).apply { mkdirs() }
        val now = System.currentTimeMillis()
        root.listFiles()?.forEach { if (now - it.lastModified() > MAX_AGE_MS) it.deleteRecursively() }
        return File(root, Integer.toHexString(path.toUri().toString().hashCode())).apply {
            mkdirs()
            setLastModified(now)
        }
    }

    /**
     * The other classes around [path], whose name is [name]: the decompiler asks for the inner
     * classes and the parents. In a JAR they are looked up by name; loose, in the folders the
     * package says, or in the same folder when it is not in them.
     */
    private class ClassFolder(private val path: Path, private val name: String) : Closeable {
        private val zip: ZipFile? = if (ArchiveWriteBack.isSupported(path)) {
            runCatching { ZipFile(path.archiveFile.toFile()) }.getOrNull()
        } else {
            null
        }
        private val prefix: String? = zip?.let {
            val entry = ArchiveWriteBack.entryNameOf(path)
            if (entry.endsWith("$name.class")) entry.removeSuffix("$name.class") else null
        }
        private val root: Path? = if (zip != null) null else {
            var folder: Path? = path.toAbsolutePath().parent
            for (part in name.split('/').dropLast(1).asReversed()) {
                folder = folder?.takeIf { it.fileName?.toString() == part }?.parent
            }
            folder
        }

        fun read(other: String): ByteArray? = try {
            if (zip != null) {
                val entry = prefix?.let { zip.getEntry("$it$other.class") }
                entry?.let { found -> zip.getInputStream(found).use { it.readBytes() } }
            } else {
                val file = when {
                    root != null -> root.resolve("$other.class")
                    other.substringBeforeLast('/', "") == name.substringBeforeLast('/', "") ->
                        path.resolveSibling(other.substringAfterLast('/') + ".class")
                    else -> null
                }
                file?.newInputStream()?.use { it.readBytes() }
            }
        } catch (_: IOException) {
            null
        }

        override fun close() {
            zip?.close()
        }
    }
}

/** Runs [work] on a thread with room for the recursion of the decompiler, and waits for it. */
internal fun <T> onBigStack(work: () -> T): T {
    var result: Result<T>? = null
    val thread = Thread(null, { result = runCatching(work) }, "om-java", BIG_STACK)
    thread.isDaemon = true
    thread.start()
    try {
        thread.join()
    } catch (e: InterruptedException) {
        thread.interrupt()
        throw e
    }
    return result!!.getOrThrow()
}

internal const val BIG_STACK = 32L * 1024 * 1024
