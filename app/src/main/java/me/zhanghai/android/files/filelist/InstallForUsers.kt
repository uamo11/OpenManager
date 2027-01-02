/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.provider.root.ShizukuShell
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.ui.runWithProgressDialog
import me.zhanghai.android.files.ui.showSafeDialog

/**
 * Installs an APK for the users of Android that are chosen: work profile, second space, cloned apps
 * (#89). Every other way to install it does so only for the one that OpenManager runs for.
 */
object InstallForUsers {
    class User(val id: Int, val name: String)

    private val USER_INFO = Regex("""UserInfo\{(\d+):(.*):[0-9a-fA-F]+\}""")

    /** What `pm list users` says. */
    fun parseUsers(output: String): List<User> =
        USER_INFO.findAll(output).mapNotNull { match ->
            match.groupValues[1].toIntOrNull()?.let { User(it, match.groupValues[2]) }
        }.distinctBy { it.id }.toList()

    private fun usesRoot(): Boolean =
        ApkInstallHelper.preferredInstaller() == ApkInstallHelper.Installer.ROOT ||
            !ApkInstallHelper.isShizukuAvailable()

    private suspend fun findUsers(isRoot: Boolean): List<User> = withContext(Dispatchers.IO) {
        runCatching {
            val command = "pm list users"
            if (isRoot) Shell.cmd(command).exec().out.joinToString("\n") else ShizukuShell.exec(command, 20).out
        }.map(::parseUsers).getOrDefault(emptyList())
    }

    fun show(activity: FragmentActivity, file: FileItem) {
        activity.lifecycleScope.launch {
            val isRoot = withContext(Dispatchers.IO) { usesRoot() }
            val users = findUsers(isRoot)
            if (!activity.isUiAlive) return@launch
            if (users.isEmpty()) {
                Toast.makeText(activity, R.string.om_install_users_unknown, Toast.LENGTH_LONG).show()
                return@launch
            }
            val checked = BooleanArray(users.size) { users[it].id == ApkInstallHelper.currentUser() }
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.om_install_users_title)
                .setMultiChoiceItems(users.map { label(activity, it) }.toTypedArray(), checked) { _, which, isChecked ->
                    checked[which] = isChecked
                }
                .setPositiveButton(R.string.install) { _, _ ->
                    install(activity, file, users.filterIndexed { index, _ -> checked[index] }, isRoot)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun label(context: Context, user: User): String {
        val name = "${user.name} (${user.id})"
        return if (user.id == ApkInstallHelper.currentUser()) {
            context.getString(R.string.om_install_users_this_format, name)
        } else {
            name
        }
    }

    private fun install(activity: FragmentActivity, file: FileItem, users: List<User>, isRoot: Boolean) {
        if (users.isEmpty()) return
        activity.runWithProgressDialog(
            title = activity.getString(R.string.install), initialMessage = file.name
        ) { updateMessage ->
            val failures = mutableListOf<String>()
            for (user in users) {
                updateMessage("${file.name}\n${label(activity, user)}")
                val (isDone, message) = if (isRoot) {
                    ApkInstallHelper.installWithRoot(activity, file, user.id)
                } else {
                    ApkInstallHelper.installWithShizuku(activity, file, user.id)
                }
                if (!isDone) failures += "${label(activity, user)}: $message"
            }
            if (!activity.isUiAlive) return@runWithProgressDialog
            if (failures.isEmpty()) {
                Toast.makeText(activity, R.string.om_install_success, Toast.LENGTH_LONG).show()
            } else {
                activity.showSafeDialog {
                    setTitle(R.string.error)
                    setMessage(failures.joinToString("\n\n"))
                    setPositiveButton(android.R.string.ok, null)
                }
            }
        }
    }
}
