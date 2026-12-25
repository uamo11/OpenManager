/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.dex

import com.android.tools.smali.baksmali.Adaptors.ClassDefinition
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.StringWriter
import java.lang.ref.SoftReference
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import me.zhanghai.android.files.viewer.classfile.BIG_STACK
import me.zhanghai.android.files.viewer.classfile.JavaToolsPlugin
import me.zhanghai.android.files.viewer.classfile.onBigStack

/**
 * Java source of the classes of a DEX or an APK: each class is translated to a Java class file
 * (dex2jar) and that one is decompiled (CFR). Where that is not possible, its smali is shown.
 */
object JavaDecompilerEngine {

    /** `Lcom/foo/Bar;`, `com.foo.Bar` or `com/foo/Bar` as `com/foo/Bar`. */
    private fun internalName(name: String): String =
        if (name.startsWith("L") && name.endsWith(";")) name.substring(1, name.length - 1) else name.replace('.', '/')

    /** The classes of an open DEX or APK, with the last class files that were asked for. */
    private class Classes(dexFiles: List<File>) {
        private val dex = JavaToolsPlugin.tools().openDex(dexFiles)
        private var kept = 0
        private val files = LinkedHashMap<String, ByteArray>(64, 0.75f, true)

        val names: Collection<String> get() = dex.names()

        @Synchronized
        fun classFile(name: String): ByteArray? {
            files[name]?.let { return it }
            val bytes = dex.translate(name) ?: return null
            files[name] = bytes
            kept += bytes.size
            val oldest = files.entries.iterator()
            while (kept > MAX_KEPT && files.size > 1) {
                kept -= oldest.next().value.size
                oldest.remove()
            }
            return bytes
        }

        /** The classes that are not inside another one: a source file each. */
        fun topLevelNames(): List<String> {
            val all = names.toHashSet()
            return names.filterNot { name ->
                generateSequence(name.lastIndexOf('$')) { name.lastIndexOf('$', it - 1) }
                    .takeWhile { it > name.lastIndexOf('/') + 1 }
                    .any { name.substring(0, it) in all }
            }
        }
    }

    private const val MAX_KEPT = 8 * 1024 * 1024

    private var lastKey = ""
    private var last: SoftReference<Classes>? = null

    /** Reading the outline of a big DEX takes a second or two: the last one is kept. */
    @Synchronized
    private fun classesOf(inputFile: File, dexFiles: () -> List<File>): Classes {
        val key = "${inputFile.absolutePath}|${inputFile.length()}|${inputFile.lastModified()}"
        if (key == lastKey) last?.get()?.let { return it }
        return Classes(dexFiles()).also {
            lastKey = key
            last = SoftReference(it)
        }
    }

    /**
     * Sanitizes an arbitrary class name, descriptor, or path into a secure relative source file path
     * to protect against Path Traversal and Zip Slip attacks (GHSA-hvp5-5x4f-33fq / CWE-22).
     *
     * - Eliminates directory traversal sequences (".." and ".").
     * - Disallows absolute paths (leading slashes, Windows drive prefixes).
     * - Replaces illegal filesystem characters (:, *, ?, ", <, >, |, \0, etc.) with _.
     * - Prevents empty or hidden path components.
     * - Returns a relative path formatted with forward slashes ending with ".java" (e.g. "com/example/MyClass.java").
     */
    fun sanitizeRelativeSourcePath(className: String): String {
        var clean = className.trim()
        if (clean.startsWith("L") && clean.endsWith(";")) {
            clean = clean.substring(1, clean.length - 1)
        }

        clean = clean.replace('\\', '/').replace('.', '/')

        if (clean.length >= 2 && clean[1] == ':' && clean[0].isLetter()) {
            clean = clean.substring(2)
        }

        val segments = clean.split('/')
        val safeSegments = mutableListOf<String>()

        for (segment in segments) {
            val trimmed = segment.trim()
            if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") {
                continue
            }

            val sanitized = buildString {
                for (ch in trimmed) {
                    if (ch in "<>:\"/\\|?*" || ch.code in 0..31) {
                        append('_')
                    } else {
                        append(ch)
                    }
                }
            }.trim('.', ' ')

            if (sanitized.isNotEmpty()) {
                val bounded = if (sanitized.length > 128) sanitized.substring(0, 128) else sanitized
                safeSegments.add(bounded)
            }
        }

        if (safeSegments.isEmpty()) {
            return "unnamed/Class_${System.nanoTime() and 0xFFFF}.java"
        }

        val relativePath = safeSegments.joinToString("/") + ".java"

        if (relativePath.startsWith("/") || relativePath.contains("..")) {
            return "sanitized/Class_${System.nanoTime() and 0xFFFF}.java"
        }

        return relativePath
    }


    /**
     * Converts a DEX descriptor (e.g., "Lcom/example/MyClass;" or "I") or path into a standard Java type/class name ("com.example.MyClass" or "int").
     */
    fun normalizeClassName(descriptorOrName: String): String {
        val clean = descriptorOrName.trim()
        if (clean.startsWith("[")) {
            return normalizeClassName(clean.substring(1)) + "[]"
        }
        return when (clean) {
            "V" -> "void"
            "Z" -> "boolean"
            "B" -> "byte"
            "S" -> "short"
            "C" -> "char"
            "I" -> "int"
            "J" -> "long"
            "F" -> "float"
            "D" -> "double"
            else -> {
                val stripped = if (clean.startsWith("L") && clean.endsWith(";")) {
                    clean.substring(1, clean.length - 1)
                } else {
                    clean
                }
                stripped.replace('/', '.')
            }
        }
    }

    /**
     * Extracts all .dex files from an APK/ZIP (or returns the file itself if it's already a .dex file).
     */
    private fun extractDexFiles(inputFile: File, workDir: File): List<File> {
        if (inputFile.name.endsWith(".dex", ignoreCase = true)) {
            return listOf(inputFile)
        }
        workDir.mkdirs()
        val dexFiles = mutableListOf<File>()
        ZipFile(inputFile).use { zip ->
            for (entry in zip.entries()) {
                val name = entry.name
                if (entry.isDirectory || name.contains('/') || !name.startsWith("classes") || !name.endsWith(".dex")) continue
                val dex = File(workDir, name)
                zip.getInputStream(entry).use { input -> dex.outputStream().use { input.copyTo(it) } }
                if (dex.length() > 0) dexFiles += dex
            }
        }
        return dexFiles.sortedBy { DexEngine.dexFileOrder(it.name) }
    }

    /** Runs [work] with a folder for the DEX files of an APK. */
    private inline fun <T> withWorkFolder(beside: File, work: (File) -> T): T {
        val folder = File(beside, ".dex_java_${System.nanoTime()}")
        try {
            return work(folder)
        } finally {
            folder.deleteRecursively()
        }
    }

    /** The smali of a class in a comment, for one whose Java does not come out. */
    private fun smaliInComment(dexFiles: List<File>, name: String, reason: Throwable): String {
        val header = "// ${name.replace('/', '.')}: ${reason.message ?: reason.javaClass.simpleName}\n"
        val classDef = dexFiles.firstNotNullOfOrNull { dex ->
            runCatching {
                me.zhanghai.android.files.filelist.ApktoolEngine.loadDexSafely(dex).classes.find { it.type == "L$name;" }
            }.getOrNull()
        } ?: return header
        return runCatching {
            val text = StringWriter()
            BaksmaliWriter(text).use { ClassDefinition(BaksmaliOptions(), classDef).writeTo(it) }
            header + "/*\n" + text.toString().replace("*/", "* /") + "*/\n"
        }.getOrDefault(header)
    }

    private fun java(classes: Classes, name: String, dexFiles: () -> List<File>): String =
        try {
            JavaToolsPlugin.tools().decompile(name, classes::classFile)
        } catch (e: Throwable) {
            smaliInComment(dexFiles(), name, e)
        }

    /** Decompiles one class of a DEX or an APK. The inner classes come inside. */
    fun decompileClass(inputFile: File, classDescriptorOrName: String): String {
        val name = internalName(classDescriptorOrName.trim())
        return withWorkFolder(inputFile.parentFile ?: File(".")) { folder ->
            val dexFiles by lazy { extractDexFiles(inputFile, folder) }
            try {
                val classes = classesOf(inputFile) { dexFiles }
                if (name in classes.names) {
                    onBigStack { java(classes, name) { dexFiles } }
                } else {
                    "// Class '${name.replace('/', '.')}' not found in ${inputFile.name}\n"
                }
            } catch (e: Throwable) {
                smaliInComment(runCatching { dexFiles }.getOrDefault(emptyList()), name, e)
            }
        }
    }

    /**
     * Decompiles every class of a DEX or an APK, several at a time, and gives each source file to
     * [write], one after another on this thread. Throws [InterruptedException] when cancelled.
     */
    private fun decompileAll(
        inputFiles: List<File>,
        workFolder: File,
        isCancelled: (() -> Boolean)?,
        onProgress: ((current: Int, total: Int, currentClass: String) -> Unit)?,
        write: (path: String, source: String) -> Unit
    ) {
        fun checkCancelled() {
            if (isCancelled?.invoke() == true) throw InterruptedException("Decompilation cancelled by user")
        }
        checkCancelled()
        val dexFiles = inputFiles.flatMap { extractDexFiles(it, workFolder) }
        if (dexFiles.isEmpty()) throw IOException("${inputFiles.firstOrNull()?.name}: no DEX files")
        val classes = Classes(dexFiles)
        val names = classes.topLevelNames()
        // Each one needs its share of the heap.
        val threads = minOf(
            Runtime.getRuntime().availableProcessors(), (Runtime.getRuntime().maxMemory() / HEAP_PER_THREAD).toInt(), 6
        ).coerceAtLeast(1)
        val executor = Executors.newFixedThreadPool(threads) { work ->
            Thread(null, work, "om-java", BIG_STACK).apply { isDaemon = true }
        }
        try {
            val results = ExecutorCompletionService<Pair<String, String>>(executor)
            val waiting = names.iterator()
            var running = 0
            var done = 0
            while (true) {
                // A few ahead only: the sources wait in memory until they are written.
                while (running < threads * 2 && waiting.hasNext()) {
                    val name = waiting.next()
                    results.submit { name to java(classes, name) { dexFiles } }
                    running++
                }
                if (running == 0) break
                val result = results.poll(200, TimeUnit.MILLISECONDS)
                checkCancelled()
                if (result == null) continue
                running--
                val (name, source) = result.get()
                onProgress?.invoke(++done, names.size, name.replace('/', '.'))
                write(sanitizeRelativeSourcePath(name), source)
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private const val HEAP_PER_THREAD = 80L * 1024 * 1024

    /**
     * Decompiles all the classes of a DEX or an APK into a ZIP of Java sources. No ZIP is left when
     * it is cancelled or fails.
     */
    fun decompileToZip(
        inputFile: File,
        outputZipFile: File,
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((current: Int, total: Int, currentClass: String) -> Unit)? = null
    ): File = decompileToZip(listOf(inputFile), outputZipFile, isCancelled, onProgress)

    fun decompileToZip(
        inputFiles: List<File>,
        outputZipFile: File,
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((current: Int, total: Int, currentClass: String) -> Unit)? = null
    ): File {
        var finished = false
        try {
            withWorkFolder(outputZipFile.parentFile ?: File(".")) { folder ->
                val used = HashSet<String>()
                ZipOutputStream(FileOutputStream(outputZipFile).buffered()).use { zip ->
                    decompileAll(inputFiles, folder, isCancelled, onProgress) { path, source ->
                        // Two names can become the same one once their odd characters are gone.
                        zip.putNextEntry(ZipEntry(uniquePath(path, used)))
                        zip.write(source.toByteArray())
                        zip.closeEntry()
                    }
                }
            }
            finished = true
        } finally {
            if (!finished) outputZipFile.delete()
        }
        return outputZipFile
    }

    /** Decompiles all the classes of a DEX or an APK into a folder, with a folder for each package. */
    fun decompileToDirectory(
        inputFile: File,
        outputDir: File,
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((current: Int, total: Int, currentClass: String) -> Unit)? = null
    ): File {
        outputDir.mkdirs()
        val root = outputDir.canonicalPath + File.separator
        withWorkFolder(outputDir.parentFile ?: outputDir) { folder ->
            val used = HashSet<String>()
            decompileAll(listOf(inputFile), folder, isCancelled, onProgress) { path, source ->
                val target = File(outputDir, uniquePath(path, used))
                if (target.canonicalPath.startsWith(root)) {
                    target.parentFile?.mkdirs()
                    target.writeText(source)
                }
            }
        }
        return outputDir
    }

    /** `a/B.java`, or `a/B_2.java`… when it is taken, also by `a/b.java`: storage ignores the case. */
    private fun uniquePath(path: String, used: MutableSet<String>): String =
        generateSequence(1) { it + 1 }
            .map { if (it == 1) path else path.removeSuffix(".java") + "_$it.java" }
            .first { used.add(it.lowercase(java.util.Locale.ROOT)) }
}
