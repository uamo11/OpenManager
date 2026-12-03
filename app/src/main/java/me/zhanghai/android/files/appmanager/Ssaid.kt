/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import me.zhanghai.android.files.file.AbxXml
import me.zhanghai.android.files.util.escapeShellArg
import java.io.IOException

/**
 * Each app's ANDROID_ID (SSAID) from SettingsProvider's settings_ssaid.xml: ABX since Android 12,
 * plain XML before. Read only. The "userkey" entry (the secret every ID derives from) is skipped
 * and never shown.
 */
object Ssaid {

    data class Entry(val uid: String, val packageName: String, val value: String)

    fun path(userId: Int): String = "/data/system/users/$userId/settings_ssaid.xml"

    /** The file as base64 through root or Shizuku: the shell output is text, the file binary. */
    fun readCommand(userId: Int): String = "base64 ${path(userId).escapeShellArg()} | tr -d '\\n'"

    @Throws(IOException::class)
    fun parse(bytes: ByteArray): List<Entry> {
        val settings: List<Map<String, String>> = if (AbxXml.isAbx(bytes)) {
            AbxXml.parse(bytes).root?.elements("setting").orEmpty().map { element ->
                element.attributes.associate { it.name to it.text }
            }
        } else {
            parsePlainXml(String(bytes, Charsets.UTF_8))
        }
        return settings.mapNotNull { attrs ->
            val name = attrs["name"] ?: return@mapNotNull null
            if (name == "userkey") return@mapNotNull null
            val pkg = attrs["package"] ?: return@mapNotNull null
            val value = attrs["value"] ?: return@mapNotNull null
            Entry(name, pkg, value)
        }.sortedBy { it.packageName }
    }

    /** Older files are text: only <setting .../> lines with plain quoted attributes. */
    private fun parsePlainXml(xml: String): List<Map<String, String>> {
        if (!xml.contains("<settings")) throw IOException("Not a settings file")
        return Regex("<setting\\s([^>]*?)/?>").findAll(xml).map { tag ->
            Regex("([\\w:-]+)=\"([^\"]*)\"").findAll(tag.groupValues[1]).associate {
                it.groupValues[1] to it.groupValues[2]
                    .replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
            }
        }.toList()
    }

    /** With root or Shizuku; null without them or when the file cannot be read. */
    fun read(userId: Int = 0): List<Entry>? {
        val result = PrivilegedCommand.run(readCommand(userId))
        if (!result.isSuccess) return null
        return runCatching {
            parse(java.util.Base64.getDecoder().decode(result.output.trim()))
        }.getOrNull()
    }
}
