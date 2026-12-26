/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.extensions

import android.content.Context
import android.util.Log
import me.zhanghai.android.files.R
import me.zhanghai.android.files.update.UpdateChecker

/**
 * The plugins that come inside the app (some KB each): installed without a connection, updated
 * with the app or from the store, and never removed, only turned off. They are the same packages
 * the store publishes. Their texts are the app's own, in all its languages.
 */
object OmBundledPlugins {
    class Bundled(val id: String, val version: String, val sha256: String, val asset: String)

    const val PYTHON = "org.openmanager.run-python"
    const val TRANSLATOR = "org.openmanager.text-translator"

    val ALL = listOf(
        Bundled(
            PYTHON, "1.5.0", "4a0fc1efd959cd2419cd32e885b2a4eec6a3cb211e3cbf540cfa7f5c35863e3e",
            "plugins/run-python.omplugin"
        ),
        Bundled(
            TRANSLATOR, "1.4.0", "e9faf1a3d8deee73c1e11d87e70e1e4b422768de7b3ed094b651feaa779d5a16",
            "plugins/text-translator.omplugin"
        )
    )

    fun isBundled(pluginId: String): Boolean = ALL.any { it.id == pluginId }

    fun isBundledPackage(pluginId: String, sha256: String?): Boolean =
        ALL.any { it.id == pluginId && it.sha256 == sha256 }

    /** The ones that are missing or older than the app's, by the [installed] versions. */
    fun outdated(installed: Map<String, String>): List<Bundled> = ALL.filter { bundled ->
        val version = installed[bundled.id]
        version == null || UpdateChecker.isVersionNewer(bundled.version, version)
    }

    /**
     * Installs what [outdated] says, which after the first start is nothing. Being turned off and
     * the settings are kept. Call it off the main thread.
     */
    @Synchronized
    fun ensureInstalled(context: Context) {
        val installed = OmPluginManager.installedPlugins().associate { it.manifest.id to it.manifest.version }
        for (bundled in outdated(installed)) {
            runCatching { context.assets.open(bundled.asset).use { it.readBytes() } }
                .mapCatching { OmPluginManager.installFromBytes(context.filesDir, it, bundled.sha256).getOrThrow() }
                .onSuccess { Log.i(TAG, "installed ${it.id} ${it.version}") }
                .onFailure { Log.w(TAG, "could not install ${bundled.id}", it) }
        }
    }

    fun actionTitle(context: Context, manifest: OmPluginManifest, action: OmPluginAction): String =
        when (manifest.id) {
            PYTHON -> context.getString(R.string.om_plugin_python_run)
            TRANSLATOR -> context.getString(R.string.om_editor_action_translate)
            else -> manifest.translations.textFor("action.${action.id}") ?: action.title
        }

    fun settingTitle(context: Context, pluginId: String, key: String): String? =
        SETTING_TEXTS["$pluginId/$key"]?.let { context.getString(it.first) }

    fun settingDescription(context: Context, pluginId: String, key: String): String? =
        SETTING_TEXTS["$pluginId/$key"]?.let { context.getString(it.second) }

    fun optionLabel(context: Context, manifest: OmPluginManifest, key: String, option: String): String? =
        if (manifest.id != PYTHON || key != "engine") manifest.translations.run {
            // An option has no text of its own in the manifest, only its value: the rest see the English one.
            textFor("option.$key.$option") ?: get("en")?.get("option.$key.$option")
        } else when (option) {
            "auto" -> context.getString(R.string.om_plugin_python_engine_auto)
            "embedded" -> context.getString(R.string.om_plugin_python_engine_embedded)
            "system" -> context.getString(R.string.om_plugin_python_engine_system)
            else -> null
        }

    private const val TAG = "OMBundledPlugins"

    private val SETTING_TEXTS = mapOf(
        "$PYTHON/engine" to (R.string.om_plugin_python_engine to R.string.om_plugin_python_engine_desc),
        "$PYTHON/python_bin" to (R.string.om_plugin_python_bin to R.string.om_plugin_python_bin_desc),
        "$PYTHON/unbuffered" to (R.string.om_plugin_python_unbuffered to R.string.om_plugin_python_unbuffered_desc),
        "$PYTHON/use_root" to (R.string.om_plugin_python_root to R.string.om_plugin_python_root_desc),
        "$TRANSLATOR/default_lang" to (R.string.om_plugin_translator_lang to R.string.om_plugin_translator_lang_desc)
    )
}
