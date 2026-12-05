/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import com.android.tools.smali.baksmali.Adaptors.ClassDefinition
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.ClassDef
import java.io.File
import java.io.StringWriter
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Compares two DEX files, or every DEX of two APKs, class by class on their smali: which classes
 * were added, removed or changed, and the line diff of one class on demand.
 *
 * By default the debug info (`.line`, `.local`, `.param` names, `.source`) is left out and labels
 * are numbered in order instead of by code offset: a rebuild that only moves line numbers or
 * shifts code does not show up as a change, a different instruction always does. Registers are
 * never renamed (p0 and p1 are different code).
 */
object DexCompareEngine {

    enum class Change { ADDED, REMOVED, CHANGED }

    data class ClassChange(val type: String, val change: Change)

    data class Result(val changes: List<ClassChange>, val classesA: Int, val classesB: Int) {
        val added get() = changes.count { it.change == Change.ADDED }
        val removed get() = changes.count { it.change == Change.REMOVED }
        val changed get() = changes.count { it.change == Change.CHANGED }
    }

    fun isDexCompareName(name: String): Boolean =
        name.endsWith(".dex", true) || name.endsWith(".apk", true)

    /** Every class of a DEX, or of all the DEX files in an APK (the first definition wins, as on Android). */
    fun load(file: File): Map<String, ClassDef> {
        val classes = LinkedHashMap<String, ClassDef>()
        if (file.name.endsWith(".dex", true)) {
            for (c in ApktoolEngine.loadDexSafely(file).classes) if (c.type !in classes) classes[c.type] = c
            return classes
        }
        val container = DexFileFactory.loadDexContainer(file, Opcodes.getDefault())
        val names = container.dexEntryNames.sortedWith(compareBy<String>({ dexIndex(it) }, { it }))
        for (name in names) {
            val dex = container.getEntry(name)?.dexFile ?: continue
            for (c in dex.classes) if (c.type !in classes) classes[c.type] = c
        }
        return classes
    }

    /** classes.dex first, then classes2.dex, classes3.dex... as the runtime loads them. */
    private fun dexIndex(name: String): Int {
        val base = name.substringAfterLast('/')
        if (base == "classes.dex") return 1
        return Regex("""classes(\d+)\.dex""").matchEntire(base)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE
    }

    fun smali(classDef: ClassDef, ignoreDebugInfo: Boolean): String {
        val options = BaksmaliOptions().apply {
            deodex = false
            parameterRegisters = true
            accessorComments = false
            implicitReferences = false
            if (ignoreDebugInfo) {
                debugInfo = false
                sequentialLabels = true
            }
        }
        val sw = StringWriter()
        ClassDefinition(options, classDef).writeTo(BaksmaliWriter(sw))
        val text = sw.toString()
        return if (ignoreDebugInfo) text.lineSequence().filterNot { it.startsWith(".source ") }.joinToString("\n") else text
    }

    /**
     * Classes only in [b] are added, only in [a] removed; classes in both whose smali differs are
     * changed. The smali is compared on a few threads; [progress] gets (done, total) for them.
     */
    fun compare(
        a: Map<String, ClassDef>,
        b: Map<String, ClassDef>,
        ignoreDebugInfo: Boolean,
        isCancelled: () -> Boolean = { false },
        progress: (Int, Int) -> Unit = { _, _ -> }
    ): Result {
        val changes = ArrayList<ClassChange>()
        for (type in a.keys) if (type !in b) changes += ClassChange(type, Change.REMOVED)
        for (type in b.keys) if (type !in a) changes += ClassChange(type, Change.ADDED)
        val common = a.keys.filter { it in b }
        val done = AtomicInteger()
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val chunks = common.chunked(maxOf(1, common.size / (threads * 8) + 1))
            val futures = chunks.map { chunk ->
                pool.submit(Callable {
                    val changed = ArrayList<String>()
                    for (type in chunk) {
                        if (isCancelled()) break
                        val same = try {
                            smali(a.getValue(type), ignoreDebugInfo) == smali(b.getValue(type), ignoreDebugInfo)
                        } catch (_: Throwable) {
                            false
                        }
                        if (!same) changed += type
                        val n = done.incrementAndGet()
                        if (n % 200 == 0) progress(n, common.size)
                    }
                    changed
                })
            }
            for (f in futures) for (type in f.get()) changes += ClassChange(type, Change.CHANGED)
        } finally {
            pool.shutdownNow()
        }
        progress(common.size, common.size)
        changes.sortBy { it.type }
        return Result(changes, a.size, b.size)
    }

    /**
     * Line diff of one class, the whole class like MT Manager (all lines added or removed for a
     * class only on one side).
     */
    fun classDiff(a: ClassDef?, b: ClassDef?, ignoreDebugInfo: Boolean): FileCompareEngine.Result {
        val textA = a?.let { smali(it, ignoreDebugInfo) } ?: ""
        val textB = b?.let { smali(it, ignoreDebugInfo) } ?: ""
        return FileCompareEngine.compareText(textA.toByteArray(), textB.toByteArray(), FileCompareEngine.WHOLE_FILE)
    }

    /** "Lcom/example/Foo;" -> "com.example.Foo" */
    fun displayName(type: String): String =
        if (type.startsWith("L") && type.endsWith(";")) type.substring(1, type.length - 1).replace('/', '.') else type
}
