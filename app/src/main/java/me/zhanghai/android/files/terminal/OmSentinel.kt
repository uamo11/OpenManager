/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import android.content.Context
import java.io.File

/**
 * om-sentinel (native/om-sentinel, Rust), shipped as lib/<abi>/libomsentinel.so: it runs a root
 * script or binary under seccomp + ptrace and refuses, with EPERM, the syscalls that would wipe or
 * rewrite the OS, a partition or the boot chain. It judges the real syscall and the real path
 * (cwd, dirfd and symbolic links resolved), so hiding a command in quotes, variables, base64,
 * another language or a compiled binary does not get past it.
 *
 * - DFRoot: nothing may write partitions, OS or boot files, mount, reboot or load kernel code.
 * - Dead Man: nothing may delete them or write a partition; changing an OS file is allowed.
 * - Both: the ways around it (io_uring, ptrace, writing another process's memory) are refused.
 */
object OmSentinel {

    const val LIBRARY_NAME = "libomsentinel.so"
    const val LOG_NAME = "om_sentinel.log"

    /** The sentinel for this phone's CPU, or null when this build has none. */
    fun path(context: Context): String? {
        val dir = context.applicationInfo.nativeLibraryDir ?: return null
        val file = File(dir, LIBRARY_NAME)
        return if (file.isFile) file.absolutePath else null
    }

    fun logFile(context: Context): File = File(context.filesDir, LOG_NAME)

    fun flags(context: Context, deadMan: Boolean, dfroot: Boolean): String = buildString {
        if (dfroot) append("--dfroot ")
        if (deadMan) append("--deadman ")
        append("--log ").append(logFile(context).absolutePath)
    }
}
