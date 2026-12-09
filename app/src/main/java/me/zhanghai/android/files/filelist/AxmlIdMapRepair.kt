/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.arsc.chunk.xml.ResXmlElement
import com.reandroid.arsc.chunk.xml.ResXmlStartElement
import com.reandroid.arsc.item.IntegerReference
import com.reandroid.arsc.item.ResXmlID
import com.reandroid.arsc.item.ResXmlString

/**
 * Protected APKs (NP Manager and others, a347) ship binary XML whose resource-id map is longer
 * than its string pool, or out of step with it. Android only reads map[i] for string i, but
 * ARSCLib's sort on write then relinks string i to an id still held by another string and stops
 * with "Resource id string item is already linked". This rebuilds the map from what each string
 * means (string i ↔ id i), dropping the ids no string uses.
 */
object AxmlIdMapRepair {

    /** Whether [doc]'s ids and strings are paired one to one by index. */
    fun isConsistent(doc: ResXmlDocument): Boolean {
        val pool = doc.stringPool
        val ids = doc.resXmlIDMap.resXmlIDArray
        if (ids.size() > pool.size()) return false
        for (i in 0 until ids.size()) {
            val id = ids.get(i) as? ResXmlID ?: return false
            if (id.resXmlString !== pool.get(i)) return false
        }
        for (i in ids.size() until pool.size()) {
            if ((pool.get(i) as? ResXmlString)?.resXmlID != null) return false
        }
        return true
    }

    /** Rebuilds the map when it is out of step; returns how many ids were dropped (-1: untouched). */
    fun repair(doc: ResXmlDocument): Int {
        if (isConsistent(doc)) return -1
        val pool = doc.stringPool
        val ids = doc.resXmlIDMap.resXmlIDArray
        val before = ids.size()
        val strings = (0 until pool.size()).map { pool.get(it) as? ResXmlString }
        val values = IntArray(strings.size) { strings[it]?.resourceId ?: 0 }
        strings.forEach { it?.unLinkResourceIdInternal() }
        ids.clear()
        val last = values.indexOfLast { it != 0 }
        for (i in 0..last) {
            val id = ids.createNext() as ResXmlID
            id.set(values[i])
            strings[i]?.linkResourceIdInternal(id)
        }
        return before - (last + 1)
    }

    /** [repair] that never throws: a document it cannot fix is written as before. */
    fun repairQuietly(doc: ResXmlDocument?): Int {
        if (doc == null) return -1
        normalizeAttributeLayoutQuietly(doc)
        return try {
            repair(doc)
        } catch (e: Exception) {
            logQuietly { android.util.Log.w("OMAxml", "id map repair failed", e) }
            -1
        }
    }

    /**
     * Protected manifests (a370, Valknut_077) give some tags a nonstandard attribute layout that
     * Android accepts: padding before the attributes (attributeStart > 20) or longer attribute
     * records (attributeSize > 20). ARSCLib kept those header values but wrote plain 20-byte
     * attributes without the padding, so the saved manifest claimed more bytes than it had:
     * apksig stopped with "Attributes end offset out of bounds: 66, max: 64" and Android would
     * not have installed it. Every tag is set to the standard layout before writing. The fields
     * are package-private in ARSCLib, hence reflection; returns how many tags were changed.
     */
    fun normalizeAttributeLayout(doc: ResXmlDocument): Int {
        val getStart = ResXmlElement::class.java.getDeclaredMethod("getStartElement").apply { isAccessible = true }
        val startField = ResXmlStartElement::class.java.getDeclaredMethod("getAttributeStart").apply { isAccessible = true }
        val unitField = ResXmlStartElement::class.java.getDeclaredMethod("getAttributeUnitSize").apply { isAccessible = true }
        var changed = 0
        val elements = doc.recursiveElements()
        while (elements.hasNext()) {
            val start = getStart.invoke(elements.next()) as? ResXmlStartElement ?: continue
            val attributeStart = startField.invoke(start) as IntegerReference
            val unitSize = unitField.invoke(start) as IntegerReference
            if (attributeStart.get() == STANDARD_ATTRIBUTE_LAYOUT && unitSize.get() == STANDARD_ATTRIBUTE_LAYOUT &&
                start.unknownBytes.isEmpty
            ) {
                continue
            }
            start.unknownBytes.clear()
            attributeStart.set(STANDARD_ATTRIBUTE_LAYOUT)
            unitSize.set(STANDARD_ATTRIBUTE_LAYOUT)
            changed++
        }
        return changed
    }

    fun normalizeAttributeLayoutQuietly(doc: ResXmlDocument): Int = try {
        normalizeAttributeLayout(doc).also {
            if (it > 0) logQuietly { android.util.Log.i("OMAxml", "attribute layout normalized in $it tags") }
        }
    } catch (e: Throwable) {
        logQuietly { android.util.Log.w("OMAxml", "attribute layout normalize failed", e) }
        -1
    }

    /** android.util.Log throws in plain JVM unit tests ("not mocked"): a log must never fail the edit. */
    private inline fun logQuietly(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
        }
    }

    /** attributeStart and attributeSize of a plain binary XML tag. */
    private const val STANDARD_ATTRIBUTE_LAYOUT = 20
}
