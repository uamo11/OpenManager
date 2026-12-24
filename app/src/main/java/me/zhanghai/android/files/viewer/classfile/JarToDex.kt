/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.classfile

import android.os.Build
import com.android.tools.r8.D8
import com.android.tools.r8.D8Command
import com.android.tools.r8.Diagnostic
import com.android.tools.r8.DiagnosticsHandler
import com.android.tools.r8.origin.Origin
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** JAR to DEX with D8, the compiler Android itself is built with. */
object JarToDex {
    /** D8 works with `java.nio.file`, which Android has since 8.0. */
    val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    /** The DEX runs on Android 5 and later: what Java 8 and newer added is translated for them. */
    private const val MIN_API = "21"

    /**
     * Writes `classes.dex`, `classes2.dex`… of [jar] in the empty folder [folder] and returns them
     * in order.
     */
    @Throws(IOException::class)
    fun convert(jar: File, folder: File): List<File> {
        if (countClasses(jar) == 0) throw IOException("${jar.name}: no .class files")
        val errors = ArrayList<String>()
        val handler = object : DiagnosticsHandler {
            override fun error(error: Diagnostic) {
                if (errors.size < 5) errors += "${error.origin}: ${error.diagnosticMessage}"
            }

            // "Type `java.lang.…` was not found": Android's classes are never at hand.
            override fun warning(warning: Diagnostic) {}
            override fun info(info: Diagnostic) {}
        }
        try {
            val arguments = arrayOf(
                "--release", "--min-api", MIN_API, "--output", folder.absolutePath, jar.absolutePath
            )
            D8.run(D8Command.parse(arguments, Origin.unknown(), handler).build())
        } catch (e: Exception) {
            throw IOException(errors.joinToString("\n").ifEmpty { e.message ?: e.javaClass.simpleName }, e)
        } catch (e: OutOfMemoryError) {
            throw IOException("${jar.name}: not enough memory", e)
        }
        return generateSequence(1) { it + 1 }
            .map { File(folder, if (it == 1) "classes.dex" else "classes$it.dex") }
            .takeWhile { it.isFile }
            .toList()
            .ifEmpty { throw IOException("${jar.name}: no classes") }
    }

    private fun countClasses(jar: File): Int = ZipFile(jar).use { zip ->
        zip.entries().asSequence().count {
            it.name.endsWith(".class", ignoreCase = true) && !it.name.startsWith("META-INF/")
        }
    }
}
