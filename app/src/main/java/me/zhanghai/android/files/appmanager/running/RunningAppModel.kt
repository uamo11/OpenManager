/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.running

import android.content.pm.PackageInfo
import android.os.Parcelable
import kotlinx.parcelize.Parcelize

enum class ExecutableType {
    APP,
    SHELL_SCRIPT,
    ELF_64,
    ELF_32,
    ELF_GENERIC,
    SYSTEM_DAEMON
}

@Parcelize
data class RunningAppModel(
    val pid: Int,
    val ppid: Int = 0,
    val uid: Int = 0,
    val processName: String,
    val packageName: String? = null,
    val label: String,
    val isApp: Boolean = true,
    val isSystem: Boolean = false,
    val memoryBytes: Long = 0L,
    /** [memoryBytes] is PSS (shared pages split among their users), not RSS (shared counted in full). */
    val memoryIsPss: Boolean = false,
    val cpuPercent: Float = 0f,
    val state: String = "R", // R: Running, S: Sleeping, D: Disk Sleep, Z: Zombie
    val threadCount: Int = 1,
    val user: String = "",
    val cmdline: String = "",
    val scriptPath: String = "",
    val selinuxContext: String = "",
    val executableType: ExecutableType = if (isApp) ExecutableType.APP else ExecutableType.SYSTEM_DAEMON,
    val elfArch: String = "",
    /** Rows grouped by app: how many processes and which pids they are. */
    val processCount: Int = 1,
    val groupPids: List<Int> = emptyList()
) : Parcelable {
    /** Every pid this row stands for (the row's own pid when not grouped). */
    val allPids: List<Int>
        get() = groupPids.ifEmpty { listOf(pid) }

    val isShellScript: Boolean
        get() = executableType == ExecutableType.SHELL_SCRIPT

    val isScriptOrElf: Boolean
        get() = executableType == ExecutableType.SHELL_SCRIPT ||
            executableType == ExecutableType.ELF_64 ||
            executableType == ExecutableType.ELF_32 ||
            executableType == ExecutableType.ELF_GENERIC
}
