/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.extensions

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.ChipGroup
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.filelist.OpenFileActivity
import me.zhanghai.android.files.linux.OmToolScreen
import me.zhanghai.android.files.linux.OmToolUi
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.util.startActivitySafe
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Draws the [PluginScreen] of a plugin that brings one. */
class OmPluginScreenActivity : OmToolScreen() {
    private var screen: PluginScreen? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OmPluginManager.initialize(this)
        val manifest = OmPluginManager.installedPlugins()
            .firstOrNull { it.manifest.id == intent.getStringExtra(EXTRA_PLUGIN) }?.manifest
        if (manifest == null) {
            finish()
            return
        }
        toolbar.title = manifest.name
        host.busy(getString(R.string.loading))
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { load(manifest) } }
            host.clear()
            result.onSuccess {
                screen = it
                it.open(host)
            }.onFailure { host.card(PluginScreen.BAD, getString(R.string.error), it.message ?: it.toString()) }
        }
    }

    private fun load(manifest: OmPluginManifest): PluginScreen {
        if (!OmPluginCode.isSupported) throw IOException(getString(R.string.om_plugin_code_android_7))
        val folder = OmExtensionStorage.pluginDir(filesDir, manifest.id)
        if (!OmPluginCode.isReady(folder, manifest.code)) throw IOException(getString(R.string.om_plugin_code_outdated))
        return loaded.getOrPut(manifest.code) { OmPluginCode.load(applicationContext, folder, manifest.code).javaClass }
            .getConstructor().newInstance() as PluginScreen
    }

    override fun onDestroy() {
        super.onDestroy()
        screen?.close()
        screen = null
    }

    private fun colorOf(state: Int): Int {
        val isDark = OpenManagerPalette.isDarkModeActive(this)
        return when (state) {
            PluginScreen.GOOD -> if (isDark) 0xFF81C784 else 0xFF2E7D32
            PluginScreen.WARNING -> if (isDark) 0xFFFFB74D else 0xFFB45309
            PluginScreen.BAD -> if (isDark) 0xFFFF8A80 else 0xFFC62828
            else -> return palette.textPrimary
        }.toInt()
    }

    private val host = object : PluginScreen.Host {
        override fun activity(): Activity = this@OmPluginScreenActivity

        override fun clear() = content.removeAllViews()

        override fun heading(title: String) = add(this@OmPluginScreenActivity.heading(title))

        override fun card(state: Int, title: String, body: String) {
            val views = ArrayList<View>()
            if (title.isNotEmpty()) {
                val mark = when (state) {
                    PluginScreen.GOOD -> "✓  "
                    PluginScreen.WARNING -> "!  "
                    PluginScreen.BAD -> "✕  "
                    else -> ""
                }
                views += text(mark + title, 15f, colorOf(state)).apply { typeface = Typeface.DEFAULT_BOLD }
            }
            if (body.isNotEmpty()) views += text(body).apply {
                setTextIsSelectable(true)
                if (title.isNotEmpty()) setPadding(0, dp(4), 0, 0)
            }
            add(this@OmPluginScreenActivity.card(*views.toTypedArray()))
        }

        override fun table(vararg rows: String) {
            val views = ArrayList<View>()
            for (i in 0 until rows.size - 1 step 2) {
                views += text(rows[i], 12f).apply { if (i > 0) setPadding(0, dp(8), 0, 0) }
                views += text(rows[i + 1], 14f, palette.textPrimary).apply {
                    setTextIsSelectable(true)
                    if (rows[i + 1].length > 40) {
                        typeface = Typeface.MONOSPACE
                        textSize = 12f
                    }
                }
            }
            add(this@OmPluginScreenActivity.card(*views.toTypedArray()))
        }

        override fun buttons(labels: Array<String>, actions: Array<Runnable>) {
            // Those that do not fit go below.
            val row = ChipGroup(this@OmPluginScreenActivity)
            row.chipSpacingHorizontal = dp(8)
            row.chipSpacingVertical = dp(8)
            for ((i, label) in labels.withIndex()) {
                row.addView(OmToolUi.pill(this@OmPluginScreenActivity, palette, label, i == 0) { actions[i].run() })
            }
            add(row)
        }

        override fun busy(label: String) {
            val row = LinearLayout(this@OmPluginScreenActivity)
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(4), dp(16), dp(4), 0)
            row.addView(ProgressBar(this@OmPluginScreenActivity), LinearLayout.LayoutParams(dp(28), dp(28)))
            row.addView(text(label, 14f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            })
            add(row)
        }

        override fun toast(message: String) = this@OmPluginScreenActivity.toast(message)

        override fun show(file: File) = startActivitySafe(
            OpenFileActivity.createIntent(Paths.get(file.path), MimeType.guessFromPath(file.path), isInApp = true)
        )
    }

    companion object {
        private const val EXTRA_PLUGIN = "om.plugin"

        /** The classes that were loaded: what they remember lasts while the app is open. */
        private val loaded = ConcurrentHashMap<String, Class<*>>()

        fun createIntent(context: Context, pluginId: String): Intent =
            Intent(context, OmPluginScreenActivity::class.java).putExtra(EXTRA_PLUGIN, pluginId)
    }
}
