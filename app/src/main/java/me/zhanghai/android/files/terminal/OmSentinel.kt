/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import android.content.Context
import me.zhanghai.android.files.terminal.tracer.CommandGuardServer
import me.zhanghai.android.files.terminal.tracer.ScriptTracerPreferences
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

    /** Exact counts of the watched syscalls of the running script (Activity → system calls). */
    fun statsFile(context: Context): File = File(context.filesDir, STATS_NAME)

    const val STATS_NAME = "om_sentinel_stats.json"

    /**
     * `--user-policy` for the script's own deletion rule, or null when it has none to enforce.
     * Without root "Ask" does not ask (see CommandGuard.decide): only "Block" is enforced there.
     */
    fun userPolicy(rule: ScriptTracerPreferences.DeletionPolicy?, root: Boolean = true): String? = when (rule) {
        ScriptTracerPreferences.DeletionPolicy.BLOCK_ALL -> "block"
        ScriptTracerPreferences.DeletionPolicy.ASK -> if (root) "ask" else null
        else -> null
    }

    fun flags(
        context: Context,
        deadMan: Boolean,
        dfroot: Boolean,
        rule: ScriptTracerPreferences.DeletionPolicy? = null,
        root: Boolean = true
    ): String = buildString {
        if (dfroot) append("--dfroot ")
        if (deadMan) append("--deadman ")
        userPolicy(rule, root)?.let { append("--user-policy ").append(it).append(' ') }
        append("--guard-dir ").append(CommandGuardServer.guardDir(context).absolutePath).append(' ')
        // The app's own folders and temporary folders: the script's tools work there freely.
        val pkg = context.packageName
        for (dir in linkedSetOf(
            context.applicationInfo.dataDir, "/data/data/$pkg", "/data/user/0/$pkg",
            "/storage/emulated/0/Android/data/$pkg", "/data/local/tmp"
        )) {
            append("--exempt ").append(dir).append(' ')
        }
        append("--stats ").append(statsFile(context).absolutePath).append(' ')
        append("--log ").append(logFile(context).absolutePath)
    }

    /**
     * [command] (a simple command line, already quoted) under om-sentinel with the script's deletion
     * [rule], for runs without the root seatbelt. Unchanged when there is no rule or no sentinel.
     */
    fun wrap(
        context: Context,
        command: String,
        rule: ScriptTracerPreferences.DeletionPolicy?,
        root: Boolean = true
    ): String {
        if (userPolicy(rule, root) == null) return command
        val bin = path(context) ?: return command
        statsFile(context).delete()
        return "'${bin.replace("'", "'\\''")}' ${flags(context, deadMan = false, dfroot = false, rule = rule, root = root)} -- $command"
    }
}
