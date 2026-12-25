/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.classfile

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** "DEX to JAR": every class of one or more DEX files, translated by dex2jar. */
object DexToJar {
    /**
     * Writes the JAR and returns how many methods and classes could not be translated.
     * [onProgress] gets each class before it is, and throwing from it stops the conversion.
     */
    @Throws(IOException::class)
    fun convert(
        dexFiles: List<File>,
        output: OutputStream,
        onProgress: (done: Int, total: Int, name: String) -> Unit
    ): Int {
        val classes = JavaToolsPlugin.tools().openDex(dexFiles)
        val names = classes.names()
        var failedClasses = 0
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/MANIFEST.MF"))
            zip.write("Manifest-Version: 1.0\r\nCreated-By: OpenManager\r\n\r\n".toByteArray())
            zip.closeEntry()
            for ((done, name) in names.withIndex()) {
                onProgress(done, names.size, name)
                // No entry that could be written outside the folder the JAR is extracted to.
                val bytes = if (name.split('/').any { it.isEmpty() || it == ".." }) null else classes.translate(name)
                if (bytes == null) {
                    failedClasses++
                    continue
                }
                zip.putNextEntry(ZipEntry("$name.class"))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return classes.failedMethods() + failedClasses
    }
}
