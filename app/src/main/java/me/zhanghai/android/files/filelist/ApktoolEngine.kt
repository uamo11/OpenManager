/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import me.zhanghai.android.files.util.localizedText
import me.zhanghai.android.files.R
import com.android.tools.smali.baksmali.Adaptors.ClassDefinition
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import me.zhanghai.android.files.file.AxmlDecoder
import me.zhanghai.android.files.file.AxmlEngine
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.StringWriter
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Resilient, multi-platform Apktool engine for Android.
 * Runs seamlessly both in-process (via ApktoolExecutionService) and standalone (via ApktoolCli / app_process).
 */
object ApktoolEngine {

    const val VERSION = "2.9.3"

    data class DecompileOptions(
        val disassembleDex: Boolean = true,
        val decodeResources: Boolean = true,
        val forceOverwrite: Boolean = false,
        val apiLevel: Int = 34
    )

    data class RecompileOptions(
        val forceOverwrite: Boolean = false,
        val signAfterBuild: Boolean = false,
        val apiLevel: Int = 34
    )

    interface ApktoolListener {
        fun onProgress(message: String, detail: String, percentage: Int)
        fun onLog(message: String)
    }

    /**
     * Resolves the highest supported Opcodes instance without throwing UnsupportedOperationException on modern DEX versions.
     */
    fun getSafeOpcodes(preferredApi: Int = 34): Opcodes {
        val candidateApis = intArrayOf(preferredApi, 34, 30, 28, 26, 21, 19)
        for (api in candidateApis) {
            try {
                return Opcodes.forApi(api)
            } catch (_: Throwable) {}
        }
        return try {
            Opcodes.getDefault()
        } catch (_: Throwable) {
            Opcodes.forApi(20)
        }
    }

    /**
     * Safely loads a DEX file using descending API levels (34 down to 19) to guarantee
     * compatibility with all DEX versions (DEX 035 up to 040+).
     */
    fun loadDexSafely(dexFile: File): DexBackedDexFile {
        val apisToTry = intArrayOf(34, 33, 30, 28, 26, 24, 21, 19)
        for (api in apisToTry) {
            try {
                return DexFileFactory.loadDexFile(dexFile, Opcodes.forApi(api))
            } catch (_: Throwable) {}
        }
        return DexFileFactory.loadDexFile(dexFile, Opcodes.getDefault())
    }

    /**
     * Decompiles an APK archive into a structured project directory:
     * - AndroidManifest.xml (decoded text + .orig binary)
     * - res/ (decoded binary XMLs + .orig binaries, raw assets)
     * - classes*.dex -> smali/, smali_classes2/, etc.
     * - apktool.yml metadata
     */
    fun decompileApk(
        inputApk: File,
        outputDir: File,
        options: DecompileOptions = DecompileOptions(),
        isCancelled: () -> Boolean = { false },
        listener: ApktoolListener? = null
    ) {
        if (!inputApk.exists()) {
            throw IllegalArgumentException("Input APK file not found: ${inputApk.absolutePath}")
        }

        if (outputDir.exists() && options.forceOverwrite) {
            outputDir.deleteRecursively()
        }
        outputDir.mkdirs()
        val canonicalProjectDir = outputDir.canonicalPath + File.separator

        listener?.onLog("I: Using Apktool $VERSION on ${inputApk.name}")
        listener?.onProgress(localizedText(R.string.om_prog_counting_apk, "Counting APK files…"), "", -1)

        // Count total entries for progress calculation
        var totalEntries = 0
        try {
            FileInputStream(inputApk).use { inStream ->
                ZipInputStream(inStream).use { zipIn ->
                    while (zipIn.nextEntry != null) {
                        totalEntries++
                    }
                }
            }
        } catch (_: Throwable) {}

        if (isCancelled()) throw InterruptedException()

        var currentEntry = 0
        val buffer = ByteArray(65536)

        // Entries the APK keeps uncompressed (native libraries, resources.arsc, some assets): the
        // rebuilt APK stores them the same way, or Android cannot load them in place.
        val storedEntries = java.util.TreeSet<String>()
        FileInputStream(inputApk).use { inStream ->
            ZipInputStream(inStream).use { zipIn ->
                var entry = zipIn.nextEntry
                while (entry != null) {
                    if (isCancelled()) throw InterruptedException()

                    currentEntry++
                    val name = entry.name
                    if (!entry.isDirectory && entry.method == ZipEntry.STORED && !isSignatureFile(name)) {
                        storedEntries += name
                    }
                    val pct = if (totalEntries > 0) (currentEntry * 100) / totalEntries else -1
                    if (currentEntry % 15 == 0 || currentEntry == totalEntries) {
                        listener?.onProgress(localizedText(R.string.om_prog_extracting_resources, "Extracting resources (%1\$d%%)", pct), name, pct)
                    }

                    // META-INF is kept, but not the old signature: services/ (ServiceLoader), kotlin
                    // modules and versions are part of the app; without them a rebuilt app that
                    // was not even changed closes at start (user report, 2.0.62).
                    if (!entry.isDirectory && !isSignatureFile(name)) {
                        try {
                            val targetFile = File(outputDir, name).canonicalFile
                            if (!targetFile.canonicalPath.startsWith(canonicalProjectDir)) {
                                // Defensive Zip Slip protection
                                zipIn.closeEntry()
                                entry = zipIn.nextEntry
                                continue
                            }
                            targetFile.parentFile?.mkdirs()

                            // Only XML is decoded: everything else (dex, .so, big assets) streams to
                            // its file instead of being held whole in memory (user OOM logs).
                            val decodable = options.decodeResources && name.endsWith(".xml") &&
                                (name == "AndroidManifest.xml" || name.startsWith("res/"))
                            if (!decodable) {
                                FileOutputStream(targetFile).use { out ->
                                    var n: Int
                                    while (zipIn.read(buffer).also { n = it } != -1) {
                                        if (isCancelled()) throw InterruptedException()
                                        out.write(buffer, 0, n)
                                    }
                                }
                                zipIn.closeEntry()
                                entry = zipIn.nextEntry
                                continue
                            }
                            val baos = ByteArrayOutputStream()
                            var bytesRead: Int
                            while (zipIn.read(buffer).also { bytesRead = it } != -1) {
                                if (isCancelled()) throw InterruptedException()
                                baos.write(buffer, 0, bytesRead)
                            }
                            val entryBytes = baos.toByteArray()

                            if (options.decodeResources && name == "AndroidManifest.xml" && AxmlDecoder.isAxml(entryBytes)) {
                                val decoded = try {
                                    AxmlDecoder.decode(entryBytes)
                                } catch (_: Throwable) {
                                    null
                                }
                                if (decoded != null) {
                                    FileOutputStream(targetFile).use { it.write(decoded.toByteArray(StandardCharsets.UTF_8)) }
                                    val origFile = File(outputDir, "AndroidManifest.xml.orig")
                                    FileOutputStream(origFile).use { it.write(entryBytes) }
                                } else {
                                    FileOutputStream(targetFile).use { it.write(entryBytes) }
                                }
                            } else if (options.decodeResources && name.startsWith("res/") && name.endsWith(".xml") && AxmlDecoder.isAxml(entryBytes)) {
                                val decoded = try {
                                    AxmlDecoder.decode(entryBytes)
                                } catch (_: Throwable) {
                                    null
                                }
                                if (decoded != null) {
                                    FileOutputStream(targetFile).use { it.write(decoded.toByteArray(StandardCharsets.UTF_8)) }
                                    val origFile = File(outputDir, "$name.orig").canonicalFile
                                    if (origFile.canonicalPath.startsWith(canonicalProjectDir)) {
                                        origFile.parentFile?.mkdirs()
                                        FileOutputStream(origFile).use { it.write(entryBytes) }
                                    }
                                } else {
                                    FileOutputStream(targetFile).use { it.write(entryBytes) }
                                }
                            } else {
                                FileOutputStream(targetFile).use { it.write(entryBytes) }
                            }
                        } catch (ie: InterruptedException) {
                            throw ie
                        } catch (entryErr: Throwable) {
                            entryErr.printStackTrace()
                        }
                    }
                    zipIn.closeEntry()
                    entry = zipIn.nextEntry
                }
            }
        }

        if (isCancelled()) throw InterruptedException()

        // Generate apktool.yml metadata
        val yml = """
            version: $VERSION
            apkFileName: ${inputApk.name}
            isFrameworkApk: false
            packageInfo:
              forcedPackageId: '127'
            versionInfo:
              versionCode: '1'
              versionName: '1.0'
            compressionType: false
            doNotCompress:
            - arsc
            - png
            - webp
            - jpg
            - ogg
            - mp3
        """.trimIndent() + storedEntries.joinToString("") { "\n- " + yamlQuote(it) } + "\n"
        val ymlFile = File(outputDir, "apktool.yml")
        FileOutputStream(ymlFile).use { it.write(yml.toByteArray(StandardCharsets.UTF_8)) }

        // Disassemble classes*.dex into smali/ directories if requested
        if (options.disassembleDex) {
            val dexFilesInProject = outputDir.listFiles { f -> f.isFile && f.name.startsWith("classes") && f.name.endsWith(".dex") } ?: emptyArray()
            dexFilesInProject.sortBy { it.name }
            val smaliState = StringBuilder()

            for (dexFile in dexFilesInProject) {
                if (isCancelled()) throw InterruptedException()
                val smaliDirName = if (dexFile.name == "classes.dex") "smali" else "smali_${dexFile.name.removeSuffix(".dex")}"
                val smaliOutDir = File(outputDir, smaliDirName)
                smaliOutDir.mkdirs()

                listener?.onLog("I: Disassembling ${dexFile.name} to $smaliDirName...")
                listener?.onProgress(localizedText(R.string.om_prog_disassembling_smali, "Disassembling %1\$s to smali…", dexFile.name), "", -1)

                try {
                    val dexBacked = loadDexSafely(dexFile)
                    val baksmaliOpts = BaksmaliOptions().apply {
                        deodex = false
                        parameterRegisters = true
                    }
                    val totalClasses = dexBacked.classes.size
                    var classCount = 0

                    for (classDef in dexBacked.classes) {
                        if (isCancelled()) throw InterruptedException()
                        classCount++
                        val cType = classDef.type
                        val relPath = cType.removePrefix("L").removeSuffix(";").replace('/', File.separatorChar) + ".smali"
                        val targetSmaliFile = File(smaliOutDir, relPath)
                        targetSmaliFile.parentFile?.mkdirs()

                        try {
                            val sw = StringWriter()
                            BaksmaliWriter(sw).use { w ->
                                ClassDefinition(baksmaliOpts, classDef).writeTo(w)
                            }
                            targetSmaliFile.writeText(sw.toString(), StandardCharsets.UTF_8)
                        } catch (classEx: Throwable) {
                            // Defensive recovery: write stub for obfuscated/corrupted class definition
                            val fallbackContent = """
                                # Failed to disassemble class $cType: ${classEx.message}
                                .class public $cType
                                .super Ljava/lang/Object;
                            """.trimIndent()
                            targetSmaliFile.writeText(fallbackContent, StandardCharsets.UTF_8)
                        }
                    }
                    listener?.onLog("I: Successfully disassembled $classCount classes from ${dexFile.name}")
                    smaliState.append(smaliDirName).append(' ').append(smaliFingerprint(smaliOutDir)).append('\n')
                } catch (dexEx: Throwable) {
                    listener?.onLog("W: Failed to fully disassemble ${dexFile.name}: ${dexEx.message}")
                }
            }
            try {
                File(outputDir, SMALI_STATE_FILE).writeText(smaliState.toString(), StandardCharsets.UTF_8)
            } catch (_: Throwable) {}
        }

        listener?.onLog("I: Done! Project created at: ${outputDir.absolutePath}")
    }

    /**
     * What each smali folder looked like right after decompiling ("smali <fingerprint>" lines).
     * A ".orig" file is never packed into the APK.
     */
    const val SMALI_STATE_FILE = "smali_state.orig"

    /**
     * A fingerprint of a smali folder: its files' paths, sizes and modification times. Any edit,
     * new or deleted file changes it. Order-free, so the file system's listing order does not matter.
     */
    fun smaliFingerprint(dir: File): String {
        var count = 0
        var sum = 0L
        val base = dir.absolutePath.length
        dir.walkTopDown().filter { it.isFile }.forEach { f ->
            count++
            var h = f.absolutePath.substring(base).hashCode().toLong() * -0x61c8864680b583ebL
            h = (h xor f.length()) * -0x4b47d5b1b5a9a2f5L
            h = (h xor f.lastModified()) * -0x61c8864680b583ebL
            sum += h xor (h ushr 29)
        }
        return "$count:${java.lang.Long.toHexString(sum)}"
    }

    private fun readSmaliState(projectDir: File): Map<String, String> = try {
        File(projectDir, SMALI_STATE_FILE).readLines(StandardCharsets.UTF_8)
            .mapNotNull { line -> line.trim().split(' ').takeIf { it.size == 2 }?.let { it[0] to it[1] } }
            .toMap()
    } catch (_: Throwable) {
        emptyMap()
    }

    /**
     * The API level whose DEX format matches [dex]'s header ("dex\n035" -> 23), or null. A rebuilt
     * DEX keeps the original format: one written as 040 does not load on Android 10 and older.
     */
    fun apiForDexVersion(dex: File): Int? {
        val header = ByteArray(8)
        val read = try { dex.inputStream().use { it.read(header) } } catch (_: Throwable) { -1 }
        if (read != 8 || header[0] != 'd'.code.toByte() || header[1] != 'e'.code.toByte() || header[2] != 'x'.code.toByte()) return null
        val version = String(header, 4, 3, StandardCharsets.US_ASCII).toIntOrNull() ?: return null
        return when (version) {
            35 -> 23
            37 -> 25
            38 -> 27
            39 -> 29
            40 -> 34
            41 -> 35
            else -> null
        }
    }

    /** The APK signature (v1) files in META-INF: never copied into a rebuilt APK. */
    fun isSignatureFile(path: String): Boolean {
        if (!path.startsWith("META-INF/")) return false
        val name = path.removePrefix("META-INF/")
        if (name.contains('/')) return false
        val upper = name.uppercase(java.util.Locale.ROOT)
        return upper == "MANIFEST.MF" || upper.startsWith("SIG-") || upper.endsWith(".SF") ||
            upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC")
    }

    private fun yamlQuote(value: String): String = "'" + value.replace("'", "''") + "'"

    /** The doNotCompress list of apktool.yml: extensions ("arsc") and paths ("lib/arm64-v8a/x.so"). */
    fun readDoNotCompress(yml: File): Set<String> {
        val text = try { yml.readText(StandardCharsets.UTF_8) } catch (_: Throwable) { return emptySet() }
        val out = HashSet<String>()
        var inList = false
        for (line in text.lines()) {
            if (line.startsWith("doNotCompress:")) { inList = true; continue }
            if (!inList) continue
            val t = line.trim()
            if (!t.startsWith("- ")) { if (t.isNotEmpty()) inList = false; continue }
            var v = t.removePrefix("- ").trim()
            if (v.length >= 2 && v.startsWith("'") && v.endsWith("'")) v = v.substring(1, v.length - 1).replace("''", "'")
            else if (v.length >= 2 && v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length - 1)
            if (v.isNotEmpty()) out += v
        }
        return out
    }

    /**
     * Reassembles smali/ directories into DEX files and compiles the project into an APK archive.
     */
    fun recompileApk(
        projectDir: File,
        outputApk: File,
        options: RecompileOptions = RecompileOptions(),
        isCancelled: () -> Boolean = { false },
        listener: ApktoolListener? = null
    ) {
        if (!projectDir.exists() || !projectDir.isDirectory) {
            throw IllegalArgumentException("Project directory not found: ${projectDir.absolutePath}")
        }

        outputApk.parentFile?.mkdirs()
        listener?.onLog("I: Using Apktool $VERSION to recompile ${projectDir.name}")
        listener?.onProgress(localizedText(R.string.om_prog_rebuilding, "Rebuilding the APK project…"), "", -1)

        // 1. Reassemble smali directories into classes*.dex
        val smaliDirs = projectDir.listFiles { f -> f.isDirectory && f.name.startsWith("smali") } ?: emptyArray()
        smaliDirs.sortBy { it.name }
        val smaliState = readSmaliState(projectDir)
        val newSmaliState = StringBuilder()

        for (sDir in smaliDirs) {
            if (isCancelled()) throw InterruptedException()
            val dexName = if (sDir.name == "smali") "classes.dex" else "${sDir.name.removePrefix("smali_")}.dex"
            val targetDexFile = File(projectDir, dexName)
            // Smali not edited since decompiling: the original DEX goes back unchanged, byte for
            // byte, as apktool and MT Manager do. Reassembling it changed the file, and an app that
            // checks its own DEX (or a packer) closed at start after a plain rebuild (a319).
            val fingerprint = smaliFingerprint(sDir)
            if (targetDexFile.isFile && smaliState[sDir.name] == fingerprint) {
                listener?.onLog("I: ${sDir.name} unchanged: keeping the original $dexName")
                newSmaliState.append(sDir.name).append(' ').append(fingerprint).append('\n')
                continue
            }
            val originalApi = apiForDexVersion(targetDexFile)
            val smaliFiles = mutableListOf<String>()
            sDir.walkTopDown().filter { it.isFile && it.extension == "smali" }.forEach {
                smaliFiles.add(it.absolutePath)
            }

            if (smaliFiles.isNotEmpty()) {
                listener?.onLog("I: Assembling $dexName (${smaliFiles.size} smali files)...")
                listener?.onProgress(localizedText(R.string.om_prog_assembling, "Assembling %1\$s (%2\$d smali files)…", dexName, smaliFiles.size), "", -1)

                // The original DEX format first (an app for old Android keeps loading there), then
                // the oldest newer ones for code that needs newer instructions: DEX 038 (Android 8)
                // and 039 (Android 9) before 040, which Android 10 and older refuse ("Dex version
                // 040 is not supported", a323).
                val apiLevels = listOfNotNull(originalApi, 26, 28, options.apiLevel).distinct()
                var assembleSuccess = false
                var lastAssembleError: Throwable? = null

                for (api in apiLevels) {
                    try {
                        val smaliOpts = SmaliOptions().apply {
                            apiLevel = api
                            outputDexFile = targetDexFile.absolutePath
                            verboseErrors = false
                        }
                        if (Smali.assemble(smaliOpts, smaliFiles)) {
                            assembleSuccess = true
                            listener?.onLog("I: Successfully assembled $dexName using API $api")
                            newSmaliState.append(sDir.name).append(' ').append(fingerprint).append('\n')
                            break
                        }
                    } catch (t: Throwable) {
                        // Another API level needs the same memory: stop and report it instead of
                        // filling the heap again (the app's other threads then crash). Smali's
                        // worker threads hand it over wrapped (RuntimeException(ExecutionException)).
                        var cause: Throwable? = t
                        while (cause != null && cause !is OutOfMemoryError) cause = cause.cause
                        if (cause != null) {
                            throw java.io.IOException("Not enough memory to assemble $dexName (${smaliFiles.size} smali files)", cause)
                        }
                        lastAssembleError = t
                    }
                }

                // Never an APK without this DEX (or with the stale one): the app would not start.
                if (!assembleSuccess) {
                    val reason = lastAssembleError?.message ?: "smali reported errors (see the log above)"
                    listener?.onLog("E: Cannot assemble $dexName: $reason")
                    throw java.io.IOException("Cannot assemble $dexName from ${sDir.name}: $reason", lastAssembleError)
                }
            }
        }

        // The DEX files now match the smali: an unchanged rebuild next time reuses them.
        if (smaliDirs.isNotEmpty()) {
            try {
                File(projectDir, SMALI_STATE_FILE).writeText(newSmaliState.toString(), StandardCharsets.UTF_8)
            } catch (_: Throwable) {}
        }

        if (isCancelled()) throw InterruptedException()

        // 2. Count files for progress tracking
        var totalFiles = 0
        fun countFiles(dir: File) {
            val list = dir.listFiles() ?: return
            for (f in list) {
                if (f.isDirectory) {
                    if (!f.name.startsWith("smali")) {
                        countFiles(f)
                    }
                } else {
                    val name = f.name
                    if (name != "apktool.yml" && !name.endsWith(".orig")) {
                        totalFiles++
                    }
                }
            }
        }
        try { countFiles(projectDir) } catch (_: Throwable) {}

        // 3. Packaging into output APK
        // An edited AndroidManifest.xml or res XML is text: compile it to binary XML (it used to go
        // in as text and the APK did not install, a243). The table loads once, on the first one.
        var xmlTable: com.reandroid.arsc.chunk.TableBlock? = null
        fun compiledXmlOrRaw(relPath: String, bytes: ByteArray): ByteArray {
            if (!XmlCompiler.isCompiledXmlPath(relPath) || !XmlCompiler.isTextXml(bytes)) return bytes
            try {
                val table = xmlTable ?: XmlCompiler.loadTable(projectDir).also { xmlTable = it }
                val compiled = XmlCompiler.compile(String(bytes, StandardCharsets.UTF_8), table)
                listener?.onLog("I: Compiled $relPath to binary XML (${compiled.size} bytes)")
                return compiled
            } catch (t: Throwable) {
                // Never an APK with a text XML inside: Android would refuse to install it.
                throw java.io.IOException("Cannot compile $relPath: ${t.message ?: t.javaClass.simpleName}", t)
            }
        }
        val doNotCompress = readDoNotCompress(File(projectDir, "apktool.yml"))
        var currentFile = 0
        val baseCanonical = projectDir.canonicalPath
        FileOutputStream(outputApk).use { outStream ->
            ZipOutputStream(outStream).use { zipOut ->
                fun addDirectoryToZip(currentDir: File) {
                    val list = currentDir.listFiles() ?: return
                    for (file in list) {
                        if (isCancelled()) throw InterruptedException()

                        val relPath = file.canonicalPath.removePrefix(baseCanonical).trimStart('/', '\\').replace('\\', '/')
                        if (file.isDirectory) {
                            if (!file.name.startsWith("smali")) {
                                addDirectoryToZip(file)
                            }
                        } else {
                            if (relPath == "apktool.yml" || relPath.endsWith(".orig") || relPath.startsWith("smali/") || relPath.startsWith("smali\\")) {
                                continue
                            }
                            // An old signature (from a project made elsewhere) would not match.
                            if (isSignatureFile(relPath)) continue

                            currentFile++
                            val pct = if (totalFiles > 0) (currentFile * 100) / totalFiles else -1
                            if (currentFile % 20 == 0 || currentFile == totalFiles) {
                                listener?.onProgress(localizedText(R.string.om_prog_packaging_pct, "Packaging APK (%1\$d%%)", pct), relPath, pct)
                            }

                            val origFile = File(currentDir, "${file.name}.orig")
                            val entry = ZipEntry(relPath)
                            val lowerPath = relPath.lowercase()
                            // As the original APK had it, and native libraries always uncompressed:
                            // with extractNativeLibs="false" (the default today) Android loads them
                            // straight from the APK and a compressed one makes the app close at start.
                            val storedType = relPath in doNotCompress || lowerPath.endsWith(".so") ||
                                lowerPath.endsWith(".arsc") || lowerPath.endsWith(".png") ||
                                lowerPath.endsWith(".jpg") || lowerPath.endsWith(".webp") ||
                                lowerPath.endsWith(".ogg") || lowerPath.endsWith(".mp3") ||
                                doNotCompress.any { !it.contains('/') && !it.contains('.') && lowerPath.endsWith(".$it") }
                            // Not an XML to compile: streamed from its file (a big asset or .so read
                            // whole, per file, filled the heap on large APKs; user OOM logs).
                            if (!origFile.exists() && !XmlCompiler.isCompiledXmlPath(relPath)) {
                                if (storedType) {
                                    val crc = CRC32()
                                    file.inputStream().use { ins ->
                                        val buf = ByteArray(65536)
                                        var n: Int
                                        while (ins.read(buf).also { n = it } != -1) crc.update(buf, 0, n)
                                    }
                                    entry.method = ZipEntry.STORED
                                    entry.size = file.length()
                                    entry.compressedSize = file.length()
                                    entry.crc = crc.value
                                } else {
                                    entry.method = ZipEntry.DEFLATED
                                }
                                zipOut.putNextEntry(entry)
                                file.inputStream().use { it.copyTo(zipOut, 65536) }
                                zipOut.closeEntry()
                                continue
                            }

                            var dataBytes: ByteArray
                            if (origFile.exists()) {
                                val currentText = try { file.readText(StandardCharsets.UTF_8) } catch (_: Throwable) { "" }
                                val origBytes = origFile.readBytes()
                                val origText = if (AxmlDecoder.isAxml(origBytes)) {
                                    try { AxmlDecoder.decode(origBytes) } catch (_: Throwable) { null }
                                } else {
                                    origBytes.toString(StandardCharsets.UTF_8)
                                }
                                dataBytes = if (currentText == origText || origText == null) {
                                    origBytes
                                } else {
                                    compiledXmlOrRaw(relPath, file.readBytes())
                                }
                            } else {
                                dataBytes = compiledXmlOrRaw(relPath, file.readBytes())
                            }

                            if (storedType) {
                                entry.method = ZipEntry.STORED
                                entry.size = dataBytes.size.toLong()
                                entry.compressedSize = dataBytes.size.toLong()
                                val crc = CRC32()
                                crc.update(dataBytes)
                                entry.crc = crc.value
                            } else {
                                entry.method = ZipEntry.DEFLATED
                            }

                            zipOut.putNextEntry(entry)
                            zipOut.write(dataBytes)
                            zipOut.closeEntry()
                        }
                    }
                }

                addDirectoryToZip(projectDir)
                zipOut.finish()
            }
        }

        listener?.onLog("I: Built APK: ${outputApk.absolutePath} (${outputApk.length()} bytes)")
    }
}
