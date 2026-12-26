/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.cloud

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.linux.OmToolScreen
import me.zhanghai.android.files.terminal.TerminalActivity
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.startActivitySafe

/** The screen of the Cloud Drives plugin: the accounts, and adding one. */
class OmCloudActivity : OmToolScreen() {
    /** What has to be typed: the title, whether it is hidden and whether it can be left empty. */
    private class Field(val key: String, val title: Int, val isSecret: Boolean = false, val isOptional: Boolean = false)

    private class Service(
        val type: String, val title: String, val fields: List<Field> = emptyList(), val note: Int = 0, val help: String = "",
        val options: Map<String, String> = emptyMap()
    )

    private var accounts: List<OmCloudAccount> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        add(ProgressBar(this))
    }

    override fun onStart() {
        super.onStart()
        // Also when coming back from the terminal, where accounts can be added too.
        load()
    }

    private fun load() {
        lifecycleScope.launch {
            try {
                accounts = OmCloud.accounts(this@OmCloudActivity)
                render(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                render(e.message ?: e.toString())
            }
        }
    }

    private fun render(error: String?) {
        content.removeAllViews()
        add(card(text(getString(R.string.om_cloud_intro))))
        if (error != null) add(card(text(error, color = palette.textPrimary)))
        for (account in accounts) {
            val title = SERVICES.firstOrNull { it.type == account.type }?.title ?: account.type
            add(entry(
                account.name, title.takeIf { it != account.name }.orEmpty(),
                button(R.string.om_action_open, true) { open(account) },
                button(R.string.remove) { confirmRemove(account) }
            ))
        }
        add(button(R.string.om_cloud_add, accounts.isEmpty()) { chooseService() }.apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
        })
    }

    private fun open(account: OmCloudAccount) {
        runCatching { OmCloud.storage(account.name).path }
            .onSuccess { startActivitySafe(FileListActivity.createViewIntent(it)) }
            .onFailure { toast(it.message ?: it.toString()) }
    }

    private fun confirmRemove(account: OmCloudAccount) {
        MaterialAlertDialogBuilder(this)
            .setTitle(account.name)
            .setMessage(R.string.om_cloud_remove_text)
            .setPositiveButton(R.string.remove) { _, _ ->
                lifecycleScope.launch {
                    runCatching { OmCloud.removeAccount(this@OmCloudActivity, account.name) }
                        .onFailure { if (it is CancellationException) throw it else toast(it.message ?: it.toString()) }
                    load()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun chooseService() {
        val titles = SERVICES.map { it.title } + getString(R.string.om_cloud_other)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_cloud_add)
            .setItems(titles.toTypedArray()) { _, which ->
                val service = SERVICES.getOrNull(which)
                if (service != null) askDetails(service) else startActivitySafe(
                    TerminalActivity.createIntent(this, command = "rclone config", forceRoot = false, forceTermex = false, title = "rclone")
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** `Dropbox`, `Dropbox 2`… */
    private fun freeName(title: String): String =
        (sequenceOf(title) + generateSequence(2) { it + 1 }.map { "$title $it" }).first { name -> accounts.none { it.name.equals(name, true) } }

    private fun askDetails(service: Service) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        fun field(title: Int, isSecret: Boolean, value: String = "") = EditText(this).apply {
            form.addView(text(getString(title), color = palette.accentColor).apply { setPadding(0, dp(10), 0, 0) })
            inputType = InputType.TYPE_CLASS_TEXT or
                if (isSecret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(value)
            textSize = 15f
            setTextColor(palette.textPrimary)
            // Neither the keyboard nor Android keep it.
            if (isSecret) isSaveEnabled = false
            form.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (service.note != 0) form.addView(text(getString(service.note)))
        val name = field(R.string.om_cloud_name, false, freeName(service.title))
        val fields = service.fields.associateWith { field(it.title, it.isSecret) }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(service.title)
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton(R.string.om_cloud_sign_in, null)
            .setNegativeButton(android.R.string.cancel, null)
            .apply { if (service.help.isNotEmpty()) setNeutralButton(R.string.om_cloud_help, null) }
            .show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            startActivitySafe(Uri.parse(service.help).createViewIntent())
        }
        // Set here so that something missing keeps the dialog open.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val chosen = name.text.toString().trim()
            val isTaken = accounts.any { it.name.equals(chosen, true) }
            val wrong = if (!OmCloud.isValidName(chosen) || isTaken) name
            else fields.entries.firstOrNull { !it.key.isOptional && it.value.text.isBlank() }?.value
            if (wrong != null) {
                wrong.error = getString(R.string.om_ext_api_check_field)
                wrong.requestFocus()
                return@setOnClickListener
            }
            dialog.dismiss()
            val typed = fields.entries.associate { (field, view) ->
                field.key to view.text.toString().let { if (field.isSecret) it else it.trim() }
            }
            signIn(OmCloudAccount(chosen, service.type), service.options + typed, service.fields.none { it.key == "pass" })
        }
    }

    private fun signIn(account: OmCloudAccount, options: Map<String, String>, isInBrowser: Boolean) {
        var link: String? = null
        val again = button(R.string.om_cloud_open_page) {
            link?.let { startActivitySafe(Uri.parse(it).createViewIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }.apply { isVisible = false }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(8))
            addView(text(getString(if (isInBrowser) R.string.om_cloud_in_browser else R.string.om_cloud_checking), 14f, palette.textPrimary))
            addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true })
            addView(again)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(account.name)
            .setView(body)
            .setCancelable(false)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        val job = lifecycleScope.launch {
            try {
                OmCloud.addAccount(this@OmCloudActivity, account, options) { url ->
                    runOnUiThread {
                        link = url
                        again.visibility = View.VISIBLE
                    }
                }
                if (!isUiAlive) return@launch
                OmCloud.storage(account.name)
                toast(getString(R.string.om_cloud_added_format, account.name))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isUiAlive) return@launch
                MaterialAlertDialogBuilder(this@OmCloudActivity)
                    .setTitle(R.string.om_cloud_failed)
                    .setMessage(e.message ?: e.toString())
                    .setPositiveButton(R.string.close, null)
                    .show()
            } finally {
                if (isUiAlive) dialog.dismiss()
            }
            load()
        }
        dialog.setOnDismissListener { job.cancel() }
    }

    companion object {
        // Names of services are the same in every language.
        private val SERVICES = listOf(
            Service("dropbox", "Dropbox"),
            Service("onedrive", "OneDrive"),
            Service(
                "drive", "Google Drive",
                listOf(Field("client_id", R.string.om_cloud_client_id), Field("client_secret", R.string.om_cloud_client_secret, isSecret = true)),
                R.string.om_cloud_drive_note, "https://rclone.org/drive/#making-your-own-client-id", mapOf("scope" to "drive")
            ),
            Service(
                "mega", "MEGA",
                listOf(
                    Field("user", R.string.om_cloud_email), Field("pass", R.string.om_cloud_password, isSecret = true),
                    Field("2fa", R.string.om_cloud_2fa, isOptional = true)
                ),
                R.string.om_cloud_mega_note
            ),
            Service("pcloud", "pCloud"),
            Service("box", "Box"),
            Service("yandex", "Yandex Disk")
        )

        fun createIntent(context: Context): Intent = Intent(context, OmCloudActivity::class.java)
    }
}
