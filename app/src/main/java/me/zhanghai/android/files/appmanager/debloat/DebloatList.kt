/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.debloat

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import java.io.InputStreamReader
import java.io.Reader

/**
 * Known bloatware, from Universal Android Debloater Next Generation's list (GPL-3.0, bundled in
 * assets/debloat; refresh it with tools/update-debloat-list.py). Owner request: show in Apps
 * whether an app is bloatware and how safe it is to remove, like App Manager's debloater.
 *
 * The list has ~5,400 packages; only the ones on this phone are kept in memory, read in one
 * streaming pass.
 */
object DebloatList {

    /** How safe removing the app is, from UAD's own levels. */
    enum class Removal {
        /** Safe to remove for most people. */
        RECOMMENDED,
        /** Removes a feature some people use. */
        ADVANCED,
        /** Only if you know what it does: it can break other things. */
        EXPERT,
        /** Can break the system or boot. */
        UNSAFE;

        companion object {
            fun of(value: String): Removal? = when (value) {
                "Recommended" -> RECOMMENDED
                "Advanced" -> ADVANCED
                "Expert" -> EXPERT
                "Unsafe" -> UNSAFE
                else -> null
            }
        }
    }

    data class Entry(
        val packageName: String,
        val removal: Removal,
        /** Where it comes from: Oem, Google, Aosp, Carrier or Misc. */
        val source: String,
        val description: String,
        val dependencies: List<String>,
        val neededBy: List<String>
    )

    const val ASSET = "debloat/uad_lists.json"

    @Volatile
    private var cache: Pair<Set<String>, Map<String, Entry>>? = null

    /** The entries of [packages] (blocking: call it off the main thread), cached per package set. */
    fun forPackages(context: Context, packages: Set<String>): Map<String, Entry> {
        cache?.let { (keys, map) -> if (keys == packages) return map }
        val map = context.assets.open(ASSET).use { input ->
            parse(InputStreamReader(input, Charsets.UTF_8), packages)
        }
        cache = packages to map
        return map
    }

    /** Parses the list, keeping only [wanted] packages (all of them when null). */
    fun parse(reader: Reader, wanted: Set<String>?): Map<String, Entry> {
        val result = HashMap<String, Entry>()
        JsonReader(reader).use { json ->
            json.beginObject()
            while (json.hasNext()) {
                val pkg = json.nextName()
                if (wanted != null && pkg !in wanted) {
                    json.skipValue()
                    continue
                }
                readEntry(json, pkg)?.let { result[pkg] = it }
            }
            json.endObject()
        }
        return result
    }

    private fun readEntry(json: JsonReader, pkg: String): Entry? {
        var removal: Removal? = null
        var source = ""
        var description = ""
        var dependencies = emptyList<String>()
        var neededBy = emptyList<String>()
        json.beginObject()
        while (json.hasNext()) {
            when (json.nextName()) {
                "removal" -> removal = Removal.of(json.nextString())
                "list" -> source = json.nextString()
                "description" -> description = json.nextString()
                "dependencies" -> dependencies = readStrings(json)
                "neededBy" -> neededBy = readStrings(json)
                else -> json.skipValue()
            }
        }
        json.endObject()
        return removal?.let { Entry(pkg, it, source, description, dependencies, neededBy) }
    }

    private fun readStrings(json: JsonReader): List<String> {
        if (json.peek() != JsonToken.BEGIN_ARRAY) {
            json.skipValue()
            return emptyList()
        }
        val list = ArrayList<String>()
        json.beginArray()
        while (json.hasNext()) {
            if (json.peek() == JsonToken.STRING) list += json.nextString() else json.skipValue()
        }
        json.endArray()
        return list
    }

    /** Shell command removing [packageName] for the current user only (its APK stays: it can come back). */
    fun uninstallCommand(escaped: String): String = "pm uninstall -k --user 0 $escaped"

    /** Shell command bringing back an app removed with [uninstallCommand]. */
    fun restoreCommand(escaped: String): String = "cmd package install-existing --user 0 $escaped"
}
