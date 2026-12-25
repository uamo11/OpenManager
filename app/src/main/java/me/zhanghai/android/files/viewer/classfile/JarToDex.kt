/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.classfile

import android.os.Build
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** JAR to DEX with D8, the compiler Android itself is built with. */
object JarToDex {
    /** D8 works with `java.nio.file`, which Android has since 8.0. */
    val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    /**
     * Writes `classes.dex`, `classes2.dex`… of [jar] in the empty folder [folder] and returns them
     * in order.
     */
    @Throws(IOException::class)
    fun convert(jar: File, folder: File): List<File> {
        if (countClasses(jar) == 0) throw IOException("${jar.name}: no .class files")
        JavaToolsPlugin.tools().jarToDex(jar, folder)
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
