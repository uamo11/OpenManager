/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import com.reandroid.arsc.chunk.xml.ResXmlDocument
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
    fun repairQuietly(doc: ResXmlDocument?): Int = try {
        if (doc == null) -1 else repair(doc)
    } catch (e: Exception) {
        android.util.Log.w("OMAxml", "id map repair failed", e)
        -1
    }
}
