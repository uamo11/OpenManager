/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.classfile

import org.benf.cfr.reader.api.CfrDriver
import org.benf.cfr.reader.api.ClassFileSource
import org.benf.cfr.reader.api.OutputSinkFactory
import org.benf.cfr.reader.api.OutputSinkFactory.Sink
import org.benf.cfr.reader.api.OutputSinkFactory.SinkClass
import org.benf.cfr.reader.api.OutputSinkFactory.SinkType
import org.benf.cfr.reader.api.SinkReturns
import org.benf.cfr.reader.bytecode.analysis.parse.utils.Pair
import java.io.IOException

/** Java source of a class file (the CFR decompiler, which only needs Java 6 and runs on Android). */
object JavaSource {
    private val OPTIONS = mapOf(
        "showversion" to "false",
        "silent" to "true",
        // Text in any language as it is, not as \uXXXX.
        "hideutf" to "false",
        // "Could not load the following classes: java.lang.…": Android's classes are never at hand.
        "comments" to "false",
        "clobber" to "true",
        "removebadgenerics" to "true"
    )

    /**
     * [name] is the internal name (`com/foo/Bar`); [classFile] gives the bytes of a class or null.
     * The inner classes are asked for too, and shown inside.
     */
    @Throws(IOException::class)
    fun decompile(name: String, classFile: (String) -> ByteArray?): String {
        var source: String? = null
        var problem: String? = null
        val output = object : OutputSinkFactory {
            override fun getSupportedSinks(type: SinkType, available: Collection<SinkClass>): List<SinkClass> =
                if (type == SinkType.JAVA) listOf(SinkClass.DECOMPILED) else listOf(SinkClass.STRING)

            override fun <T> getSink(type: SinkType, sinkClass: SinkClass): Sink<T> = Sink { value ->
                when {
                    type == SinkType.JAVA && value is SinkReturns.Decompiled -> if (source == null) source = value.java
                    type == SinkType.EXCEPTION -> if (problem == null) problem = value.toString()
                }
            }
        }
        val input = object : ClassFileSource {
            override fun informAnalysisRelativePathDetail(usePath: String?, classFilePath: String?) {}
            override fun addJar(path: String): Collection<String> = emptyList()
            override fun getPossiblyRenamedPath(path: String): String = path
            override fun getClassFileContent(path: String): Pair<ByteArray, String> {
                val bytes = classFile(path.removeSuffix(".class")) ?: throw IOException("$path is not here")
                return Pair(bytes, path)
            }
        }
        CfrDriver.Builder().withClassFileSource(input).withOutputSink(output).withOptions(OPTIONS).build()
            .analyse(listOf("$name.class"))
        return source?.trim()?.plus("\n") ?: throw IOException(problem?.lineSequence()?.first() ?: "no Java came out")
    }
}
