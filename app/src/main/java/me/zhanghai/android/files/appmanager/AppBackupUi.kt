/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import android.content.Context
import android.content.pm.PackageInfo
import android.text.format.Formatter
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.radiobutton.MaterialRadioButton
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.compat.longVersionCodeCompat
import me.zhanghai.android.files.provider.root.LibSuFileServiceLauncher
import me.zhanghai.android.files.provider.root.ShizukuManager
import java.text.DateFormat
import java.util.Date

/**
 * The dialogs around app backups, shared by an app's details (Applications) and the App backups
 * screen: root or Shizuku access, the list of an app's backups, and restoring one or several.
 * [onChanged] runs after something was restored or deleted.
 */
class AppBackupUi(private val activity: AppActivity, private val onChanged: () -> Unit) {

    /** A modal "working…" dialog while a root job runs. */
    fun progressDialog(message: CharSequence): AlertDialog =
        MaterialAlertDialogBuilder(activity)
            .setMessage(message)
            .setCancelable(false)
            .show()

    /**
     * Root if the app has it or is granted it now, else Shizuku if it runs (asking for its
     * permission when needed), else NONE. [allowShizuku] false: root or NONE.
     */
    fun acquireAccess(allowShizuku: Boolean, onResult: (PrivilegedCommand.Via) -> Unit) {
        activity.lifecycleScope.launch(Dispatchers.IO) {
            val root = runCatching {
                if (Shell.isAppGrantedRoot() != true) {
                    // A shell cached without root would never ask again: let libsu try su anew.
                    Shell.getCachedShell()?.let { if (!it.isRoot) it.close() }
                    LibSuFileServiceLauncher.initBuilder()
                    Shell.cmd("id").exec()
                }
                Shell.isAppGrantedRoot() == true
            }.getOrDefault(false)
            withContext(Dispatchers.Main) {
                when {
                    root -> onResult(PrivilegedCommand.Via.ROOT)
                    !allowShizuku -> onResult(PrivilegedCommand.Via.NONE)
                    ShizukuManager.ready() -> onResult(PrivilegedCommand.Via.SHIZUKU)
                    ShizukuManager.isAvailable() -> ShizukuManager.requestPermission(activity) { granted ->
                        onResult(if (granted) PrivilegedCommand.Via.SHIZUKU else PrivilegedCommand.Via.NONE)
                    }
                    else -> onResult(PrivilegedCommand.Via.NONE)
                }
            }
        }
    }

    fun showNeedsAccess() {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_backup_failed)
            .setMessage(R.string.om_backup_needs_access)
            .setPositiveButton(android.R.string.ok, null)
            .apply {
                if (ShizukuManager.isInstalled(activity)) {
                    setNeutralButton(R.string.action_open_shizuku) { _, _ -> ShizukuManager.openShizukuApp(activity) }
                }
            }
            .show()
    }

    /** The backups of an app, to restore or delete one. */
    fun showBackups(packageName: String, label: String) {
        activity.lifecycleScope.launch(Dispatchers.IO) {
            val backups = AppBackupManager.list(activity, packageName)
            withContext(Dispatchers.Main) {
                when (backups.size) {
                    0 -> Toast.makeText(activity, R.string.om_backup_none, Toast.LENGTH_SHORT).show()
                    1 -> chooseAction(backups.first())
                    else -> MaterialAlertDialogBuilder(activity)
                        .setTitle(activity.getString(R.string.om_backup_list_title, label))
                        .setItems(backups.map { describe(it) }.toTypedArray()) { _, which -> chooseAction(backups[which]) }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
        }
    }

    private fun describe(backup: AppBackupManager.Backup): String = buildString {
        append(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(backup.date)))
        append("\nv").append(backup.versionName).append(" · ")
        append(Formatter.formatShortFileSize(activity, backup.sizeBytes))
        if (backup.format == AppBackupScripts.Format.ROM_SHIFTER) append(" · ROM-Shifter")
    }

    /**
     * What the restore will do, said before doing it: install the app when it is missing, and with
     * another version installed, which of the two stays.
     */
    private fun chooseAction(backup: AppBackupManager.Backup) {
        val installed = installedInfo(activity, backup.packageName)
        val installedCode = installed?.longVersionCodeCompat ?: 0L
        val otherVersion = installed != null && backup.versionCode > 0 && backup.versionCode != installedCode
        val text = buildString {
            append(describe(backup)).append("\n\n")
            append(
                when {
                    installed == null ->
                        activity.getString(R.string.om_backup_restore_missing, backup.label, backup.versionName)
                    otherVersion -> activity.getString(
                        R.string.om_backup_restore_versions, installed.versionName.orEmpty(), backup.versionName
                    )
                    else -> activity.getString(R.string.om_backup_restore_confirm, backup.label)
                }
            )
            if (!backup.hasPrivateData) append("\n\n").append(activity.getString(R.string.om_backup_no_private_data))
        }
        val density = activity.resources.displayMetrics.density
        val side = (24 * density).toInt()
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, (12 * density).toInt(), side, 0)
        }
        content.addView(TextView(activity).apply { this.text = text })
        var useBackupVersion: MaterialRadioButton? = null
        if (otherVersion) {
            val group = android.widget.RadioGroup(activity).apply { setPadding(0, (8 * density).toInt(), 0, 0) }
            val keep = MaterialRadioButton(activity).apply {
                id = View.generateViewId()
                this.text = activity.getString(R.string.om_backup_keep_installed, installed!!.versionName.orEmpty())
            }
            val replace = MaterialRadioButton(activity).apply {
                id = View.generateViewId()
                this.text = activity.getString(R.string.om_backup_use_version, backup.versionName)
            }
            group.addView(keep)
            group.addView(replace)
            // An app reads the data of an older version (it updates it), rarely that of a newer one.
            group.check(if (backup.versionCode > installedCode) replace.id else keep.id)
            content.addView(group)
            if (backup.versionCode > installedCode) {
                content.addView(TextView(activity).apply { setText(R.string.om_backup_newer_data) })
            }
            useBackupVersion = replace
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.om_backup_restore) + ": " + backup.label)
            .setView(android.widget.ScrollView(activity).apply { addView(content) })
            .setPositiveButton(R.string.om_backup_restore) { _, _ ->
                val mode = if (useBackupVersion?.isChecked == true) {
                    AppBackupScripts.Mode.BACKUP_VERSION
                } else {
                    AppBackupScripts.Mode.KEEP_INSTALLED
                }
                restore(listOf(backup), mode)
            }
            .setNeutralButton(R.string.delete) { _, _ -> confirmDelete(listOf(backup)) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun confirmDelete(backups: List<AppBackupManager.Backup>) {
        val names = backups.map { it.label }.distinct().joinToString("\n") { "• $it" }
        MaterialAlertDialogBuilder(activity)
            .setMessage(activity.getString(R.string.om_backup_delete_confirm, backups.size, names))
            .setPositiveButton(R.string.delete) { _, _ ->
                activity.lifecycleScope.launch(Dispatchers.IO) {
                    backups.forEach { AppBackupManager.delete(it) }
                    withContext(Dispatchers.Main) { onChanged() }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Restores each of [backups] in turn; the app itself cannot be one of them. */
    fun restore(backups: List<AppBackupManager.Backup>, mode: AppBackupScripts.Mode) {
        val others = backups.filter { it.packageName != BuildConfig.APPLICATION_ID }
        if (others.isEmpty()) {
            message(null, activity.getString(R.string.om_backup_restore_self))
            return
        }
        acquireAccess(allowShizuku = false) { via ->
            if (via != PrivilegedCommand.Via.ROOT) {
                message(null, activity.getString(R.string.om_backup_restore_needs_root))
                return@acquireAccess
            }
            val progress = progressDialog(activity.getString(R.string.om_backup_restoring))
            activity.lifecycleScope.launch(Dispatchers.IO) {
                val results = others.mapIndexed { index, backup ->
                    withContext(Dispatchers.Main) {
                        progress.setMessage(step(R.string.om_backup_restoring, index, others.size, backup.label))
                    }
                    backup to AppBackupManager.restore(activity.applicationContext, backup, mode)
                }
                withContext(Dispatchers.Main) {
                    progress.dismiss()
                    showResults(results)
                    onChanged()
                }
            }
        }
    }

    fun step(messageRes: Int, index: Int, total: Int, label: String): String =
        activity.getString(messageRes) + "\n" + (if (total > 1) "${index + 1}/$total · " else "") + label

    private fun showResults(results: List<Pair<AppBackupManager.Backup, AppBackupManager.Result>>) {
        val many = results.size > 1
        // A new user id or ANDROID_ID is said, not hidden in a toast: sessions may close.
        val lines = results.mapNotNull { (backup, result) ->
            val text = if (result.isSuccess) {
                result.notes?.let { warnings(it) }.orEmpty().joinToString("\n\n").ifEmpty { null }
            } else {
                activity.getString(R.string.om_backup_restore_failed, result.message)
            }
            // Many apps: the ids of each would fill the screen; only the failures are listed.
            when {
                text == null -> null
                !many -> text
                result.isSuccess -> null
                else -> "• ${backup.label}: ${result.message}"
            }
        }
        val done = results.count { it.second.isSuccess }
        val title = when {
            many -> activity.getString(R.string.om_backup_batch_restored, done, results.size)
            done == 1 -> activity.getString(R.string.om_backup_restored)
            else -> results.first().first.label
        }
        if (lines.isEmpty()) {
            Toast.makeText(activity, title, Toast.LENGTH_LONG).show()
        } else {
            message(title, lines.joinToString("\n"))
        }
    }

    private fun warnings(notes: AppBackupScripts.RestoreNotes): List<String> = buildList {
        if (notes.uidChanged) {
            add(activity.getString(R.string.om_backup_restore_new_uid, notes.oldUid.toString(), notes.newUid.toString()))
        }
        notes.ssaidChangedFrom?.let { add(activity.getString(R.string.om_backup_restore_ssaid_changed, it)) }
    }

    fun message(title: String?, text: String) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    companion object {
        /** The app as installed for this user, or null. */
        fun installedInfo(context: Context, packageName: String): PackageInfo? =
            runCatching { context.packageManager.getPackageInfo(packageName, 0) }.getOrNull()
    }
}
