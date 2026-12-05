/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import androidx.preference.PreferenceManager
import java.util.Locale

/**
 * The tool of "Open with…" a file type opens with by default, chosen with a long press on the tool
 * (user request, as MT Manager). Kept per extension: "log" -> "hex_editor".
 */
object OpenWithDefaults {

    private const val PREFIX = "om_open_with_default_"

    /** The lower-case extension of [fileName], or null when it has none to key a default on. */
    fun extensionOf(fileName: String): String? {
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot == fileName.length - 1) return null
        val ext = fileName.substring(dot + 1).lowercase(Locale.ROOT)
        return ext.takeIf { it.length <= 16 && it.none { c -> c == '/' || c.isWhitespace() } }
    }

    fun key(ext: String): String = PREFIX + ext

    fun get(context: Context, fileName: String): String? {
        val ext = extensionOf(fileName) ?: return null
        return PreferenceManager.getDefaultSharedPreferences(context).getString(key(ext), null)
    }

    fun set(context: Context, fileName: String, toolId: String) {
        val ext = extensionOf(fileName) ?: return
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString(key(ext), toolId).apply()
    }

    fun clear(context: Context, fileName: String) {
        val ext = extensionOf(fileName) ?: return
        PreferenceManager.getDefaultSharedPreferences(context).edit().remove(key(ext)).apply()
    }
}
