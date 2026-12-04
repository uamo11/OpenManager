/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** DEX compare on real DEX files assembled from smali: only real code changes count. */
class DexCompareEngineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun cls(name: String, body: String) = """
        .class public L$name;
        .super Ljava/lang/Object;
        .source "$name.java"

        .method public static run(I)I
            .registers 2
        $body
        .end method
    """.trimIndent()

    private fun dex(fileName: String, vararg classes: String): File {
        val dir = tmp.newFolder()
        val files = classes.mapIndexed { i, text -> File(dir, "c$i.smali").apply { writeText(text) }.absolutePath }
        val out = File(dir, fileName)
        val options = SmaliOptions().apply {
            apiLevel = 28
            outputDexFile = out.absolutePath
        }
        assertTrue(Smali.assemble(options, files))
        return out
    }

    private val sameCode = """
            .line 10
            if-eqz p0, :zero
            add-int/lit8 v0, p0, 0x1
            return v0
            :zero
            const/4 v0, 0x0
            return v0
    """

    /** Same instructions, other line numbers and a nop-free reorder of nothing: a rebuild. */
    private val sameCodeOtherLines = sameCode.replace(".line 10", ".line 42")

    private val otherCode = sameCode.replace("0x1", "0x2")

    @Test
    fun addedRemovedChangedAndIgnoredLineNumbers() {
        val a = dex(
            "a.dex",
            cls("Keep", sameCode),
            cls("Lines", sameCode),
            cls("Edit", sameCode),
            cls("Gone", sameCode)
        )
        val b = dex(
            "b.dex",
            cls("Keep", sameCode),
            cls("Lines", sameCodeOtherLines),
            cls("Edit", otherCode),
            cls("New", sameCode)
        )
        val classesA = DexCompareEngine.load(a)
        val classesB = DexCompareEngine.load(b)

        val ignoring = DexCompareEngine.compare(classesA, classesB, ignoreDebugInfo = true)
        assertEquals(
            listOf("LEdit;" to DexCompareEngine.Change.CHANGED, "LGone;" to DexCompareEngine.Change.REMOVED,
                "LNew;" to DexCompareEngine.Change.ADDED),
            ignoring.changes.map { it.type to it.change }
        )
        assertEquals(4, ignoring.classesA)

        // With the debug info the moved line number is a change too.
        val strict = DexCompareEngine.compare(classesA, classesB, ignoreDebugInfo = false)
        assertTrue(strict.changes.any { it.type == "LLines;" && it.change == DexCompareEngine.Change.CHANGED })

        val diff = DexCompareEngine.classDiff(classesA["LEdit;"], classesB["LEdit;"], true) as FileCompareEngine.Result.Text
        assertEquals(1, diff.removed)
        assertEquals(1, diff.added)
        assertTrue(diff.rows.any { it.kind == FileCompareEngine.Kind.ADDED && "0x2" in it.text })
    }

    @Test
    fun everyDexOfAnApk() {
        val one = dex("classes.dex", cls("First", sameCode))
        val two = dex("classes2.dex", cls("Second", sameCode), cls("First", otherCode))
        val apk = File(tmp.root, "app.apk")
        ZipOutputStream(apk.outputStream()).use { zip ->
            for (f in listOf(two, one)) {
                zip.putNextEntry(ZipEntry(f.name))
                zip.write(f.readBytes())
                zip.closeEntry()
            }
        }
        val classes = DexCompareEngine.load(apk)
        assertEquals(setOf("LFirst;", "LSecond;"), classes.keys)
        // classes.dex wins for a class defined twice, as on Android.
        val first = DexCompareEngine.smali(classes.getValue("LFirst;"), true)
        assertTrue(first, "0x1" in first)
        assertEquals("com.example.Foo", DexCompareEngine.displayName("Lcom/example/Foo;"))
    }
}
