/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.StringRes
import me.zhanghai.android.files.R
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * The extra facts of an app shown in its details, as App Manager does (owner request): who
 * installed it, UID, native code, process, signature and state flags. Blocking: call off the
 * main thread.
 */
object AppInfoDetails {

    class Info(
        val installerPackage: String?,
        val installerLabel: String?,
        val uid: Int,
        val processName: String,
        val abis: List<String>,
        val sha256: String?,
        @StringRes val states: List<Int>
    )

    @Suppress("DEPRECATION")
    fun load(context: Context, app: AppModel): Info? {
        val pm = context.packageManager
        val appInfo = try {
            pm.getApplicationInfo(app.packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        } catch (_: Exception) {
            return null
        }
        val installer = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pm.getInstallSourceInfo(app.packageName).installingPackageName
            } else {
                pm.getInstallerPackageName(app.packageName)
            }
        } catch (_: Exception) {
            null
        }
        val installerLabel = installer?.let {
            try {
                pm.getApplicationLabel(pm.getApplicationInfo(it, 0)).toString()
            } catch (_: Exception) {
                null
            }
        }
        return Info(
            installerPackage = installer,
            installerLabel = installerLabel,
            uid = appInfo.uid,
            processName = appInfo.processName ?: app.packageName,
            abis = abisInApks(listOf(app.sourceDir) + app.splitSourceDirs),
            sha256 = signatureSha256(pm, app.packageName),
            states = states(
                appInfo, app.isInstalled, isHidden(pm, app.packageName, app.isInstalled),
                enabledSetting = try { pm.getApplicationEnabledSetting(app.packageName) } catch (_: Exception) { -1 }
            )
        )
    }

    /**
     * Hidden with pm hide: still installed (it shows up with MATCH_UNINSTALLED_PACKAGES) but the
     * package manager no longer gives it out without that flag.
     */
    fun isHidden(pm: PackageManager, packageName: String, installed: Boolean): Boolean {
        if (!installed) return false
        return try {
            pm.getPackageInfo(packageName, 0)
            false
        } catch (_: PackageManager.NameNotFoundException) {
            true
        } catch (_: Exception) {
            false
        }
    }

    fun hideCommand(escaped: String, hide: Boolean): String = if (hide) "pm hide $escaped" else "pm unhide $escaped"

    /** "Package x new hidden state: true" */
    fun hideSucceeded(output: String, hide: Boolean): Boolean =
        output.contains("hidden state: $hide")

    /** Native code ABIs packed in the APKs (lib/<abi>/...), base and splits. */
    fun abisInApks(paths: List<String>): List<String> {
        val abis = LinkedHashSet<String>()
        for (path in paths) {
            if (path.isEmpty()) continue
            try {
                ZipFile(path).use { zip ->
                    for (entry in zip.entries()) {
                        val name = entry.name
                        if (!name.startsWith("lib/") || !name.endsWith(".so")) continue
                        val abi = name.substring(4).substringBefore('/', "")
                        if (abi.isNotEmpty()) abis += abi
                    }
                }
            } catch (_: Exception) {
            }
        }
        return abis.toList()
    }

    @StringRes
    fun states(appInfo: ApplicationInfo, installed: Boolean, hidden: Boolean = false, enabledSetting: Int = -1): List<Int> {
        val flags = appInfo.flags
        val states = ArrayList<Int>()
        if (hidden) states += R.string.om_app_flag_hidden
        if (!installed) states += R.string.om_apps_state_uninstalled
        // "Disabled until used" (enabled=4 in dumpsys) is set by Android or another app, never by a
        // backup; it showed as plain "Disabled" (owner report: Brave after a backup).
        states += when {
            appInfo.enabled -> R.string.om_app_flag_running_ok
            enabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED ->
                R.string.om_apps_state_disabled_until_used
            else -> R.string.om_apps_state_disabled
        }
        if (flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0) {
            states += R.string.om_app_flag_updated_system
        } else if (flags and ApplicationInfo.FLAG_SYSTEM != 0) {
            states += R.string.om_app_flag_system
        }
        if (flags and ApplicationInfo.FLAG_STOPPED != 0) states += R.string.om_app_flag_stopped
        if (flags and FLAG_SUSPENDED != 0) states += R.string.om_app_flag_suspended
        if (flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) states += R.string.om_app_flag_debuggable
        if (flags and ApplicationInfo.FLAG_TEST_ONLY != 0) states += R.string.om_app_flag_test_only
        if (flags and ApplicationInfo.FLAG_PERSISTENT != 0) states += R.string.om_app_flag_persistent
        if (flags and ApplicationInfo.FLAG_LARGE_HEAP != 0) states += R.string.om_app_flag_large_heap
        if (flags and ApplicationInfo.FLAG_HAS_CODE == 0) states += R.string.om_app_flag_no_code
        return states
    }

    /** ApplicationInfo.FLAG_SUSPENDED (API 24). */
    private const val FLAG_SUSPENDED = 1 shl 30

    @Suppress("DEPRECATION")
    private fun signatureSha256(pm: PackageManager, packageName: String): String? = try {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pm.getPackageInfo(
                packageName, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.MATCH_UNINSTALLED_PACKAGES
            ).signingInfo
            if (signingInfo == null) null
            else if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners
            else signingInfo.signingCertificateHistory
        } else {
            pm.getPackageInfo(
                packageName, PackageManager.GET_SIGNATURES or PackageManager.MATCH_UNINSTALLED_PACKAGES
            ).signatures
        }
        signatures?.firstOrNull()?.toByteArray()?.let { cert ->
            MessageDigest.getInstance("SHA-256").digest(cert).joinToString(":") { "%02X".format(it) }
        }
    } catch (_: Exception) {
        null
    }
}
