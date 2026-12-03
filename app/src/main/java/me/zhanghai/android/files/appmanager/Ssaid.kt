/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import me.zhanghai.android.files.file.AbxXml
import me.zhanghai.android.files.util.escapeShellArg
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Each app's ANDROID_ID (SSAID) from SettingsProvider's settings_ssaid.xml: ABX since Android 12,
 * plain XML before. The "userkey" entry (the secret every ID derives from) is skipped, never shown
 * and never changed.
 *
 * Changing one app's ID ([withValue] + [writeCommand]) only touches that app's value and
 * defaultValue; every other byte of the file stays as it was. SettingsProvider keeps the file in
 * memory and writes it back on its own, so the change only holds after a restart right away.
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

    /** A new ID as SettingsProvider makes them: 8 random bytes in 16 lower-case hex digits. */
    fun newValue(random: SecureRandom = SecureRandom()): String =
        ByteArray(8).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    fun isValidValue(value: String): Boolean = value.matches(Regex("[0-9a-f]{16}"))

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /**
     * The file with [uid]'s value and defaultValue set to [newValue], everything else unchanged.
     * Refuses (IOException) when the file would not be written back exactly as read, when the app
     * has no entry, or when anything other than that entry would change.
     */
    @Throws(IOException::class)
    fun withValue(original: ByteArray, uid: String, newValue: String): ByteArray {
        if (!isValidValue(newValue)) throw IOException("Not a 16-digit lower-case hex ID: $newValue")
        if (uid == "userkey") throw IOException("The userkey is never changed")
        val before = parse(original)
        if (before.none { it.uid == uid }) throw IOException("No ANDROID_ID for uid $uid in the file")
        val result = if (AbxXml.isAbx(original)) withValueAbx(original, uid, newValue) else withValuePlain(original, uid, newValue)
        // Check what changed by reading the result back.
        val after = parse(result)
        val expected = before.map { if (it.uid == uid) it.copy(value = newValue) else it }
        if (after != expected) throw IOException("Other entries would change")
        if (userKeyOf(result) != userKeyOf(original)) throw IOException("The userkey would change")
        return result
    }

    private fun withValueAbx(original: ByteArray, uid: String, newValue: String): ByteArray {
        val document = AbxXml.parse(original)
        if (!AbxXml.write(document).contentEquals(original)) {
            throw IOException("This file is not written back byte for byte: left unchanged")
        }
        val setting = document.root?.elements("setting")?.singleOrNull { it.attribute("name")?.text == uid }
            ?: throw IOException("No single entry for uid $uid")
        for ((i, attribute) in setting.attributes.withIndex()) {
            if (attribute.name != "value" && attribute.name != "defaultValue") continue
            if (attribute.type != AbxXml.TYPE_STRING && attribute.type != AbxXml.TYPE_STRING_INTERNED) {
                throw IOException("Unexpected type for ${attribute.name}")
            }
            setting.attributes[i] = AbxXml.Attribute(attribute.name, attribute.type, newValue)
        }
        if (setting.attribute("value") == null) throw IOException("No value for uid $uid")
        return AbxXml.write(document)
    }

    private fun withValuePlain(original: ByteArray, uid: String, newValue: String): ByteArray {
        val xml = String(original, Charsets.UTF_8)
        if (!xml.toByteArray(Charsets.UTF_8).contentEquals(original)) throw IOException("Not UTF-8")
        val tags = Regex("<setting\\s[^>]*?/?>").findAll(xml)
            .filter { Regex("\\sname=\"([^\"]*)\"").find(it.value)?.groupValues?.get(1) == uid }.toList()
        val tag = tags.singleOrNull() ?: throw IOException("No single entry for uid $uid")
        val edited = tag.value.replace(Regex("(\\s(?:value|defaultValue)=\")[^\"]*(\")")) {
            it.groupValues[1] + newValue + it.groupValues[2]
        }
        return (xml.substring(0, tag.range.first) + edited + xml.substring(tag.range.last + 1)).toByteArray(Charsets.UTF_8)
    }

    /** Only to compare before and after a change; never shown or logged. */
    private fun userKeyOf(bytes: ByteArray): String? = if (AbxXml.isAbx(bytes)) {
        AbxXml.parse(bytes).root?.elements("setting")?.firstOrNull { it.attribute("name")?.text == "userkey" }
            ?.attributes?.joinToString { it.name + "=" + it.text }
    } else {
        Regex("<setting\\s[^>]*name=\"userkey\"[^>]*>").find(String(bytes, Charsets.UTF_8))?.value
    }

    /**
     * Root shell script that replaces the file atomically with [source]: written next to it
     * (".om-new"), given the original's owner, mode and SELinux context, then renamed over it, and
     * checked against [sha256]. Prints OM_SSAID_OK at the end, or OM_SSAID_ERR and why. An AtomicFile ".bak" next to the
     * file would be read instead of it at boot, so the change is refused then.
     */
    fun writeCommand(userId: Int, source: String, sha256: String): String {
        val f = path(userId).escapeShellArg()
        val src = source.escapeShellArg()
        return listOf(
            "F=$f; N=\"\$F.om-new\"",
            "[ -f \"\$F\" ] || { echo 'OM_SSAID_ERR no file'; exit 3; }",
            "[ -e \"\$F.bak\" ] && { echo 'OM_SSAID_ERR .bak present'; exit 7; }",
            "own=\$(stat -c %u:%g \"\$F\") && mode=\$(stat -c %a \"\$F\") && set -- \$(ls -Z \"\$F\") && ctx=\$1" +
                " || { echo 'OM_SSAID_ERR stat'; exit 4; }",
            "cat $src > \"\$N\" && chown \"\$own\" \"\$N\" && chmod \"\$mode\" \"\$N\" && chcon \"\$ctx\" \"\$N\"" +
                " && [ \"\$(sha256sum \"\$N\" | cut -d' ' -f1)\" = '$sha256' ] && sync && mv -f \"\$N\" \"\$F\" && sync" +
                " || { rm -f \"\$N\"; echo 'OM_SSAID_ERR write'; exit 5; }",
            "[ \"\$(sha256sum \"\$F\" | cut -d' ' -f1)\" = '$sha256' ] || { echo 'OM_SSAID_ERR verify'; exit 6; }",
            "echo OM_SSAID_OK"
        // A subshell: "exit" must not end the app's root shell.
        ).joinToString("\n", prefix = "(\n", postfix = "\n)")
    }

    /** With root or Shizuku; null without them or when the file cannot be read. */
    fun read(userId: Int = 0): List<Entry>? = readBytes(userId)?.let { runCatching { parse(it) }.getOrNull() }

    /** The raw file (with the userkey: only for a backup or a change, never shown). */
    fun readBytes(userId: Int = 0): ByteArray? {
        val result = PrivilegedCommand.run(readCommand(userId))
        if (!result.isSuccess) return null
        return runCatching { java.util.Base64.getDecoder().decode(result.output.trim()) }.getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }
}
