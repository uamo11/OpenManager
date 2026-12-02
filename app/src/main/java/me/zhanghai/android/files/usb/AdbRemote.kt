/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.usb

import me.zhanghai.android.files.util.escapeShellArg

/**
 * Commands for the phone on the other end of the cable (remote file explorer and app manager,
 * owner request after the MP Manager group compared both apps). Pure: unit tested.
 */
object AdbRemote {

    const val START_DIR = "/sdcard/"

    /** "a/b/" + "c" = "a/b/c"; ".." goes up one folder; folders end with "/". */
    fun child(dir: String, name: String): String {
        val base = if (dir.endsWith("/")) dir else "$dir/"
        if (name == "..") {
            val trimmed = base.trimEnd('/')
            val up = trimmed.substringBeforeLast('/', "")
            return if (up.isEmpty()) "/" else "$up/"
        }
        return base + name
    }

    /** Folders (and links, which on Android usually lead to one) first, then files; by name. */
    fun sorted(entries: List<AdbClient.RemoteEntry>): List<AdbClient.RemoteEntry> =
        entries.sortedWith(compareBy<AdbClient.RemoteEntry> { !(it.isDirectory || it.isLink) }
            .thenBy { it.name.lowercase() })

    /** "package:com.a\npackage:com.b" → [com.a, com.b], sorted. */
    fun parsePackages(output: String): List<String> =
        output.lineSequence().map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:") }
            .filter { it.isNotEmpty() }
            .distinct().sorted().toList()

    /** pm path lists base.apk and every split APK. */
    fun parseApkPaths(output: String): List<String> =
        output.lineSequence().map { it.trim() }
            .filter { it.startsWith("package:") && it.endsWith(".apk") }
            .map { it.removePrefix("package:") }
            .toList()

    fun listPackages(system: Boolean): String = if (system) "pm list packages -s" else "pm list packages -3"
    fun apkPaths(pkg: String): String = "pm path ${pkg.escapeShellArg()}"
    fun launch(pkg: String): String = "monkey -p ${pkg.escapeShellArg()} -c android.intent.category.LAUNCHER 1"
    fun forceStop(pkg: String): String = "am force-stop ${pkg.escapeShellArg()}"
    fun clearData(pkg: String): String = "pm clear ${pkg.escapeShellArg()}"
    fun uninstall(pkg: String): String = "pm uninstall ${pkg.escapeShellArg()}"
    fun delete(path: String): String = "rm -rf ${path.trimEnd('/').escapeShellArg()}"

    /** The screenshot comes back as PNG bytes through exec: (shell: would mangle line ends). */
    const val SCREENCAP = "exec:screencap -p"
    const val LOGCAT = "logcat -d -t 3000"

    /** "Success" or the last line of pm's answer, for a one-line result per APK. */
    fun installResult(output: String): String {
        val lines = output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        return lines.firstOrNull { it == "Success" } ?: lines.lastOrNull() ?: "?"
    }

    fun formatSize(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(java.util.Locale.ROOT, "%.1f GB", bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1L shl 20).toDouble())
        bytes >= 1L shl 10 -> String.format(java.util.Locale.ROOT, "%.1f KB", bytes / (1L shl 10).toDouble())
        else -> "$bytes B"
    }
}
