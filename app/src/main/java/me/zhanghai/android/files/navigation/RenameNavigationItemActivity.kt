/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.navigation

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import org.json.JSONObject

/**
 * Renames an entry of the side panel (owner request, MT style): a tool such as Applications or
 * a standard folder such as Download. An empty name brings the original back.
 */
class RenameNavigationItemActivity : AppActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val key = intent.getStringExtra(EXTRA_KEY) ?: return finish()
        val standardDirectory = intent.getBooleanExtra(EXTRA_STANDARD_DIRECTORY, false)
        val defaultTitle = intent.getStringExtra(EXTRA_DEFAULT_TITLE).orEmpty()
        val current = intent.getStringExtra(EXTRA_CURRENT_TITLE).orEmpty()
        val dp = resources.displayMetrics.density
        val input = EditText(this).apply {
            setSingleLine()
            setText(current)
            hint = defaultTitle
            setSelection(text.length)
        }
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (8 * dp).toInt(), (24 * dp).toInt(), 0)
            addView(input)
            // Holding a folder used to open this list: it stays one tap away.
            if (standardDirectory) {
                addView(com.google.android.material.button.MaterialButton(
                    context, null, com.google.android.material.R.attr.borderlessButtonStyle
                ).apply {
                    setText(R.string.om_navigation_shown_folders)
                    setOnClickListener {
                        startActivity(Intent(context, me.zhanghai.android.files.settings.StandardDirectoryListActivity::class.java))
                        finish()
                    }
                })
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_navigation_rename_title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val title = input.text.toString().trim().takeIf { it.isNotEmpty() && it != defaultTitle }
                if (standardDirectory) setStandardDirectoryTitle(key, title) else NavigationTitles.set(key, title)
                android.util.Log.d("OMNavigation", "Renamed $key to ${title ?: "(default)"}")
            }
            .setNeutralButton(R.string.om_navigation_rename_reset) { _, _ ->
                if (standardDirectory) setStandardDirectoryTitle(key, null) else NavigationTitles.set(key, null)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { finish() }
            .show()
    }

    private fun setStandardDirectoryTitle(key: String, title: String?) {
        val settingsList = Settings.STANDARD_DIRECTORY_SETTINGS.valueCompat.toMutableList()
        val index = settingsList.indexOfFirst { it.id == key }
        if (index != -1) {
            settingsList[index] = settingsList[index].copy(customTitle = title)
        } else {
            val directory = StandardDirectoriesLiveData.valueCompat.find { it.key == key } ?: return
            settingsList += directory.toSettings().copy(customTitle = title)
        }
        Settings.STANDARD_DIRECTORY_SETTINGS.putValue(settingsList)
    }

    companion object {
        private const val EXTRA_KEY = "key"
        private const val EXTRA_STANDARD_DIRECTORY = "standard_directory"
        private const val EXTRA_DEFAULT_TITLE = "default_title"
        private const val EXTRA_CURRENT_TITLE = "current_title"

        fun intent(
            context: Context,
            key: String,
            defaultTitle: String,
            currentTitle: String,
            standardDirectory: Boolean
        ): Intent = Intent(context, RenameNavigationItemActivity::class.java)
            .putExtra(EXTRA_KEY, key)
            .putExtra(EXTRA_DEFAULT_TITLE, defaultTitle)
            .putExtra(EXTRA_CURRENT_TITLE, currentTitle)
            .putExtra(EXTRA_STANDARD_DIRECTORY, standardDirectory)
    }
}

/** Custom names of the side panel's tools, kept as a small JSON object in the settings. */
object NavigationTitles {

    fun parse(json: String): Map<String, String> =
        runCatching {
            val obj = JSONObject(json)
            obj.keys().asSequence().associateWith { obj.getString(it) }.filterValues { it.isNotBlank() }
        }.getOrDefault(emptyMap())

    fun get(key: String): String? =
        parse(Settings.NAVIGATION_TITLES.valueCompat)[key]

    fun set(key: String, title: String?) {
        val map = parse(Settings.NAVIGATION_TITLES.valueCompat).toMutableMap()
        if (title.isNullOrBlank()) map -= key else map[key] = title
        Settings.NAVIGATION_TITLES.putValue(JSONObject(map as Map<*, *>).toString())
    }
}
