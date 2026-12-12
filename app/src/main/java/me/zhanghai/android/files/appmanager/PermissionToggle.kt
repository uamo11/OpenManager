/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import android.app.AppOpsManager
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import me.zhanghai.android.files.util.escapeShellArg

/**
 * Granting and revoking an installed app's permissions from the components viewer, like App
 * Manager: a runtime permission (and a development one, such as WRITE_SECURE_SETTINGS) with
 * `pm grant` / `pm revoke`; a normal permission behind an app op (CHANGE_WIFI_STATE,
 * WRITE_SETTINGS, SYSTEM_ALERT_WINDOW…) with `appops set … allow|ignore`. A normal permission
 * without an app op (INTERNET) is fixed at install. Needs root or Shizuku.
 */
object PermissionToggle {

    enum class Kind { RUNTIME, APP_OP, FIXED }

    /**
     * [op] is the public app op ("android:change_wifi_state") of an [Kind.APP_OP] permission.
     * [specialAccess]: an "appop" permission (SYSTEM_ALERT_WINDOW, WRITE_SETTINGS,
     * REQUEST_INSTALL_PACKAGES…), allowed only once the user allows it: its default mode denies.
     */
    data class Info(val permission: String, val kind: Kind, val op: String?, val specialAccess: Boolean = false)

    fun classify(pm: PackageManager, permission: String): Info {
        val protection = try {
            pm.getPermissionInfo(permission, 0).protectionLevel
        } catch (_: Exception) {
            null
        }
        val op = try {
            AppOpsManager.permissionToOp(permission)
        } catch (_: Exception) {
            null
        } ?: knownOp(permission)
        // Special access (PACKAGE_USAGE_STATS is also "development"): what the app gets is its op.
        if (op != null && protection != null && (protection and PermissionInfo.PROTECTION_FLAG_APPOP) != 0) {
            return Info(permission, Kind.APP_OP, op, specialAccess = true)
        }
        if (protection != null) {
            val base = protection and PermissionInfo.PROTECTION_MASK_BASE
            if (base == PermissionInfo.PROTECTION_DANGEROUS ||
                (protection and PermissionInfo.PROTECTION_FLAG_DEVELOPMENT) != 0
            ) {
                return Info(permission, Kind.RUNTIME, null)
            }
        }
        return if (op != null) Info(permission, Kind.APP_OP, op) else Info(permission, Kind.FIXED, null)
    }

    /**
     * The op of a permission that [AppOpsManager.permissionToOp] does not give: since Android 10
     * it maps only runtime and "appop" permissions, so CHANGE_WIFI_STATE, WAKE_LOCK or VIBRATE
     * (and PACKAGE_USAGE_STATS on Android 10) come back null, yet App Manager changes their ops.
     */
    fun knownOp(permission: String): String? = when (permission) {
        "android.permission.CHANGE_WIFI_STATE" -> "android:change_wifi_state"
        "android.permission.WAKE_LOCK" -> "android:wake_lock"
        "android.permission.VIBRATE" -> "android:vibrate"
        "android.permission.FOREGROUND_SERVICE" -> "android:start_foreground"
        "android.permission.USE_FINGERPRINT" -> "android:use_fingerprint"
        "android.permission.USE_BIOMETRIC" -> "android:use_biometric"
        "android.permission.TURN_SCREEN_ON" -> "android:turn_screen_on"
        "android.permission.USE_FULL_SCREEN_INTENT" -> "android:use_full_screen_intent"
        "android.permission.PACKAGE_USAGE_STATS" -> "android:get_usage_stats"
        "android.permission.MANAGE_EXTERNAL_STORAGE" -> "android:manage_external_storage"
        "android.permission.SCHEDULE_EXACT_ALARM" -> "android:schedule_exact_alarm"
        "android.permission.MANAGE_MEDIA" -> "android:manage_media"
        "android.permission.REQUEST_INSTALL_PACKAGES" -> "android:request_install_packages"
        "android.permission.SYSTEM_ALERT_WINDOW" -> "android:system_alert_window"
        "android.permission.WRITE_SETTINGS" -> "android:write_settings"
        else -> null
    }

    /** "android:change_wifi_state" → "CHANGE_WIFI_STATE", the name `appops get` prints. */
    fun opName(op: String): String = op.substringAfter(':').uppercase()

    /** Reads every op of the package: `appops get <package>`. */
    fun readOpsCommand(packageName: String): String = "appops get ${packageName.escapeShellArg()}"

    /**
     * The op modes in `appops get` output ("CHANGE_WIFI_STATE: ignore; time=…"), by op name. The
     * output lists the uid's modes ("Uid mode: COARSE_LOCATION: foreground") and then the
     * package's: an op is denied when either denies it.
     */
    fun parseOps(output: String): Map<String, String> {
        val modes = HashMap<String, String>()
        val line = Regex("""^\s*([A-Z][A-Z0-9_]*): ([a-z]+)""")
        for (row in output.lineSequence()) {
            val match = line.find(row.trim().removePrefix("Uid mode:")) ?: continue
            val name = match.groupValues[1]
            val mode = match.groupValues[2]
            if (modes[name]?.let(::isDenied) == true) continue
            modes[name] = mode
        }
        return modes
    }

    fun isDenied(mode: String): Boolean = mode == "ignore" || mode == "deny" || mode == "errored"

    /**
     * Whether an op in [mode] (null: not listed, so at its default) lets the app use [info]:
     * "default" allows a normal permission's op and denies a special access one.
     */
    fun isAllowed(mode: String?, info: Info): Boolean = when (mode) {
        "allow", "foreground" -> true
        "ignore", "deny", "errored" -> false
        else -> !info.specialAccess
    }

    /** The command that grants ([grant]) or revokes [info] for [packageName]. */
    fun command(packageName: String, info: Info, grant: Boolean): String? {
        val pkg = packageName.escapeShellArg()
        return when (info.kind) {
            Kind.RUNTIME -> "pm ${if (grant) "grant" else "revoke"} $pkg ${info.permission.escapeShellArg()}"
            Kind.APP_OP -> "appops set $pkg ${info.op!!.escapeShellArg()} ${if (grant) "allow" else "ignore"}"
            Kind.FIXED -> null
        }
    }
}
