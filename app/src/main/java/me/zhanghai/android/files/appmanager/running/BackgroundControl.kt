/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.running

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import me.zhanghai.android.files.appmanager.PrivilegedCommand
import me.zhanghai.android.files.util.escapeShellArg

/**
 * Background control with root or Shizuku (owner request, ideas from no_more_background and
 * KillMyApps):
 * - restrict an app in background with the RUN_ANY_IN_BACKGROUND app op (what Android's own
 *   "Background restriction" uses), remembered and applied again after a reboot;
 * - hibernate an app: its background processes end and it goes to standby until it is opened;
 * - close every app running in background except the excluded ones.
 */
object BackgroundControl {

    private const val TAG = "OMBackground"
    const val PREFS = "om_background_prefs"
    private const val KEY_RESTRICTED = "restricted"
    private const val KEY_EXCLUDED = "close_excluded"

    // ---- Commands (pure: the E2E runs the same strings with adb su) ----

    fun restrictCommand(pkg: String, restrict: Boolean): String {
        val p = pkg.escapeShellArg()
        val mode = if (restrict) "ignore" else "allow"
        // RUN_IN_BACKGROUND covers old apps (target < 26) that the other op does not stop.
        return "cmd appops set $p RUN_ANY_IN_BACKGROUND $mode; cmd appops set $p RUN_IN_BACKGROUND $mode"
    }

    fun queryCommand(pkg: String): String = "cmd appops get ${pkg.escapeShellArg()} RUN_ANY_IN_BACKGROUND"

    /** "RUN_ANY_IN_BACKGROUND: ignore; time=+2m ago" means restricted; "No operations." or allow does not. */
    fun parseRestricted(output: String): Boolean =
        output.lineSequence().any { line ->
            val l = line.trim()
            l.startsWith("RUN_ANY_IN_BACKGROUND:") &&
                l.substringAfter(':').trim().substringBefore(';').trim().let { it == "ignore" || it == "deny" }
        }

    /** Ends the processes Android considers safe to end, then puts the app in standby. */
    fun hibernateCommand(pkg: String): String {
        val p = pkg.escapeShellArg()
        return "am kill $p; am set-inactive $p true"
    }

    /** am kill only ends processes in background: an app on screen or playing music keeps going. */
    fun closeCommand(packages: List<String>): String =
        packages.joinToString("; ") { "am kill ${it.escapeShellArg()}" }

    /**
     * The apps "Close background apps" closes: running third-party apps, never this app,
     * the launcher, the keyboard or the excluded ones.
     */
    fun closeCandidates(
        processes: List<RunningAppModel>,
        excluded: Set<String>,
        protectedPackages: Set<String>
    ): List<String> =
        processes.asSequence()
            .filter { it.isApp && !it.isSystem && it.pid > 0 && it.uid >= 10000 }
            .mapNotNull { it.packageName }
            .filter { it !in excluded && it !in protectedPackages }
            .distinct()
            .sorted()
            .toList()

    // ---- Remembered state ----

    fun restricted(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_RESTRICTED, emptySet()).orEmpty().toSet()

    fun excluded(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_EXCLUDED, emptySet()).orEmpty().toSet()

    fun setExcluded(context: Context, packages: Set<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet(KEY_EXCLUDED, packages.toSet()).apply()
    }

    private fun remember(context: Context, pkg: String, restrict: Boolean) {
        val now = restricted(context).toMutableSet()
        if (restrict) now += pkg else now -= pkg
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet(KEY_RESTRICTED, now).apply()
    }

    // ---- Actions (blocking: call them off the main thread) ----

    fun isRestricted(pkg: String): Boolean? {
        val r = PrivilegedCommand.run(queryCommand(pkg))
        if (r.via == PrivilegedCommand.Via.NONE) return null
        return parseRestricted(r.output)
    }

    fun setRestricted(context: Context, pkg: String, restrict: Boolean): Boolean {
        val r = PrivilegedCommand.run(restrictCommand(pkg, restrict))
        val ok = r.isSuccess && isRestricted(pkg) == restrict
        Log.d(TAG, "restrict $pkg=$restrict via=${r.via} ok=$ok")
        if (ok) remember(context, pkg, restrict)
        return ok
    }

    fun hibernate(pkg: String): Boolean {
        val r = PrivilegedCommand.run(hibernateCommand(pkg))
        Log.d(TAG, "hibernate $pkg via=${r.via} ok=${r.isSuccess}")
        return r.isSuccess
    }

    fun close(packages: List<String>): Boolean {
        if (packages.isEmpty()) return true
        val r = PrivilegedCommand.run(closeCommand(packages))
        Log.d(TAG, "close ${packages.size} via=${r.via} ok=${r.isSuccess}")
        return r.isSuccess
    }

    /** After a reboot some ROMs forget app ops: the remembered restrictions are set again. */
    fun reapply(context: Context): Int {
        val pkgs = restricted(context)
        if (pkgs.isEmpty()) return 0
        if (PrivilegedCommand.available() == PrivilegedCommand.Via.NONE) {
            Log.d(TAG, "reapply skipped: no root or Shizuku")
            return 0
        }
        val r = PrivilegedCommand.run(pkgs.sorted().joinToString("; ") { restrictCommand(it, true) })
        Log.d(TAG, "reapply ${pkgs.size} ok=${r.isSuccess}")
        return if (r.isSuccess) pkgs.size else 0
    }

    class BootReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
                intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
            ) return
            val app = context.applicationContext
            if (restricted(app).isEmpty()) return
            val pending = goAsync()
            Thread({
                try {
                    reapply(app)
                } catch (t: Throwable) {
                    Log.w(TAG, "reapply failed", t)
                } finally {
                    pending.finish()
                }
            }, "OMBackgroundBoot").start()
        }
    }
}
