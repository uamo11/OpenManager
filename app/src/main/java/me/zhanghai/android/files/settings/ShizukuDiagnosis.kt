/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.root.ShizukuManager
import me.zhanghai.android.files.provider.root.ShizukuShell
import me.zhanghai.android.files.util.valueCompat
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider

/**
 * Guided Shizuku check: most "Shizuku does not work" reports in file manager groups are one of a
 * few set-up steps (not started after a reboot, permission denied once, the OM setting off, an
 * old Shizuku, a phone that needs an extra developer option). Each step is checked for real, in
 * order, and the first one that fails says how to fix it with a button that does it. The report
 * can be copied to paste in a bug report.
 */
object ShizukuDiagnosis {
    private const val MIN_VERSION = 11
    private const val RELEASES_URL = "https://github.com/RikkaApps/Shizuku/releases"

    enum class State { OK, FAIL, INFO }

    data class Step(val state: State, val text: String)

    /** What the positive button does for the first step that failed. */
    enum class Fix { INSTALL, TURN_ON_SETTING, START_SERVICE, UPDATE, GRANT, OPEN_SHIZUKU, NONE }

    data class Report(val steps: List<Step>, val fix: Fix, val howTo: String?)

    fun run(context: Context): Report {
        val c = context
        val steps = mutableListOf<Step>()
        fun ok(id: Int, vararg a: Any) = steps.add(Step(State.OK, c.getString(id, *a)))
        fun fail(id: Int, vararg a: Any) = steps.add(Step(State.FAIL, c.getString(id, *a)))
        fun info(id: Int, vararg a: Any) = steps.add(Step(State.INFO, c.getString(id, *a)))

        info(R.string.om_shizuku_diag_device_format, Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT)

        val running = ShizukuManager.isAvailable()
        val installed = ShizukuManager.isInstalled(c)
        // Sui (a Magisk module) gives the same service without the Shizuku app.
        if (installed) ok(R.string.om_shizuku_diag_installed) else if (!running) {
            fail(R.string.om_shizuku_diag_not_installed)
            return Report(steps, Fix.INSTALL, c.getString(R.string.om_shizuku_diag_fix_install))
        } else {
            ok(R.string.om_shizuku_diag_sui)
        }

        val settingOn = try {
            Settings.REQUEST_SHELL_PERMISSION.valueCompat
        } catch (_: Throwable) {
            true
        }
        if (settingOn) ok(R.string.om_shizuku_diag_setting_on) else {
            fail(R.string.om_shizuku_diag_setting_off)
            return Report(steps, Fix.TURN_ON_SETTING, c.getString(R.string.om_shizuku_diag_fix_setting))
        }

        if (running) ok(R.string.om_shizuku_diag_running) else {
            fail(R.string.om_shizuku_diag_not_running)
            return Report(steps, Fix.START_SERVICE, startHowTo(c))
        }

        val version = ShizukuManager.getVersion()
        if (version in 1 until MIN_VERSION) {
            fail(R.string.om_shizuku_diag_old_format, version)
            return Report(steps, Fix.UPDATE, c.getString(R.string.om_shizuku_diag_fix_update))
        }
        if (version > 0) ok(R.string.om_shizuku_diag_version_format, version)

        if (ShizukuManager.hasPermission()) ok(R.string.om_shizuku_diag_permission_ok) else {
            fail(R.string.om_shizuku_diag_permission_missing)
            val deniedForever = try {
                Shizuku.shouldShowRequestPermissionRationale()
            } catch (_: Throwable) {
                false
            }
            return if (deniedForever) {
                Report(steps, Fix.OPEN_SHIZUKU, c.getString(R.string.om_shizuku_diag_fix_denied))
            } else {
                Report(steps, Fix.GRANT, c.getString(R.string.om_shizuku_diag_fix_grant))
            }
        }

        val uid = ShizukuManager.getUid()
        info(
            R.string.om_shizuku_diag_mode_format,
            if (uid == 0) "root (uid 0)" else "adb (uid $uid)"
        )

        val id = ShizukuShell.exec("id -u", 10)
        if (id.isSuccess && id.out.trim().toIntOrNull() != null) {
            ok(R.string.om_shizuku_diag_command_ok_format, id.out.trim())
        } else {
            fail(R.string.om_shizuku_diag_command_failed_format, (id.err.ifBlank { "exit ${id.code}" }).take(160))
            return Report(steps, Fix.OPEN_SHIZUKU, c.getString(R.string.om_shizuku_diag_fix_command))
        }

        val data = ShizukuShell.exec("ls /storage/emulated/0/Android/data >/dev/null && echo ok", 10)
        if (data.isSuccess && data.out.trim() == "ok") {
            ok(R.string.om_shizuku_diag_android_data_ok)
        } else {
            info(R.string.om_shizuku_diag_android_data_no)
        }
        if (uid != 0) info(R.string.om_shizuku_diag_adb_limits)
        return Report(steps, Fix.NONE, null)
    }

    /** How to start the service on this phone: wireless debugging on Android 11+, a PC before. */
    private fun startHowTo(c: Context): String = buildString {
        append(
            c.getString(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    R.string.om_shizuku_diag_fix_start_wireless
                } else {
                    R.string.om_shizuku_diag_fix_start_pc
                }
            )
        )
        val brand = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        when {
            listOf("xiaomi", "redmi", "poco").any { it in brand } ->
                append("\n\n").append(c.getString(R.string.om_shizuku_diag_fix_xiaomi))
            listOf("oppo", "oneplus", "realme").any { it in brand } ->
                append("\n\n").append(c.getString(R.string.om_shizuku_diag_fix_coloros))
        }
        append("\n\n").append(c.getString(R.string.om_shizuku_diag_fix_reboot))
    }

    private fun symbol(state: State) = when (state) {
        State.OK -> "✓"
        State.FAIL -> "✗"
        State.INFO -> "•"
    }

    fun format(context: Context, report: Report): String = buildString {
        for (step in report.steps) append(symbol(step.state)).append(' ').append(step.text).append('\n')
        if (report.howTo != null) {
            append('\n').append(context.getString(R.string.om_shizuku_diag_how_to_fix)).append('\n')
            append(report.howTo)
        } else {
            append('\n').append(context.getString(R.string.om_shizuku_diag_all_ok))
        }
    }

    /** Checks on a background thread (the shell test can take a moment), then shows the result. */
    fun show(activity: Activity, onChanged: (() -> Unit)? = null) {
        Thread {
            val report = try {
                run(activity)
            } catch (t: Throwable) {
                Report(listOf(Step(State.FAIL, t.toString())), Fix.OPEN_SHIZUKU, null)
            }
            if (BuildConfig.DEBUG) {
                android.util.Log.d("OMShizukuDiag", "fix=${report.fix} " + report.steps.joinToString(" | ") { "${it.state}:${it.text}" })
            }
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) showReport(activity, report, onChanged)
            }
        }.start()
    }

    private fun showReport(activity: Activity, report: Report, onChanged: (() -> Unit)?) {
        val text = format(activity, report)
        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_shizuku_diag_title)
            .setIcon(R.drawable.ic_shizuku_logo)
            .setMessage(text)
            .setNeutralButton(R.string.om_shizuku_diag_copy) { _, _ ->
                val clipboard = activity.getSystemService(ClipboardManager::class.java)
                val header = "OpenManager ${BuildConfig.VERSION_NAME} · Shizuku\n"
                clipboard?.setPrimaryClip(ClipData.newPlainText("Shizuku", header + text))
                Toast.makeText(activity, R.string.om_shizuku_diag_copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.close, null)
        val fixLabel = when (report.fix) {
            Fix.INSTALL -> R.string.om_shizuku_diag_btn_install
            Fix.TURN_ON_SETTING -> R.string.om_shizuku_diag_btn_turn_on
            Fix.START_SERVICE, Fix.OPEN_SHIZUKU -> R.string.om_su_btn_open_shizuku
            Fix.UPDATE -> R.string.om_shizuku_diag_btn_update
            Fix.GRANT -> R.string.om_su_btn_request_shizuku
            Fix.NONE -> null
        }
        if (fixLabel != null) {
            // Set after show() so the dialog stays until the fix is done, then checks again.
            builder.setPositiveButton(fixLabel, null)
        }
        val dialog = builder.show()
        if (fixLabel == null) return
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            dialog.dismiss()
            applyFix(activity, report.fix, onChanged)
        }
    }

    private fun applyFix(activity: Activity, fix: Fix, onChanged: (() -> Unit)?) {
        when (fix) {
            Fix.INSTALL, Fix.UPDATE -> open(activity, RELEASES_URL)
            Fix.TURN_ON_SETTING -> {
                Settings.REQUEST_SHELL_PERMISSION.putValue(true)
                runCatching { ShizukuProvider.requestBinderForNonProviderProcess(activity) }
                onChanged?.invoke()
                show(activity, onChanged)
            }
            Fix.START_SERVICE -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !ShizukuManager.isInstalled(activity)) {
                    open(activity, RELEASES_URL)
                } else {
                    ShizukuManager.openShizukuApp(activity)
                }
            }
            Fix.OPEN_SHIZUKU -> ShizukuManager.openShizukuApp(activity)
            Fix.GRANT -> ShizukuManager.requestPermission(activity) {
                onChanged?.invoke()
                show(activity, onChanged)
            }
            Fix.NONE -> {}
        }
    }

    private fun open(activity: Activity, url: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Throwable) {
            runCatching { activity.startActivity(Intent(AndroidSettings.ACTION_SETTINGS)) }
        }
    }
}
