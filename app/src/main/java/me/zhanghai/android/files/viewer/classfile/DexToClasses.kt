/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.classfile

import com.googlecode.d2j.DexConstants
import com.googlecode.d2j.Method
import com.googlecode.d2j.dex.BaseDexExceptionHandler
import com.googlecode.d2j.dex.ClassVisitorFactory
import com.googlecode.d2j.dex.ExDex2Asm
import com.googlecode.d2j.dex.LambadaNameSafeClassAdapter
import com.googlecode.d2j.node.DexClassNode
import com.googlecode.d2j.node.DexFileNode
import com.googlecode.d2j.node.DexMethodNode
import com.googlecode.d2j.reader.DexFileReader
import com.googlecode.d2j.visitors.DexClassVisitor
import com.googlecode.d2j.visitors.DexFieldVisitor
import com.googlecode.d2j.visitors.DexMethodVisitor
import com.googlecode.dex2jar.ir.IrMethod
import com.googlecode.d2j.converter.IR2JConverter
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor

/**
 * The classes of one or more DEX files as Java `.class` files (dex2jar's translator): the whole of
 * them for "DEX to JAR", or one at a time for the Java view.
 *
 * dex2jar's own front end keeps every class with its code in memory and writes through a ZIP file
 * system Android does not have. Here a class is read, translated and forgotten, and the DEX files
 * are mapped instead of loaded, so the size of the DEX does not matter.
 */
class DexToClasses(dexFiles: List<File>) {
    private class Source(val reader: DexFileReader, val index: Int)

    /** Internal name (`com/foo/Bar`) to where it is. The first DEX wins, as in Android. */
    private val sources = LinkedHashMap<String, Source>()
    private val supers = HashMap<String, String>()
    private val interfaces = HashSet<String>()
    private val outline = DexFileNode()
    private val translator = Translator()

    /** Methods with code that could not be translated: they throw instead (dex2jar's way). */
    var failedMethods = 0
        private set

    /** Classes that could not be written at all. */
    var failedClasses = 0
        private set

    init {
        var problem: Exception? = null
        for (file in dexFiles) {
            // A protected APK may carry a DEX that is not one: the others are still read.
            try {
                addClasses(file)
            } catch (e: Exception) {
                if (problem == null) problem = e
            }
        }
        if (sources.isEmpty()) problem?.let { throw IOException("${dexFiles.first().name}: ${it.message}", it) }
    }

    private fun addClasses(file: File) {
        val buffer = RandomAccessFile(file, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }
        val reader = DexFileReader(buffer)
        for (index in 0 until reader.classSize) {
            val before = outline.clzs.size
            // The hierarchy and the inner classes only: no fields, methods or code.
            reader.accept(OutlineVisitor(outline), index, READ or DexFileReader.SKIP_CODE)
            if (outline.clzs.size == before) continue
            val node = outline.clzs[before]
            val name = internalName(node.className)
            if (name in sources) {
                outline.clzs.removeAt(before)
                continue
            }
            sources[name] = Source(reader, index)
            node.superClass?.let { supers[name] = internalName(it) }
            if (node.access and DexConstants.ACC_INTERFACE != 0) interfaces += name
        }
    }

    private val innerClasses = translator.innerClasses(outline)

    val classNames: Collection<String> get() = sources.keys

    /** The class file of [name] (`com/foo/Bar`), or null when no DEX has it. */
    @Synchronized
    fun translate(name: String): ByteArray? {
        val source = sources[name] ?: return null
        return write(source, true) ?: write(source, false)
    }

    /**
     * Writes a JAR with every class; [onProgress] gets each class before it is translated, and
     * throwing from it stops the conversion.
     */
    fun writeJar(output: OutputStream, onProgress: (done: Int, total: Int, name: String) -> Unit) {
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/MANIFEST.MF"))
            zip.write("Manifest-Version: 1.0\r\nCreated-By: OpenManager\r\n\r\n".toByteArray())
            zip.closeEntry()
            var done = 0
            for (name in classNames) {
                onProgress(done++, sources.size, name)
                // No entry that could be written outside the folder the JAR is extracted to.
                val bytes = if (name.split('/').any { it.isEmpty() || it == ".." }) null else translate(name)
                if (bytes == null) {
                    failedClasses++
                    continue
                }
                zip.putNextEntry(ZipEntry("$name.class"))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    /** With stack frames, which Java 8 and later ask for; without them when they cannot be computed. */
    private fun write(source: Source, frames: Boolean): ByteArray? {
        val file = DexFileNode()
        file.dexVersion = source.reader.dexVersion
        source.reader.accept(file, source.index, READ)
        val node = file.clzs.firstOrNull() ?: return null
        val writer = if (frames) FrameWriter() else ClassWriter(ClassWriter.COMPUTE_MAXS)
        val failedBefore = failedMethods
        return try {
            translator.convertClass(
                file.dexVersion, node, ClassVisitorFactory { LambadaNameSafeClassAdapter(writer, true) }, innerClasses
            )
            writer.toByteArray()
        } catch (_: Exception) {
            failedMethods = failedBefore
            null
        }
    }

    private inner class FrameWriter : ClassWriter(COMPUTE_FRAMES) {
        // ASM's own looks for both classes in this app, where the classes of the DEX are not.
        override fun getCommonSuperClass(type1: String, type2: String): String {
            if (type1 == type2) return type1
            if (type1 in interfaces || type2 in interfaces) return OBJECT
            val parents = HashSet<String>()
            var type: String? = type1
            while (type != null && parents.add(type)) type = superOf(type)
            type = type2
            var steps = 0
            while (type != null && steps++ < 1000) {
                if (type in parents) return type
                type = superOf(type)
            }
            return OBJECT
        }
    }

    private fun superOf(name: String): String? {
        supers[name]?.let { return it }
        if (name in sources) return null
        // Android's own classes.
        return supers.getOrPut(name) {
            runCatching {
                Class.forName(name.replace('/', '.'), false, ClassLoader.getSystemClassLoader()).superclass?.name
            }.getOrNull()?.replace('.', '/') ?: if (name == OBJECT) return null else OBJECT
        }
    }

    private inner class Translator : ExDex2Asm(object : BaseDexExceptionHandler() {
        override fun handleFileException(e: Exception) {}

        override fun handleMethodTranslateException(method: Method, node: DexMethodNode, mv: MethodVisitor, e: Exception) {
            failedMethods++
            super.handleMethodTranslateException(method, node, mv, e)
        }
    }) {
        fun innerClasses(outline: DexFileNode): Map<String, Clz> = collectClzInfo(outline)

        // The same steps, in the same order, as Dex2jar.doTranslate().
        override fun optimize(method: IrMethod) {
            T_CLEAN_LABEL.transform(method)
            T_DEAD_CODE.transform(method)
            T_REMOVE_LOCAL.transform(method)
            T_REMOVE_CONST.transform(method)
            T_ZERO.transform(method)
            if (T_NPE.transformReportChanged(method)) {
                T_DEAD_CODE.transform(method)
                T_REMOVE_LOCAL.transform(method)
                T_REMOVE_CONST.transform(method)
            }
            T_NEW.transform(method)
            T_FILL_ARRAY.transform(method)
            T_AGG.transform(method)
            T_MULTI_ARRAY.transform(method)
            T_VOID_INVOKE.transform(method)
            T_DEAD_CODE.transform(method)
            T_REMOVE_LOCAL.transform(method)
            T_REMOVE_CONST.transform(method)
            T_TYPE.transform(method)
            T_UNSSA.transform(method)
            T_IR_2_J_REG_ASSIGN.transform(method)
            T_TRIM_EX.transform(method)
        }

        override fun ir2j(method: IrMethod, mv: MethodVisitor, clzCtx: ClzCtx) {
            IR2JConverter().optimizeSynchronized(true).clzCtx(clzCtx).ir(method).asm(mv).convert()
        }
    }

    private class OutlineVisitor(private val file: DexFileNode) : com.googlecode.d2j.visitors.DexFileVisitor() {
        override fun visit(access: Int, name: String, superName: String?, interfaces: Array<String>?): DexClassVisitor =
            object : DexClassNode(access, name, superName, interfaces) {
                override fun visitField(access: Int, field: com.googlecode.d2j.Field, value: Any?): DexFieldVisitor? = null
                override fun visitMethod(access: Int, method: Method): DexMethodVisitor? = null
            }.also { file.clzs.add(it) }
    }

    companion object {
        private const val OBJECT = "java/lang/Object"
        private const val READ = DexFileReader.IGNORE_READ_EXCEPTION

        /** `Lcom/foo/Bar;`, `com.foo.Bar` or `com/foo/Bar` as `com/foo/Bar`. */
        fun internalName(name: String): String =
            if (name.startsWith("L") && name.endsWith(";")) name.substring(1, name.length - 1) else name.replace('.', '/')
    }
}
