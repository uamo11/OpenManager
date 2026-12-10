/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import android.content.Context
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.escapeShellArg
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The one-tap protected launcher for ELF binaries: the binary is copied to a private run folder
 * (`/data/local/tmp/om_run_<id>/` with root, the app's cache without; 700, never 777), runs under
 * om-sentinel `--app-guard` (and `--block-net` when the switch is on) and the folder is removed when
 * it ends. om-sentinel writes what happened to a JSON-lines report; [read] and [light] turn it into
 * the traffic light the user sees.
 */
object ProtectedRun {

    private const val PREFS = "om_protected_run"
    private const val KEY_BLOCK_NET = "block_net:"

    enum class Light { GREEN, YELLOW, RED }

    data class Finding(
        val level: String,
        val kind: String,
        val blocked: Boolean,
        val sys: String,
        val path: String,
        val detail: String
    )

    data class Report(
        val findings: List<Finding>,
        /** How many of each kind happened (the last line), null while the program runs. */
        val counts: Map<String, Int>?,
        val exitCode: Int?
    ) {
        val finished: Boolean get() = exitCode != null
    }

    /** A protected run started: its report, the binary it copied and that binary's name. */
    data class Run(val report: File, val source: String, val name: String)

    /** The protected runs started, by their command (the terminal session's command). */
    private val runs = ConcurrentHashMap<String, Run>()

    fun runFor(command: String?): Run? = command?.let { runs[it] }

    fun isBlockNet(context: Context, path: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_BLOCK_NET + path, false)

    fun setBlockNet(context: Context, path: String, block: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_BLOCK_NET + path, block).apply()
    }

    private fun reportsDir(context: Context): File = File(context.cacheDir, "om_guard_reports").apply { mkdirs() }

    /**
     * The shell command that runs [source] protected, and its report file; null when this build has
     * no sentinel. [dynamicLinker]: the binary is loaded through the system linker (a run without
     * root, from the app's cache, where Android does not execute files directly).
     */
    fun command(
        context: Context,
        source: String,
        root: Boolean,
        blockNet: Boolean,
        dynamicLinker: String?,
        deadMan: Boolean,
        dfroot: Boolean,
        args: String = ""
    ): Pair<String, File>? {
        val sentinel = OmSentinel.path(context) ?: return null
        val id = System.currentTimeMillis()
        val dir = if (root) "/data/local/tmp/om_run_$id" else File(context.cacheDir, "om_run_$id").absolutePath
        val name = File(source).name.ifEmpty { "program" }
        val target = "$dir/$name"
        val report = File(reportsDir(context), "$id.jsonl")
        report.delete()
        val flags = buildString {
            append("--app-guard ")
            if (blockNet) append("--block-net ")
            if (root && dfroot) append("--dfroot ")
            if (root && deadMan) append("--deadman ")
            append("--report ").append(report.absolutePath.escapeShellArg()).append(' ')
            append("--protect-uid ").append(android.os.Process.myUid()).append(' ')
            append("--exempt ").append(dir.escapeShellArg()).append(' ')
            append("--stats ").append(OmSentinel.statsFile(context).absolutePath.escapeShellArg()).append(' ')
            append("--log ").append(OmSentinel.logFile(context).absolutePath.escapeShellArg())
        }
        val run = if (dynamicLinker != null) "$dynamicLinker ${target.escapeShellArg()}" else target.escapeShellArg()
        val q = dir.escapeShellArg()
        // Absolute tool paths: the guard's shell functions never get in the way of the cleanup.
        val command = "umask 077; /system/bin/mkdir -p $q && /system/bin/chmod 700 $q && " +
            "/system/bin/cp -f ${source.escapeShellArg()} ${target.escapeShellArg()} && " +
            "/system/bin/chmod 700 ${target.escapeShellArg()} && cd $q && " +
            "${sentinel.escapeShellArg()} $flags -- $run${if (args.isNotEmpty()) " $args" else ""}; " +
            "_om_c=\$?; cd /; /system/bin/rm -rf $q; exit \$_om_c"
        runs[command] = Run(report, source, name)
        OmSentinel.statsFile(context).delete()
        return command to report
    }

    fun read(file: File): Report {
        val findings = mutableListOf<Finding>()
        var counts: Map<String, Int>? = null
        var exit: Int? = null
        runCatching {
            file.forEachLine { line ->
                val o = runCatching { JSONObject(line) }.getOrNull() ?: return@forEachLine
                if (o.has("summary")) {
                    val s = o.getJSONObject("summary")
                    counts = s.keys().asSequence().associateWith { s.optInt(it) }
                    exit = o.optInt("exit")
                } else {
                    findings += Finding(
                        level = o.optString("level"),
                        kind = o.optString("kind"),
                        blocked = o.optBoolean("blocked"),
                        sys = o.optString("sys"),
                        path = o.optString("path"),
                        detail = o.optString("detail")
                    )
                }
            }
        }
        return Report(findings, counts, exit)
    }

    fun light(report: Report): Light = when {
        report.findings.any { it.level == "red" } -> Light.RED
        report.findings.any { it.level == "yellow" } -> Light.YELLOW
        else -> Light.GREEN
    }

    /** The app a private-data path belongs to (/data/data/<pkg>, /data/user/N/<pkg>), if any. */
    fun appOf(path: String): String? {
        val p = path.substringAfterLast(" -> ").split('/')
        return when {
            p.size >= 4 && p[1] == "data" && p[2] == "data" -> p[3]
            p.size >= 5 && p[1] == "data" && (p[2] == "user" || p[2] == "user_de") -> p[4]
            else -> null
        }?.takeIf { it.isNotEmpty() }
    }

    /**
     * What happened in plain words, most serious first: one line per kind of finding (the details
     * are in the technical part). Red lines end in "BLOCKED".
     */
    fun humanLines(context: Context, report: Report): List<Pair<Light, String>> {
        val byKind = report.findings.groupBy { it.kind }
        val out = mutableListOf<Pair<Light, String>>()
        fun red(kind: String, res: Int, arg: String? = null) {
            if (kind in byKind) {
                out += Light.RED to if (arg != null) context.getString(res, arg) else context.getString(res)
            }
        }
        red("fileless", R.string.om_prun_red_fileless)
        red("disguise", R.string.om_prun_red_disguise)
        byKind["steal"]?.let { list ->
            val apps = list.mapNotNull { appOf(it.path) }.distinct()
            out += Light.RED to if (apps.isNotEmpty()) {
                context.getString(R.string.om_prun_red_steal_app, apps.take(3).joinToString(", "))
            } else {
                context.getString(R.string.om_prun_red_steal)
            }
        }
        byKind["tamper"]?.let { list ->
            val apps = list.mapNotNull { appOf(it.path) }.distinct()
            out += Light.RED to context.getString(R.string.om_prun_red_tamper, apps.take(3).joinToString(", ").ifEmpty { "?" })
        }
        red("exfil", R.string.om_prun_red_exfil)
        red("persist", R.string.om_prun_red_persist)
        red("selinux", R.string.om_prun_red_selinux)
        red("system", R.string.om_prun_red_system)
        red("reboot", R.string.om_prun_red_reboot)
        red("escape", R.string.om_prun_red_escape)
        byKind["net"]?.let { list ->
            val targets = list.map { it.path }.filter { it.isNotEmpty() }.distinct()
            val shown = targets.take(3).joinToString(", ")
            out += Light.YELLOW to if (targets.size > 3) {
                context.getString(R.string.om_prun_yellow_net_more, shown, targets.size - 3)
            } else {
                context.getString(R.string.om_prun_yellow_net, shown)
            }
        }
        if ("net_blocked" in byKind) out += Light.YELLOW to context.getString(R.string.om_prun_yellow_net_blocked)
        byKind["storage"]?.let { list ->
            val files = list.map { it.path.substringAfterLast(" -> ") }.distinct().size
            out += Light.YELLOW to context.resources.getQuantityString(R.plurals.om_prun_yellow_storage, files, files)
        }
        if ("memory" in byKind) out += Light.YELLOW to context.getString(R.string.om_prun_yellow_memory)
        if ("root" in byKind) out += Light.YELLOW to context.getString(R.string.om_prun_yellow_root)
        return out
    }

    /** Every finding as one technical line (syscall, resolved path, verdict). */
    fun technicalLines(report: Report): List<String> = report.findings.map { f ->
        buildString {
            append(if (f.blocked) "✖ " else "• ")
            append(f.sys)
            if (f.path.isNotEmpty()) append(' ').append(f.path)
            if (f.detail.isNotEmpty()) append(" (").append(f.detail).append(')')
            append("  [").append(f.kind).append(']')
        }
    }
}
