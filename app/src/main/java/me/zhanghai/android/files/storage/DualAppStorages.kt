/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.content.Context
import android.os.Process
import android.os.UserManager
import androidx.preference.PreferenceManager
import com.topjohnwu.superuser.Shell
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.root.LibSuFileServiceLauncher

data class DualAppStorage(val userId: Int, val path: String)

/**
 * Where Android keeps the files of dual (cloned) apps: the storage of another user of the phone.
 * Some phones let any file manager read it (Xiaomi, OnePlus and OPPO's 999); on the others only
 * root can.
 */
object DualAppStorages {
    /** The users that phones create for dual apps: Xiaomi, OnePlus, OPPO and vivo; Samsung; Huawei. */
    private val DUAL_USERS = listOf(999, 95, 128)

    private const val PREF_FOUND = "pref_dual_app_storages_found"
    private const val USER_RANGE = 100_000

    /** The storage as the apps see it when root can open it, and else the folder behind it. */
    private val ROOT_SCRIPT =
        "for d in /data/media/[0-9]*; do [ -d \"\$d\" ] || continue; u=\${d##*/}; " +
            "if ls \"/storage/emulated/\$u/\" >/dev/null 2>&1; then echo \"\$u /storage/emulated/\$u\"; " +
            "else echo \"\$u \$d\"; fi; done"

    /** Those of the last search, to show the side menu without waiting for a new one. */
    fun saved(context: Context): List<DualAppStorage> =
        parse(PreferenceManager.getDefaultSharedPreferences(context).getString(PREF_FOUND, null).orEmpty().lines(), -1)

    suspend fun find(context: Context): List<DualAppStorage> = withContext(Dispatchers.IO) {
        val ownUser = Process.myUid() / USER_RANGE
        val profiles = runCatching {
            // The hash code of a UserHandle is its number.
            context.getSystemService(UserManager::class.java).userProfiles.map { it.hashCode() }
        }.getOrDefault(emptyList())
        val readable = (DUAL_USERS + profiles).distinct().filter { it != ownUser }
            .map { DualAppStorage(it, "/storage/emulated/$it") }
            .filter { runCatching { File(it.path).list() }.getOrNull() != null }
        val withRoot = if (LibSuFileServiceLauncher.isSuAvailable()) {
            runCatching {
                if (Shell.getShell().isRoot) parse(Shell.cmd(ROOT_SCRIPT).exec().out, ownUser) else emptyList()
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val found = (readable + withRoot).distinctBy { it.userId }.sortedBy { it.userId }
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putString(PREF_FOUND, found.joinToString("\n") { "${it.userId} ${it.path}" })
            .apply()
        found
    }

    /** Lines such as "999 /storage/emulated/999"; anything else is left out. */
    internal fun parse(lines: List<String>, ownUser: Int): List<DualAppStorage> =
        lines.mapNotNull { line ->
            val user = line.substringBefore(' ').toIntOrNull() ?: return@mapNotNull null
            val path = line.substringAfter(' ', "").trim()
            if (user == ownUser || path != "/storage/emulated/$user" && path != "/data/media/$user") {
                return@mapNotNull null
            }
            DualAppStorage(user, path)
        }

    fun title(context: Context, storage: DualAppStorage): String =
        context.getString(
            if (storage.userId in DUAL_USERS) R.string.om_dual_storage_name else R.string.om_user_storage_name,
            storage.userId
        )
}
