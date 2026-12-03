/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.detections

import me.zhanghai.android.files.util.escapeShellArg

/**
 * Folders that apps leave in shared storage and that survive uninstalling them (an ID or a
 * cache file kept there lets an app recognise the device after a reinstall).
 */
object ResidualFolders {

    data class Residual(val path: String, val packageName: String)

    val APP_DIRS = listOf("/storage/emulated/0/Android/data", "/storage/emulated/0/Android/media",
        "/storage/emulated/0/Android/obb")

    /** Lists the folders of [APP_DIRS] (Android 11+ hides them from apps: needs root or Shizuku). */
    fun listCommand(): String = APP_DIRS.joinToString("; ") { dir ->
        "for d in ${dir.escapeShellArg()}/*; do [ -d \"\$d\" ] && echo \"\$d\"; done"
    }

    private val PACKAGE = Regex("[a-zA-Z][\\w]*(\\.[a-zA-Z_][\\w]*)+")

    /**
     * Folders named after a package that is not installed: under Android/data, media and obb,
     * and at the top of the storage (some apps create "com.app.name" there).
     */
    fun find(folders: List<String>, installed: Set<String>): List<Residual> =
        folders.mapNotNull { path ->
            val name = path.trimEnd('/').substringAfterLast('/')
            if (!PACKAGE.matches(name) || name in installed) return@mapNotNull null
            // Our own and the system's helpers are never residual.
            if (name.startsWith("com.android.") || name.startsWith("android.")) return@mapNotNull null
            Residual(path.trimEnd('/'), name)
        }.distinctBy { it.path }.sortedBy { it.path }

    fun deleteCommand(paths: List<String>): String =
        paths.filter { p -> APP_DIRS.any { p.startsWith("$it/") } || p.startsWith("/storage/emulated/0/") }
            .joinToString("; ") { "rm -rf ${it.escapeShellArg()}" }
}
