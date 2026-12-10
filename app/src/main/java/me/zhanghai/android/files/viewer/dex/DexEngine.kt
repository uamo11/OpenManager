/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.dex

import android.content.Context
import com.android.tools.smali.baksmali.Adaptors.ClassDefinition
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.DexFile
import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.linux.isLinuxPath
import java.io.File
import java.io.FileOutputStream
import java.io.StringWriter

object DexEngine {

    val defaultOpcodes: Opcodes by lazy { me.zhanghai.android.files.filelist.ApktoolEngine.getSafeOpcodes() }

    fun prepareLocalDexFile(context: Context, path: Path): File {
        if (path.isLinuxPath) {
            val file = path.toFile()
            if (file.exists() && file.canRead()) {
                return file
            }
        }

        val cacheDir = File(context.cacheDir, "dex_cache").apply { mkdirs() }
        try {
            val now = System.currentTimeMillis()
            cacheDir.listFiles()?.forEach { f ->
                if (now - f.lastModified() > 24 * 60 * 60 * 1000L) {
                    f.delete()
                }
            }
        } catch (ignored: Exception) {}
        val safeName = path.fileName.toString().replace(Regex("[\\\\/:*?\"<>|\\s]"), "_")
        val localFile = File(cacheDir, "${System.currentTimeMillis()}_$safeName")

        path.newInputStream().use { input ->
            FileOutputStream(localFile).use { output ->
                input.copyTo(output)
            }
        }
        return localFile
    }

    fun parseDexClasses(dexFile: File): Pair<List<DexClassModel>, List<DexStringModel>> {
        val dexBacked: DexBackedDexFile = me.zhanghai.android.files.filelist.ApktoolEngine.loadDexSafely(dexFile)
        val classModels = mutableListOf<DexClassModel>()

        for (classDef in dexBacked.classes) {
            val desc = classDef.type
            val simple = getSimpleClassName(desc)
            val pkg = getPackageName(desc)
            val flags = classDef.accessFlags
            val isInterface = AccessFlags.INTERFACE.isSet(flags)
            val isEnum = AccessFlags.ENUM.isSet(flags)
            val isAbstract = AccessFlags.ABSTRACT.isSet(flags)
            val flagStr = formatAccessFlags(flags)

            classModels.add(
                DexClassModel(
                    descriptor = desc,
                    simpleName = simple,
                    packageName = pkg,
                    superclass = classDef.superclass ?: "",
                    interfaces = classDef.interfaces.toList(),
                    accessFlags = flags,
                    accessFlagsString = flagStr,
                    isInterface = isInterface,
                    isEnum = isEnum,
                    isAbstract = isAbstract,
                    methodCount = classDef.methods.count(),
                    fieldCount = classDef.fields.count(),
                    sourceFile = classDef.sourceFile
                )
            )
        }

        classModels.sortBy { "${it.packageName}.${it.simpleName}".lowercase() }

        val stringModels = mutableListOf<DexStringModel>()
        try {
            val bytes = dexFile.readBytes()
            if (bytes.size >= 112) {
                val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val stringCount = bb.getInt(56)
                val stringIdsOff = bb.getInt(60)
                val limit = stringCount.coerceAtMost(10000)
                for (i in 0 until limit) {
                    val tableEntryOff = stringIdsOff + i * 4
                    if (tableEntryOff < 0 || tableEntryOff + 4 > bytes.size) break
                    val off = bb.getInt(tableEntryOff)
                    if (off in 0 until bytes.size) {
                        var pos = off
                        var ulebCount = 0
                        while (pos < bytes.size && (bytes[pos].toInt() and 0x80) != 0 && ulebCount < 5) {
                            pos++
                            ulebCount++
                        }
                        pos++
                        val sb = StringBuilder()
                        while (pos < bytes.size && bytes[pos].toInt() != 0 && sb.length < 500) {
                            val c = bytes[pos].toInt().toChar()
                            if (c in ' '..'~' || c == '\n' || c == '\t') {
                                sb.append(c)
                            }
                            pos++
                        }
                        if (sb.isNotEmpty()) {
                            stringModels.add(DexStringModel(i, sb.toString()))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        return Pair(classModels, stringModels)
    }

    fun disassembleClass(dexFile: File, classDescriptor: String): String {
        return try {
            val dexBacked: DexBackedDexFile = me.zhanghai.android.files.filelist.ApktoolEngine.loadDexSafely(dexFile)
            val classDef = dexBacked.classes.find { it.type == classDescriptor }
                ?: return "# Error: Class not found: $classDescriptor"

            val options = BaksmaliOptions()
            options.deodex = false
            options.parameterRegisters = true

            val classDefinition = ClassDefinition(options, classDef)
            val sw = StringWriter()
            val writer = BaksmaliWriter(sw)
            classDefinition.writeTo(writer)
            sw.toString()
        } catch (e: Exception) {
            e.printStackTrace()
            "# Error disassembling Smali: ${e.message}\n"
        }
    }

    /** Smali of a class already loaded (no new read of the DEX). */
    fun disassembleClassDef(classDef: ClassDef): String {
        val options = BaksmaliOptions()
        options.deodex = false
        options.parameterRegisters = true
        val sw = StringWriter()
        ClassDefinition(options, classDef).writeTo(BaksmaliWriter(sw))
        return sw.toString()
    }

    /**
     * Assembles each class separately into [workDir] (a broken one is only skipped) and returns
     * the new classes by type. They read from files in [workDir]: keep it until the DEX is written.
     */
    fun assembleClasses(
        smaliByType: Map<String, String>,
        workDir: File,
        checkCancelled: () -> Unit = {}
    ): Map<String, ClassDef> {
        // All at once first (smali uses every core); one by one only if some class does not build.
        runCatching {
            val files = smaliByType.values.mapIndexed { i, smali ->
                File(workDir, "all$i.smali").apply { writeText(smali) }.absolutePath
            }
            checkCancelled()
            val outDex = File(workDir, "all.dex")
            val options = SmaliOptions().apply {
                apiLevel = 28
                outputDexFile = outDex.absolutePath
            }
            if (Smali.assemble(options, files) && outDex.length() > 0L) {
                val built = DexFileFactory.loadDexFile(outDex, defaultOpcodes).classes
                    .filter { it.type in smaliByType }.associateBy { it.type }
                if (built.size == smaliByType.size) return built
            }
        }.onFailure { if (it is java.util.concurrent.CancellationException) throw it }
        val result = HashMap<String, ClassDef>()
        var index = 0
        for ((type, smali) in smaliByType) {
            checkCancelled()
            index++
            val smaliFile = File(workDir, "c$index.smali")
            val outDex = File(workDir, "c$index.dex")
            try {
                smaliFile.writeText(smali)
                val options = SmaliOptions().apply {
                    apiLevel = 28
                    outputDexFile = outDex.absolutePath
                }
                if (!Smali.assemble(options, listOf(smaliFile.absolutePath)) || outDex.length() == 0L) continue
                DexFileFactory.loadDexFile(outDex, defaultOpcodes).classes.firstOrNull()
                    ?.let { result[type] = it }
            } catch (e: Exception) {
                if (e is java.util.concurrent.CancellationException) throw e
                e.printStackTrace()
            } finally {
                smaliFile.delete()
            }
        }
        return result
    }

    /** Writes [original] with [replacements] (by type) in one pass, over [target]. */
    fun writeWithReplacedClasses(original: DexFile, replacements: Map<String, ClassDef>, target: File) {
        val classes = LinkedHashSet<ClassDef>()
        for (cls in original.classes) classes += replacements[cls.type] ?: cls
        val merged = object : DexFile {
            override fun getClasses(): Set<ClassDef> = classes
            override fun getOpcodes(): Opcodes = original.opcodes
        }
        val temp = File(target.parentFile, "${target.name}.tmp")
        DexFileFactory.writeDexFile(temp.absolutePath, merged)
        if (temp.length() == 0L) throw java.io.IOException("Error writing the DEX file")
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
    }

    fun getClassMembers(
        dexFile: File,
        classDescriptor: String
    ): Pair<List<DexMethodModel>, List<DexFieldModel>> {
        val dexBacked: DexBackedDexFile = me.zhanghai.android.files.filelist.ApktoolEngine.loadDexSafely(dexFile)
        val classDef = dexBacked.classes.find { it.type == classDescriptor }
            ?: return Pair(emptyList(), emptyList())

        val methods = mutableListOf<DexMethodModel>()
        for (method in classDef.methods) {
            val isCtor = method.name == "<init>" || method.name == "<clinit>"
            methods.add(
                DexMethodModel(
                    name = method.name,
                    returnType = method.returnType,
                    parameterTypes = method.parameterTypes.map { it.toString() },
                    accessFlagsString = formatAccessFlags(method.accessFlags),
                    isConstructor = isCtor
                )
            )
        }

        val fields = mutableListOf<DexFieldModel>()
        for (field in classDef.fields) {
            fields.add(
                DexFieldModel(
                    name = field.name,
                    type = field.type,
                    accessFlagsString = formatAccessFlags(field.accessFlags),
                    initialValue = field.initialValue?.toString()
                )
            )
        }

        return Pair(methods, fields)
    }

    fun assembleClassSmali(
        context: Context,
        originalDex: File,
        smaliCode: String,
        classDescriptor: String
    ): Pair<Boolean, String> {
        val workDir = File(context.cacheDir, "smali_work_${System.currentTimeMillis()}").apply { mkdirs() }
        val smaliFile = File(workDir, "temp.smali")
        val outDexFile = File(workDir, "compiled.dex")

        return try {
            smaliFile.writeText(smaliCode)

            val options = SmaliOptions().apply {
                apiLevel = 28
                outputDexFile = outDexFile.absolutePath
                verboseErrors = false
            }

            // smali prints its errors ("temp.smali[7,4] mismatched input…") to System.err: they
            // are caught and shown as "7:4 …", so the editor can say what and where.
            val (success, errors) = synchronized(stderrLock) {
                val old = System.err
                val buffer = java.io.ByteArrayOutputStream()
                System.setErr(java.io.PrintStream(buffer, true, "UTF-8"))
                try {
                    Smali.assemble(options, listOf(smaliFile.absolutePath)) to buffer.toString("UTF-8")
                } finally {
                    System.setErr(old)
                }
            }
            if (!success || !outDexFile.exists() || outDexFile.length() == 0L) {
                val problems = parseSmaliErrors(errors)
                return Pair(
                    false,
                    if (problems.isEmpty()) "Smali syntax compilation error" else
                        problems.joinToString("\n") { "${it.line}:${it.column} ${it.message}" }
                )
            }

            // Load new class from outDexFile
            val compiledDex: DexBackedDexFile = DexFileFactory.loadDexFile(outDexFile, defaultOpcodes)
            val newClassDef = compiledDex.classes.firstOrNull()
                ?: return Pair(false, "No class definition found in compiled Smali")

            // Load original dex and replace the target class
            val originalDexBacked: DexBackedDexFile = DexFileFactory.loadDexFile(originalDex, defaultOpcodes)
            val updatedClasses = mutableSetOf<ClassDef>()
            var replaced = false

            for (cls in originalDexBacked.classes) {
                if (cls.type == newClassDef.type || cls.type == classDescriptor) {
                    updatedClasses.add(newClassDef)
                    replaced = true
                } else {
                    updatedClasses.add(cls)
                }
            }

            if (!replaced) {
                updatedClasses.add(newClassDef)
            }

            val mergedDex = object : DexFile {
                override fun getClasses(): Set<ClassDef> = updatedClasses
                override fun getOpcodes(): Opcodes = defaultOpcodes
            }

            val tempTarget = File(originalDex.parentFile, "${originalDex.name}.tmp")
            DexFileFactory.writeDexFile(tempTarget.absolutePath, mergedDex)

            if (tempTarget.exists() && tempTarget.length() > 0) {
                tempTarget.copyTo(originalDex, overwrite = true)
                tempTarget.delete()
                Pair(true, "Class saved and DEX updated successfully")
            } else {
                Pair(false, "Error writing final DEX file")
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Pair(false, "Exception during assembly: ${e.message}")
        } finally {
            workDir.deleteRecursively()
        }
    }

    private val stderrLock = Any()

    data class SmaliProblem(val line: Int, val column: Int, val message: String)

    private val SMALI_ERROR = Regex("""^.*?\[(\d+),(\d+)]\s*(.*)$""")
    private val SHOWN_ERROR = Regex("""^(\d+):(\d+) (.*)$""")

    /** smali's "file[line,col] message" lines; other lines are kept as they are, at line 0. */
    fun parseSmaliErrors(text: String): List<SmaliProblem> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { line ->
            SMALI_ERROR.find(line)?.let { m ->
                SmaliProblem(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3])
            } ?: SmaliProblem(0, 0, line)
        }
        .take(20)
        .toList()

    /** The first line named in a message made by [assembleClassSmali], or 0. */
    fun firstErrorLine(message: String): Int = message.lineSequence()
        .mapNotNull { SHOWN_ERROR.find(it.trim())?.groupValues?.get(1)?.toIntOrNull() }
        .firstOrNull { it > 0 } ?: 0

    private fun getSimpleClassName(descriptor: String): String {
        val clean = descriptor.trimStart('L').trimEnd(';')
        val lastSlash = clean.lastIndexOf('/')
        return if (lastSlash >= 0) clean.substring(lastSlash + 1) else clean
    }

    private fun getPackageName(descriptor: String): String {
        val clean = descriptor.trimStart('L').trimEnd(';')
        val lastSlash = clean.lastIndexOf('/')
        return if (lastSlash >= 0) clean.substring(0, lastSlash).replace('/', '.') else ""
    }

    private fun formatAccessFlags(flags: Int): String {
        val list = mutableListOf<String>()
        for (flag in AccessFlags.values()) {
            if (flag.isSet(flags)) {
                list.add(flag.toString())
            }
        }
        return list.joinToString(" ")
    }
}
