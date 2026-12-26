/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.linux

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Environment
import android.text.InputType
import android.text.TextUtils
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.cloud.OmCloudActivity
import me.zhanghai.android.files.extensions.OmActionExecutor
import me.zhanghai.android.files.extensions.OmActionType
import me.zhanghai.android.files.extensions.OmBundledPlugins
import me.zhanghai.android.files.extensions.OmIconTile
import me.zhanghai.android.files.extensions.OmMediaCache
import me.zhanghai.android.files.extensions.OmPluginAction
import me.zhanghai.android.files.extensions.OmPluginActionUi
import me.zhanghai.android.files.extensions.OmPluginCode
import me.zhanghai.android.files.extensions.OmPluginManager
import me.zhanghai.android.files.extensions.OmPluginManifest
import me.zhanghai.android.files.extensions.OmPluginScreenActivity
import me.zhanghai.android.files.extensions.OmPluginSetting
import me.zhanghai.android.files.extensions.OmTool
import me.zhanghai.android.files.extensions.textFor
import me.zhanghai.android.files.proxycheck.ProxyCheckActivity
import me.zhanghai.android.files.terminal.ScriptExecutionManager
import me.zhanghai.android.files.terminal.TerminalActivity
import me.zhanghai.android.files.terminal.TerminalStatus
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.util.escapeShellArg
import me.zhanghai.android.files.voices.OmVoicesActivity
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Everything the user sees of the plugins' programs: installing, opening, packages, side bar. */
object OmToolUi {
    const val SETTING_START_DIR = "start_dir"
    /** Of a [OmTool.SYSTEM]: off, it only sees its own folder. */
    const val SETTING_ALL_STORAGE = "all_storage"

    /** The folder open in the active panel, for the screens that are not the explorer. */
    @Volatile
    var panelFolder: String? = null

    private fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun Context.toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    /** The action that opens the program in a folder, if it has one (a package manager has not). */
    fun folderAction(manifest: OmPluginManifest): OmPluginAction? =
        manifest.actions.firstOrNull { it.type == OmActionType.FOLDER_ACTION }

    /** It has something to open: a session in a folder, or a screen of its own. */
    fun canOpen(manifest: OmPluginManifest): Boolean = OmPluginCode.hasScreen(manifest.code) ||
        manifest.tool != null && (folderAction(manifest) != null || manifest.tool.ui.isNotEmpty())

    /** It is only used from the menu of the files it works with: there is nothing to open. */
    fun isOnlyForFiles(manifest: OmPluginManifest): Boolean =
        manifest.tool != null && !canOpen(manifest) && manifest.tool.packageManager.isEmpty()

    /** The names of the settings that several tools share, in the phone's language. */
    fun settingTitle(context: Context, manifest: OmPluginManifest, setting: OmPluginSetting): String =
        SETTING_TEXTS[setting.key]?.takeIf { manifest.tool != null }?.let { context.getString(it.first) }
            ?: OmBundledPlugins.settingTitle(context, manifest.id, setting.key)
            ?: manifest.translations.textFor("setting.${setting.key}") ?: setting.title

    fun settingDescription(context: Context, manifest: OmPluginManifest, setting: OmPluginSetting): String =
        SETTING_TEXTS[setting.key]?.takeIf { manifest.tool != null }?.let { context.getString(it.second) }
            ?: OmBundledPlugins.settingDescription(context, manifest.id, setting.key)
            ?: manifest.translations.textFor("setting.${setting.key}.description") ?: setting.description

    private val SETTING_TEXTS = mapOf(
        SETTING_START_DIR to (R.string.om_tool_set_start_dir to R.string.om_tool_set_start_dir_desc),
        SETTING_ALL_STORAGE to (R.string.om_tool_set_storage to R.string.om_tool_set_storage_desc),
        "model" to (R.string.om_tool_set_model to R.string.om_tool_set_model_desc),
        "continue_last" to (R.string.om_tool_set_continue to R.string.om_tool_set_continue_desc),
        "auto_approve" to (R.string.om_tool_set_auto to R.string.om_tool_set_auto_desc),
        "extra_args" to (R.string.om_tool_set_args to R.string.om_tool_set_args_desc)
    )

    // region Opening

    /**
     * Opens the program, or offers to install it first. [folder]: where the user is; the folder of
     * its settings wins unless [isFolderChosen].
     */
    fun open(
        activity: AppCompatActivity, manifest: OmPluginManifest, folder: String?, isFolderChosen: Boolean = false,
        action: OmPluginAction? = folderAction(manifest)
    ) {
        if (!OmTools.isReady(activity, manifest)) {
            confirmInstall(activity, manifest) { open(activity, manifest, folder, isFolderChosen, action) }
            return
        }
        if (OmPluginCode.hasScreen(manifest.code)) {
            activity.startActivity(OmPluginScreenActivity.createIntent(activity, manifest.id))
            return
        }
        val screen = when (manifest.tool?.ui) {
            OmTool.UI_PROXY_CHECK -> ProxyCheckActivity.createIntent(activity, manifest.id)
            OmTool.UI_CLOUD -> OmCloudActivity.createIntent(activity)
            OmTool.UI_VOICES -> OmVoicesActivity.createIntent(activity)
            else -> null
        }
        if (screen != null) {
            activity.startActivity(screen)
            return
        }
        if (action == null) {
            if (manifest.tool?.packageManager == OmTool.PACKAGE_MANAGER_UV) showPackages(activity, manifest)
            else if (isOnlyForFiles(manifest)) showHowToUse(activity, manifest)
            return
        }
        if (manifest.tool?.isSystem == true && !OmLinux.isAccessChosen(activity, manifest.id)) {
            askAccess(activity, manifest) { open(activity, manifest, folder, isFolderChosen, action) }
            return
        }
        val settings = OmPluginManager.settingsFor(manifest.id)
        val own = settings[SETTING_START_DIR]?.takeIf { it.isNotBlank() && !isFolderChosen }
        val target = systemFolder(activity, manifest, folder.takeIf { isFolderChosen }) ?: sequenceOf(own, folder ?: panelFolder, @Suppress("DEPRECATION") Environment.getExternalStorageDirectory().path)
            .filterNotNull().firstOrNull { it != "/" && File(it).isDirectory } ?: "/"
        if (own != null && target != own) activity.toast(activity.getString(R.string.om_tool_folder_missing_format, own))
        OmPluginActionUi.ask(activity, manifest, action) { start(activity, manifest, action, target, settings, it) }
    }

    private fun showHowToUse(activity: AppCompatActivity, manifest: OmPluginManifest) {
        val actions = manifest.actions.filter { it.type == OmActionType.FILE_ACTION }.joinToString("\n\n") { action ->
            val extensions = action.extensions.take(14).joinToString(", ") + if (action.extensions.size > 14) "…" else ""
            "• " + OmPluginActionUi.title(activity, manifest, action) + if (extensions.isEmpty()) "" else "\n$extensions"
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(manifest.name)
            .setMessage(activity.getString(R.string.om_tool_how_text) + "\n\n" + actions)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private fun start(
        activity: AppCompatActivity, manifest: OmPluginManifest, action: OmPluginAction, target: String,
        settings: Map<String, String>, inputs: Map<String, String>
    ) {
        runCatching {
            val (run, cwd) = OmActionExecutor.buildTerminalInvocation(action, target, settings, inputs)
            // They take a couple of seconds to draw their screen.
            val opening = TerminalStatus.format(
                TerminalStatus.Mark.INFO, activity.getString(R.string.om_tool_opening_format, manifest.name)
            ).trimEnd()
            val command = "echo ${opening.escapeShellArg()}; $run"
            // One session per folder: the one that is still open is shown again.
            val running = ScriptExecutionManager.sessions.lastOrNull {
                it.isRunning && it.command == command && it.scriptPath == cwd
            }
            if (running != null) {
                ScriptExecutionManager.focus(running)
                activity.startActivity(TerminalActivity.createIntent(activity))
            } else {
                activity.startActivity(
                    TerminalActivity.createIntent(
                        activity, path = cwd, command = command, forceRoot = false, forceTermex = false, title = manifest.name
                    )
                )
            }
        }.onFailure { activity.toast(it.message ?: it.toString()) }
    }

    /** Where a Linux with its own folder opens: in it, or in [chosen] if it can see it. Null for the rest. */
    private fun systemFolder(activity: AppCompatActivity, manifest: OmPluginManifest, chosen: String?): String? {
        if (manifest.tool?.isSystem != true) return null
        if (chosen != null) {
            if (canSee(activity, manifest, chosen)) return chosen
            activity.toast(activity.getString(R.string.om_tool_access_outside_format, manifest.name, ownFolder(manifest)))
        }
        return ownFolder(manifest).also { File(it).mkdirs() }
    }

    /** The same as in native/om-box, applets/linux.rs. */
    private fun ownFolder(manifest: OmPluginManifest): String = "/storage/emulated/0/OM2/${manifest.tool!!.folder}"

    private fun canSee(context: Context, manifest: OmPluginManifest, path: String): Boolean =
        manifest.tool?.isSystem != true || OmLinux.hasAllStorage(context, manifest.id) ||
            runCatching { File(path).canonicalFile.startsWith(File(ownFolder(manifest)).canonicalFile) }.getOrDefault(false)

    /** Runs [run], an action on the file [path], once the program is installed and if it can see the file. */
    fun runOnFile(activity: AppCompatActivity, manifest: OmPluginManifest, path: String, run: () -> Unit) {
        if (!OmTools.isReady(activity, manifest)) {
            confirmInstall(activity, manifest) { runOnFile(activity, manifest, path, run) }
        } else if (manifest.tool?.isSystem == true && !OmLinux.isAccessChosen(activity, manifest.id)) {
            askAccess(activity, manifest) { runOnFile(activity, manifest, path, run) }
        } else if (!canSee(activity, manifest, path)) {
            activity.toast(activity.getString(R.string.om_tool_access_outside_format, manifest.name, ownFolder(manifest)))
        } else {
            run()
        }
    }

    /** Asked once: later it is one of the plugin's settings. Closing it protects the files. */
    private fun askAccess(activity: AppCompatActivity, manifest: OmPluginManifest, onChosen: () -> Unit) {
        fun choose(isAll: Boolean) {
            OmPluginManager.saveSettings(
                activity, manifest.id, OmPluginManager.settingsFor(manifest.id) + (SETTING_ALL_STORAGE to isAll.toString())
            )
            OmLinux.writeAccess(activity, manifest.id, isAll)
            // Without its answer it would be asked for ever.
            if (OmLinux.isAccessChosen(activity, manifest.id)) onChosen()
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_tool_access_title)
            .setMessage(activity.getString(R.string.om_tool_access_text_format, manifest.name, ownFolder(manifest)))
            .setPositiveButton(R.string.om_tool_access_folder) { _, _ -> choose(false) }
            .setNegativeButton(R.string.om_tool_access_all) { _, _ -> choose(true) }
            .setOnCancelListener { choose(false) }
            .show()
    }

    // endregion

    // region Installing

    fun confirmInstall(activity: AppCompatActivity, manifest: OmPluginManifest, onReady: () -> Unit) {
        val tool = manifest.tool ?: return
        if (OmTools.progress.value[manifest.id]?.isRunning == true) {
            showProgress(activity, manifest, onReady)
            return
        }
        if (!OmTools.isSupported(activity, tool.abis)) {
            MaterialAlertDialogBuilder(activity).setTitle(manifest.name).setMessage(R.string.om_tool_unsupported)
                .setPositiveButton(R.string.close, null).show()
            return
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(manifest.name)
            .setMessage(
                OmTools.sizeToInstall(activity, manifest)?.let {
                    activity.getString(
                        R.string.om_tool_first_time_size_format, manifest.name,
                        Formatter.formatShortFileSize(activity, it.downloadBytes),
                        Formatter.formatShortFileSize(activity, it.installedBytes)
                    )
                } ?: activity.getString(R.string.om_tool_first_time_format, manifest.name, tool.downloadMb)
            )
            .setPositiveButton(R.string.install) { _, _ -> installNow(activity, manifest, onReady) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Also updates: the program's own installer brings the newest version. */
    fun installNow(activity: AppCompatActivity, manifest: OmPluginManifest, onReady: () -> Unit) {
        OmTools.install(activity, manifest)
        showProgress(activity, manifest, onReady)
    }

    /** The screens with the progress of an installation, by plugin. */
    private val watchers = ConcurrentHashMap<String, Lifecycle>()

    /** Whether the user is seeing how the installation of the program goes. */
    fun isWatched(pluginId: String): Boolean = watchers[pluginId]?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true

    /** From its notification: how the installation goes or what went wrong, or the program once it is ready. */
    fun openEnded(activity: AppCompatActivity, manifest: OmPluginManifest, onReady: () -> Unit) {
        val progress = OmTools.progress.value[manifest.id]
        if (progress != null && !progress.isDone) showProgress(activity, manifest, onReady) else open(activity, manifest, null)
    }

    /** It goes on if this is closed, and a notification says when it ends. */
    private fun showProgress(activity: AppCompatActivity, manifest: OmPluginManifest, onReady: () -> Unit) {
        val palette = OpenManagerPalette.from(activity)
        val step = TextView(activity).apply {
            textSize = 15f
            setTextColor(palette.textPrimary)
        }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(palette.accentColor)
            indeterminateTintList = ColorStateList.valueOf(palette.accentColor)
        }
        val detail = TextView(activity).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            maxLines = 6
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(palette.textSecondary)
            setTextIsSelectable(true)
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(24), activity.dp(16), activity.dp(24), 0)
            addView(step)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(28)))
            addView(detail)
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(manifest.name)
            .setView(body)
            .setPositiveButton(R.string.om_tool_background, null)
            .setNegativeButton(android.R.string.cancel) { _, _ -> OmTools.cancel(manifest.id) }
            .create()
        // Back leaves it in the background too, but not a touch by accident.
        dialog.setCanceledOnTouchOutside(false)
        dialog.show()
        watchers[manifest.id] = activity.lifecycle
        val job = activity.lifecycleScope.launch {
            OmTools.progress.collect { all ->
                val progress = all[manifest.id]
                if (progress == null) {
                    dialog.dismiss()
                    return@collect
                }
                if (progress.isDone) {
                    dialog.dismiss()
                    activity.toast(progress.step)
                    onReady()
                    return@collect
                }
                bar.isVisible = progress.isRunning
                bar.isIndeterminate = progress.percent < 0
                if (progress.percent >= 0) bar.progress = progress.percent
                step.text = if (progress.error != null) activity.getString(R.string.om_tool_failed) else {
                    progress.step + if (progress.percent >= 0) " · ${progress.percent}%" else ""
                }
                detail.text = progress.error ?: progress.detail
                if (progress.error != null) {
                    // The same two buttons, now for what can be done after a failure.
                    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.apply {
                        setText(R.string.retry)
                        setOnClickListener {
                            dialog.dismiss()
                            installNow(activity, manifest, onReady)
                        }
                    }
                    dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setText(R.string.close)
                }
            }
        }
        dialog.setOnDismissListener {
            watchers.remove(manifest.id, activity.lifecycle)
            job.cancel()
        }
    }

    fun confirmRemove(activity: AppCompatActivity, manifest: OmPluginManifest, onRemoved: () -> Unit) {
        activity.lifecycleScope.launch {
            val size = Formatter.formatShortFileSize(activity, OmTools.size(activity, manifest))
            if (!activity.isUiAlive) return@launch
            val text = activity.getString(R.string.om_tool_remove_format, manifest.name, size) +
                if (OmTools.isLast(activity, manifest)) "\n\n" + activity.getString(R.string.om_tool_remove_last)
                else if (manifest.tool?.isSystem == true) {
                    "\n\n" + activity.getString(R.string.om_tool_remove_folder_format, ownFolder(manifest))
                } else ""
            MaterialAlertDialogBuilder(activity)
                .setTitle(manifest.name)
                .setMessage(text)
                .setPositiveButton(R.string.remove) { _, _ -> removeNow(activity, manifest, onRemoved) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun removeNow(activity: AppCompatActivity, manifest: OmPluginManifest, onRemoved: () -> Unit) {
        val waiting = MaterialAlertDialogBuilder(activity).setTitle(manifest.name).setMessage(R.string.om_tool_removing)
            .setCancelable(false).show()
        activity.lifecycleScope.launch {
            val result = runCatching { OmTools.remove(activity, manifest) }
            waiting.dismiss()
            (result.exceptionOrNull() as? CancellationException)?.let { throw it }
            // With something left the plugin stays, to try it again.
            result.onSuccess { onRemoved() }.onFailure { activity.toast(it.message ?: it.toString()) }
        }
    }

    // endregion

    // region Settings

    /** The first rows of the plugin's settings: version, space, update and, for Pip, its packages. */
    fun addStatus(activity: AppCompatActivity, manifest: OmPluginManifest, form: LinearLayout, dismiss: () -> Unit) {
        val palette = OpenManagerPalette.from(activity)
        val isReady = OmTools.isReady(activity, manifest)
        val status = TextView(activity).apply {
            textSize = 13f
            setTextColor(palette.textSecondary)
            setPadding(0, activity.dp(6), 0, activity.dp(8))
            text = if (isReady) activity.getString(R.string.om_tool_status_format, OmTools.version(activity, manifest.id), "…")
            else activity.getString(R.string.om_tool_not_installed)
        }
        form.addView(status)
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        fun button(label: Int, isMain: Boolean, onClick: () -> Unit) {
            row.addView(pill(activity, palette, activity.getString(label), isMain) {
                dismiss()
                onClick()
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (row.childCount > 0) marginStart = activity.dp(8)
            })
        }
        if (isReady) {
            activity.lifecycleScope.launch {
                val size = Formatter.formatShortFileSize(activity, OmTools.size(activity, manifest))
                status.text = activity.getString(R.string.om_tool_status_format, OmTools.version(activity, manifest.id), size)
                // Only offered when there is something to bring.
                when (OmTools.hasUpdate(activity, manifest)) {
                    true -> button(R.string.om_tool_update, true) { installNow(activity, manifest) {} }
                    false -> status.append(" · " + activity.getString(R.string.om_tool_newest))
                    null -> {}
                }
            }
        }
        if (!isReady) {
            button(R.string.install, true) { confirmInstall(activity, manifest) {} }
        } else {
            if (manifest.tool?.packageManager == OmTool.PACKAGE_MANAGER_UV) {
                button(R.string.om_pip_title, true) { showPackages(activity, manifest) }
            }
            if (manifest.tool?.isAndroid != true) button(R.string.om_tool_update, false) { installNow(activity, manifest) {} }
        }
        form.addView(row)
    }

    /** Offers what [OmPluginSetting.optionsCommand] prints as a list to choose from. */
    fun chooseOption(activity: AppCompatActivity, manifest: OmPluginManifest, setting: OmPluginSetting, onChosen: (String) -> Unit) {
        if (!OmTools.isReady(activity, manifest)) {
            confirmInstall(activity, manifest) { chooseOption(activity, manifest, setting, onChosen) }
            return
        }
        val title = settingTitle(activity, manifest, setting)
        var job: kotlinx.coroutines.Job? = null
        val waiting = MaterialAlertDialogBuilder(activity).setTitle(title).setMessage(R.string.om_tool_loading)
            .setNegativeButton(android.R.string.cancel, null).setOnDismissListener { job?.cancel() }.show()
        job = activity.lifecycleScope.launch {
            val result = runCatching { OmLinux.runTool(activity, setting.optionsCommand) }
            (result.exceptionOrNull() as? CancellationException)?.let { throw it }
            val options = result.getOrDefault("").lines().map { it.trim() }.filter { it.isNotEmpty() && ' ' !in it }.distinct()
            waiting.setOnDismissListener(null)
            waiting.dismiss()
            if (options.isEmpty()) {
                activity.toast(result.exceptionOrNull()?.message ?: activity.getString(R.string.om_tool_no_options))
                return@launch
            }
            val labels = listOf(activity.getString(R.string.om_tool_default)) + options
            MaterialAlertDialogBuilder(activity).setTitle(title)
                .setItems(labels.toTypedArray()) { _, which -> onChosen(if (which == 0) "" else options[which - 1]) }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
    }

    internal fun pill(context: Context, palette: OpenManagerPalette, label: String, isMain: Boolean, onClick: () -> Unit) =
        TextView(context).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = if (isMain) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setPadding(context.dp(14), context.dp(8), context.dp(14), context.dp(8))
            setTextColor(if (isMain) palette.onAccentColor else palette.textPrimary)
            background = GradientDrawable().apply {
                setColor(if (isMain) palette.accentColor else palette.screenBg)
                cornerRadius = context.dp(10).toFloat()
                if (!isMain) setStroke(1, palette.dividerLineColor)
            }
            setOnClickListener { onClick() }
        }

    // endregion

    // region Python packages

    private data class PythonPackage(val name: String, val version: String)

    /** Install, see and remove Python packages without typing a command. */
    fun showPackages(activity: AppCompatActivity, manifest: OmPluginManifest) {
        if (!OmTools.isReady(activity, manifest)) {
            confirmInstall(activity, manifest) { showPackages(activity, manifest) }
            return
        }
        val palette = OpenManagerPalette.from(activity)
        val input = EditText(activity).apply {
            setHint(R.string.om_pip_hint)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE
            textSize = 15f
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
        }
        val install = pill(activity, palette, activity.getString(R.string.install), true) {}
        val status = TextView(activity).apply {
            textSize = 12.5f
            setTextColor(palette.textSecondary)
            setPadding(0, activity.dp(6), 0, activity.dp(6))
            maxLines = 5
        }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(palette.accentColor)
        }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(20), activity.dp(8), activity.dp(20), 0)
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(install)
            })
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(12)))
            addView(status)
            addView(ScrollView(activity).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("${manifest.name} · ${activity.getString(R.string.om_pip_title)}")
            .setView(body)
            .setPositiveButton(R.string.close, null)
            .show()
        body.layoutParams = body.layoutParams.apply { height = (activity.resources.displayMetrics.heightPixels * 0.55).toInt() }

        var isBusy = false
        var work: (String?) -> Unit = {}
        fun show(packages: List<PythonPackage>) {
            list.removeAllViews()
            for (item in packages) {
                list.addView(LinearLayout(activity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(TextView(activity).apply {
                        text = "${item.name}  ${item.version}"
                        textSize = 14.5f
                        setTextColor(palette.textPrimary)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(ImageButton(activity).apply {
                        setImageResource(R.drawable.close_icon_white_24dp)
                        imageTintList = ColorStateList.valueOf(palette.textSecondary)
                        background = null
                        contentDescription = "${activity.getString(R.string.remove)} ${item.name}"
                        setOnClickListener {
                            if (isBusy) return@setOnClickListener
                            MaterialAlertDialogBuilder(activity).setTitle("${item.name} ${item.version}")
                                .setMessage(R.string.om_pip_remove)
                                .setPositiveButton(R.string.remove) { _, _ -> work("uv pip uninstall ${item.name}") }
                                .setNegativeButton(android.R.string.cancel, null).show()
                        }
                    }, LinearLayout.LayoutParams(activity.dp(44), activity.dp(44)))
                })
            }
        }
        // Null: only read the list. It goes on if the dialog is closed, but not without the screen.
        work = { command ->
            isBusy = true
            bar.isVisible = true
            install.alpha = 0.5f
            status.setText(if (command == null) R.string.om_tool_loading else R.string.om_pip_working)
            activity.lifecycleScope.launch {
                val done = if (command == null) Result.success("") else runCatching {
                    OmLinux.runScript(activity, command, manifest.tool!!.env) { line -> status.post { status.text = line } }
                }
                (done.exceptionOrNull() as? CancellationException)?.let { throw it }
                val packages = runCatching {
                    // One line, but uv may print a warning before it.
                    OmLinux.runScript(activity, "uv pip list --format json", manifest.tool!!.env)
                        .lines().last { it.startsWith("[") }.let { parsePackages(it) }
                }
                (packages.exceptionOrNull() as? CancellationException)?.let { throw it }
                packages.onSuccess { show(it) }
                val error = done.exceptionOrNull() ?: packages.exceptionOrNull()
                status.text = error?.message ?: activity.getString(R.string.om_pip_count_format, packages.getOrThrow().size)
                if (error == null && command != null) input.setText("")
                isBusy = false
                bar.isVisible = false
                install.alpha = 1f
            }
        }
        val start = {
            val names = input.text.toString().trim().split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
            when {
                isBusy || names.isEmpty() -> {}
                names.all { PACKAGE.matches(it) } -> work("uv pip install --upgrade ${names.joinToString(" ") { "'$it'" }}")
                else -> input.error = activity.getString(R.string.om_ext_api_check_field)
            }
        }
        install.setOnClickListener { start() }
        input.setOnEditorActionListener { _, _, _ ->
            start()
            true
        }
        work(null)
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    private fun parsePackages(json: String): List<PythonPackage> {
        val array = org.json.JSONArray(json)
        return List(array.length()) { i ->
            array.getJSONObject(i).let { PythonPackage(it.getString("name"), it.optString("version")) }
        }.filter { PACKAGE.matches(it.name) }
    }

    /** `requests`, `requests[socks]`, `numpy==2.1`, `flask>=3,<4` (without spaces). */
    internal val PACKAGE = Regex("^[A-Za-z0-9](?:[A-Za-z0-9._-]*)(?:\\[[A-Za-z0-9._,-]+\\])?(?:(?:[=<>!~]=|[<>])[A-Za-z0-9.*+!-]+)?$")

    // endregion

    // region Menus

    /** One row per installed program in the side bar, under Terminal; [folder]: the active panel's. */
    fun fillDrawer(activity: AppCompatActivity, container: LinearLayout, folder: () -> String?, onOpen: () -> Unit) {
        val tools = OmPluginManager.installedPlugins().filter { it.enabled && canOpen(it.manifest) }
            .map { it.manifest }.filter { OmTools.isReady(activity, it) }
        val palette = OpenManagerPalette.from(activity)
        // Called on every return to the screen: nothing to do when nothing changed.
        val state = tools.map { it.id to it.version } to palette
        if (container.tag == state) return
        container.tag = state
        container.removeAllViews()
        container.isVisible = tools.isNotEmpty()
        for (manifest in tools) {
            container.addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(activity.dp(16), 0, activity.dp(16), 0)
                val ripple = TypedValue()
                activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
                setBackgroundResource(ripple.resourceId)
                addView(icon(activity, manifest), LinearLayout.LayoutParams(activity.dp(36), activity.dp(36)))
                addView(TextView(activity).apply {
                    text = manifest.name
                    textSize = 14.5f
                    // White like the rows of the layout: the side bar recolors them for the theme.
                    setTextColor(Color.WHITE)
                    setSingleLine()
                    ellipsize = TextUtils.TruncateAt.END
                    setPaddingRelative(activity.dp(14), 0, 0, 0)
                })
                setOnClickListener {
                    onOpen()
                    open(activity, manifest, folder())
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(44)))
        }
    }

    /** The plugin's own icon in a round badge like the ones of the side bar. */
    fun icon(context: Context, manifest: OmPluginManifest, sizeDp: Int = 36): ImageView = ImageView(context).apply {
        val palette = OpenManagerPalette.from(context)
        val bitmap = OmPluginManager.localIconFile(context, manifest.id)?.let { OmMediaCache.loadLocal(it, context.dp(72)) }
        scaleType = ImageView.ScaleType.CENTER_CROP
        clipToOutline = true
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette.drawerCircleBg)
        }
        if (bitmap != null) {
            setImageBitmap(bitmap)
            val inset = context.dp(if (OmIconTile.hasNoBackground(bitmap)) sizeDp / 6 else 0)
            setPadding(inset, inset, inset, inset)
        } else {
            setImageResource(R.drawable.terminal_icon_white_24dp)
            imageTintList = ColorStateList.valueOf(palette.drawerIconTint)
            val inset = context.dp(sizeDp / 5)
            setPadding(inset, inset, inset, inset)
        }
    }

    // endregion
}
