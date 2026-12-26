/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.extensions

import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.getSystemService
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.linux.OmToolUi
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.terminal.TerminalActivity
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import java.io.File

/** Runs the actions of the plugins on a file or folder, asking first for what they need. */
object OmPluginActionUi {
    fun title(context: Context, manifest: OmPluginManifest, action: OmPluginAction): String =
        OmBundledPlugins.actionTitle(context, manifest, action)

    /** The row of [manifest] in the menu of a file or folder. */
    fun menuTitle(context: Context, manifest: OmPluginManifest, actions: List<OmPluginAction>): String {
        val action = actions.singleOrNull() ?: return manifest.name + "…"
        // The programs of a terminal say their name, that is what they are known by.
        val isNamed = manifest.tool == null || manifest.translations.values.any { "action.${action.id}" in it }
        return if (isNamed) "${title(context, manifest, action)} · ${manifest.name}"
        else context.getString(R.string.om_tool_open_in_format, manifest.name)
    }

    /** Runs the only one of [actions], or the one the user picks. */
    fun choose(activity: AppCompatActivity, manifest: OmPluginManifest, actions: List<OmPluginAction>, path: String) {
        actions.singleOrNull()?.let { return run(activity, manifest, it, path) }
        MaterialAlertDialogBuilder(activity)
            .setTitle(manifest.name)
            .setItems(actions.map { title(activity, manifest, it) }.toTypedArray()) { _, which ->
                run(activity, manifest, actions[which], path)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun run(activity: AppCompatActivity, manifest: OmPluginManifest, action: OmPluginAction, path: String) {
        if (manifest.tool != null && action.type == OmActionType.FOLDER_ACTION) {
            OmToolUi.open(activity, manifest, path, isFolderChosen = true, action = action)
            return
        }
        val start = { ask(activity, manifest, action) { start(activity, manifest, action, path, it) } }
        if (manifest.tool != null) OmToolUi.runOnFile(activity, manifest, path, start) else start()
    }

    private fun start(
        activity: AppCompatActivity, manifest: OmPluginManifest, action: OmPluginAction, path: String, inputs: Map<String, String>
    ) {
        runCatching {
            val settings = OmPluginManager.settingsFor(manifest.id)
            val (command, cwd) = OmActionExecutor.buildTerminalInvocation(action, path, settings, inputs)
            val forceRoot = settings["use_root"]?.equals("true", ignoreCase = true)
            activity.startActivity(
                if (manifest.tool != null) {
                    TerminalActivity.createIntent(
                        activity, path = cwd, command = command, forceRoot = false, forceTermex = false,
                        title = "${manifest.name} · ${File(path).name}"
                    )
                } else {
                    TerminalActivity.createIntent(
                        activity, path = cwd, command = command, forceRoot = if (forceRoot == true) true else null
                    )
                }
            )
        }.onFailure { Toast.makeText(activity, it.message ?: it.toString(), Toast.LENGTH_SHORT).show() }
    }

    /** Calls [onReady] with the inputs of [action], at once if it has none. The last answers are offered again. */
    fun ask(
        activity: AppCompatActivity, manifest: OmPluginManifest, action: OmPluginAction, onReady: (Map<String, String>) -> Unit
    ) {
        if (action.inputs.isEmpty()) return onReady(emptyMap())
        val palette = OpenManagerPalette.from(activity)
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
        val saved = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        fun savedKey(input: OmPluginSetting) = "${manifest.id}/${action.id}/${input.key}"
        val form = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        val readers = LinkedHashMap<OmPluginSetting, () -> String>()
        val fields = HashMap<OmPluginSetting, EditText>()
        for (input in action.inputs) {
            val last = saved.getString(savedKey(input), null) ?: input.defaultValue
            val title = OmToolUi.settingTitle(activity, manifest, input)
            if (input.type == OmSettingType.BOOL) {
                val switch = SwitchCompat(activity).apply {
                    text = title
                    textSize = 15f
                    setTextColor(palette.textPrimary)
                    minHeight = dp(48)
                    isChecked = last.equals("true", ignoreCase = true)
                }
                form.addView(switch, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                readers[input] = { switch.isChecked.toString() }
                continue
            }
            form.addView(TextView(activity).apply {
                text = title
                textSize = 14f
                setTextColor(palette.accentColor)
                setPadding(0, dp(12), 0, dp(2))
            })
            if (input.type == OmSettingType.SELECT) {
                val group = RadioGroup(activity)
                val options = HashMap<Int, String>()
                for (option in input.options) {
                    val button = RadioButton(activity).apply {
                        id = View.generateViewId()
                        text = OmBundledPlugins.optionLabel(activity, manifest, input.key, option) ?: option
                        textSize = 15f
                        setTextColor(palette.textPrimary)
                        minHeight = dp(44)
                    }
                    options[button.id] = option
                    group.addView(button, RadioGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    if (option == last) group.check(button.id)
                }
                if (group.checkedRadioButtonId == View.NO_ID) group.check(group.getChildAt(0).id)
                form.addView(group)
                readers[input] = { options.getValue(group.checkedRadioButtonId) }
            } else {
                val isLink = input.type == OmSettingType.LINK
                val field = EditText(activity).apply {
                    setText(if (isLink) copiedLink(activity) else if (isOfOneTime(input)) "" else last)
                    setSingleLine(true)
                    textSize = 15f
                    setTextColor(palette.textPrimary)
                    setHintTextColor(palette.textSecondary)
                    hint = OmToolUi.settingDescription(activity, manifest, input)
                    inputType = when {
                        isLink -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                        input.type == OmSettingType.INT -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
                        else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    }
                    minHeight = dp(48)
                }
                if (input.type == OmSettingType.FILE) {
                    form.addView(LinearLayout(activity).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        addView(OmToolUi.pill(activity, palette, activity.getString(R.string.om_tool_choose), false) {
                            chooseFile(activity) { field.setText(it) }
                        })
                    })
                } else {
                    form.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                fields[input] = field
                readers[input] = { field.text.toString().trim() }
            }
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(title(activity, manifest, action))
            .setView(ScrollView(activity).apply { addView(form) })
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        // Set here so that something missing keeps the dialog open.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val values = readers.mapValues { it.value() }
            val wrong = values.entries.firstOrNull { (input, value) ->
                value.any { it.isISOControl() } || input.type == OmSettingType.LINK && !isLink(value)
            }
            if (wrong != null) {
                fields[wrong.key]?.apply {
                    error = activity.getString(R.string.om_plugin_input_link)
                    requestFocus()
                }
                return@setOnClickListener
            }
            saved.edit().apply {
                for ((input, value) in values) if (!isOfOneTime(input)) putString(savedKey(input), value)
            }.apply()
            dialog.dismiss()
            onReady(values.mapKeys { it.key.key })
        }
    }

    /** An address or a file is not offered again: it says what the user looks at. */
    private fun isOfOneTime(input: OmPluginSetting): Boolean = input.type == OmSettingType.LINK || input.type == OmSettingType.FILE

    private fun chooseFile(activity: AppCompatActivity, onChosen: (String) -> Unit) {
        var picker: ActivityResultLauncher<List<MimeType>>? = null
        picker = activity.activityResultRegistry.register("om_plugin_file", FileListActivity.OpenFileContract()) { path ->
            picker?.unregister()
            if (path != null && path.isLinuxPath) onChosen(path.toFile().path)
        }
        picker.launch(listOf(MimeType.ANY))
    }

    internal fun isLink(text: String): Boolean =
        (text.startsWith("https://") || text.startsWith("http://")) && text.length in 10..4_000 &&
            text.none { it.isWhitespace() || it.isISOControl() }

    private fun copiedLink(context: Context): String = runCatching {
        context.getSystemService<ClipboardManager>()?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
    }.getOrNull()?.takeIf(::isLink).orEmpty()

    private const val PREFERENCES = "om_plugin_inputs"
}
