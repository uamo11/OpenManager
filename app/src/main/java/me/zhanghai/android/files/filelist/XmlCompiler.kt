/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import com.reandroid.apk.AndroidFrameworks
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.xml.XMLFactory
import java.io.File
import java.io.IOException

/**
 * Compiles an edited text XML of a decompiled project (AndroidManifest.xml, the XML files in res) into
 * Android's binary XML with ARSCLib (Apache-2.0, bundled in libs/APKEditor). Without it an edited manifest went into the APK
 * as plain text and Android refused to install it (a237/a243).
 *
 * References resolve against the project's own resources.arsc (@string/app_name, @mipmap/…) and
 * Android's framework table (android:* attributes, @android:style/…).
 */
object XmlCompiler {
    @Volatile
    private var framework: TableBlock? = null

    private fun framework(): TableBlock =
        framework ?: synchronized(this) {
            framework ?: AndroidFrameworks.getLatest().tableBlock.also { framework = it }
        }

    /** True for a file that goes into an APK as binary XML. */
    fun isCompiledXmlPath(relPath: String): Boolean =
        relPath == "AndroidManifest.xml" || (relPath.startsWith("res/") && relPath.endsWith(".xml") &&
            !relPath.startsWith("res/raw/") && !relPath.startsWith("res/raw-"))

    /** Text XML (not already binary): starts with '<' after an optional BOM and blanks. */
    fun isTextXml(bytes: ByteArray): Boolean {
        var i = 0
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) i = 3
        while (i < bytes.size && (bytes[i] == ' '.code.toByte() || bytes[i] == '\n'.code.toByte() ||
                bytes[i] == '\r'.code.toByte() || bytes[i] == '\t'.code.toByte())
        ) i++
        return i < bytes.size && bytes[i] == '<'.code.toByte()
    }

    /** The project's resource table with the framework attached, for [compile]. */
    @Throws(IOException::class)
    fun loadTable(projectDir: File): TableBlock {
        val arsc = File(projectDir, TableBlock.FILE_NAME)
        return tableOf(if (arsc.isFile) TableBlock.load(arsc) else TableBlock.createEmpty())
    }

    /** A resource table read from an APK's resources.arsc bytes (or none), for [compile]. */
    @Throws(IOException::class)
    fun loadTable(arscBytes: ByteArray?): TableBlock =
        tableOf(
            if (arscBytes != null) {
                TableBlock.load(ResChunkSanitizer.sanitize(arscBytes).inputStream())
            } else {
                TableBlock.createEmpty()
            }
        )

    private fun tableOf(table: TableBlock): TableBlock {
        // No resources (or a resources.arsc without a package, as aapt2 makes for an app with
        // none): framework references still work, an @string/… of the app cannot.
        if (table.pickOne() == null) table.newPackage(0x7f, "app")
        return table.apply { addFramework(framework()) }
    }

    @Throws(IOException::class)
    fun compile(text: String, table: TableBlock): ByteArray {
        val pkg = table.pickOne() ?: throw IOException("resources.arsc has no package")
        val doc = ResXmlDocument()
        doc.setPackageBlock(pkg)
        try {
            doc.parse(XMLFactory.newPullParser(text))
        } catch (e: org.xmlpull.v1.XmlPullParserException) {
            throw IOException(e.message, e)
        }
        return doc.bytes
    }

    /** Binary XML back to text, with the same table (for checks and tests). */
    @Throws(IOException::class)
    fun decompile(bytes: ByteArray, table: TableBlock): String {
        val doc = ResXmlDocument()
        doc.readBytes(ResChunkSanitizer.sanitize(bytes).inputStream())
        table.pickOne()?.let { doc.setPackageBlock(it) }
        return doc.serializeToXml()
    }
}
