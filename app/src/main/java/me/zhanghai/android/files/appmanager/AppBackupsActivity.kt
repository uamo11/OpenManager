/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.TextUtils
import android.text.format.Formatter
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.view.ActionMode
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.InstalledAppItemBinding
import me.zhanghai.android.files.theme.custom.OpenManagerPalette

/**
 * Applications > App backups: every app with a backup, also those that are no longer installed
 * (the ones a restore is for), and the backups made with ROM-Shifter. Tap one to restore it, hold
 * to pick several.
 */
class AppBackupsActivity : AppActivity() {

    private class Row(val app: AppBackupManager.AppBackups, val installedVersion: String?)

    private lateinit var palette: OpenManagerPalette
    private lateinit var toolbar: Toolbar
    private lateinit var emptyText: TextView
    private val adapter = Adapter()
    private var rows: List<Row> = emptyList()
    private val icons = HashMap<String, Drawable>()
    private val selected = linkedSetOf<String>()
    private var selectionMode: ActionMode? = null
    private val ui = AppBackupUi(this) { load() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = OpenManagerPalette.from(this)
        // The selection bar covers the toolbar instead of pushing the list down.
        runCatching { supportRequestWindowFeature(android.view.Window.FEATURE_ACTION_MODE_OVERLAY) }
        val dp = resources.displayMetrics.density
        toolbar = Toolbar(this).apply {
            setBackgroundColor(palette.appBarBg)
            setTitleTextColor(palette.textPrimary)
        }
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@AppBackupsActivity.adapter
            setHasFixedSize(true)
            clipToPadding = false
        }
        emptyText = TextView(this).apply {
            setText(R.string.om_backup_screen_empty)
            setTextColor(palette.textSecondary)
            gravity = Gravity.CENTER
            setPadding((32 * dp).toInt(), 0, (32 * dp).toInt(), 0)
            visibility = View.GONE
        }
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val frame = FrameLayout(this).apply {
            addView(list, FrameLayout.LayoutParams(match, match))
            addView(emptyText, FrameLayout.LayoutParams(match, match))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.screenBg)
            addView(toolbar, LinearLayout.LayoutParams(match, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(frame, LinearLayout.LayoutParams(match, 0, 1f))
        }
        setContentView(root)
        window.statusBarColor = palette.appBarBg
        window.navigationBarColor = palette.screenBg
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = palette.isLightStatusBar
            isAppearanceLightNavigationBars = palette.isLightStatusBar
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.updatePadding(top = bars.top)
            list.updatePadding(top = (4 * dp).toInt(), bottom = bars.bottom + (16 * dp).toInt())
            insets
        }
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setTitle(R.string.om_backup_screen)
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.navigationIcon?.mutate()?.setTint(palette.iconTint)
    }

    // Also after a backup or an uninstall made elsewhere.
    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                AppBackupManager.listAll(applicationContext).map { app ->
                    Row(app, AppBackupUi.installedInfo(applicationContext, app.packageName)?.let { it.versionName.orEmpty() })
                }
            }
            rows = loaded
            selected.retainAll(loaded.map { it.app.packageName }.toSet())
            if (selected.isEmpty()) selectionMode?.finish()
            emptyText.visibility = if (loaded.isEmpty()) View.VISIBLE else View.GONE
            adapter.notifyDataSetChanged()
            Log.d(TAG, "Backups shown apps=${loaded.size} missing=${loaded.count { it.installedVersion == null }}")
        }
    }

    /** The app's icon: the installed one, else the one inside its backup. Blocking. */
    private fun loadIcon(row: Row): Drawable? {
        if (row.installedVersion != null) {
            NativeAppIconLoader.loadIcon(this, row.app.packageName)?.let { return it }
        }
        for (backup in row.app.backups) {
            val source = backup.iconSource ?: continue
            val icon = runCatching {
                if (source.extension.equals("png", ignoreCase = true)) {
                    BitmapFactory.decodeFile(source.path)?.let { BitmapDrawable(resources, it) }
                } else {
                    packageManager.getPackageArchiveInfo(source.path, 0)?.applicationInfo?.let { info ->
                        info.sourceDir = source.path
                        info.publicSourceDir = source.path
                        info.loadIcon(packageManager)
                    }
                }
            }.getOrNull()
            if (icon != null) return icon
        }
        return null
    }

    private fun toggle(row: Row) {
        val name = row.app.packageName
        if (!selected.remove(name)) selected += name
        if (selected.isEmpty()) {
            selectionMode?.finish()
        } else {
            if (selectionMode == null) selectionMode = startSupportActionMode(selectionCallback)
            selectionMode?.title = getString(R.string.om_apps_selected_count, selected.size)
        }
        adapter.notifyDataSetChanged()
    }

    private val selectionCallback = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            toolbar.visibility = View.INVISIBLE
            menu.add(0, R.id.om_backups_select_all, 0, R.string.select_all)
                .setIcon(R.drawable.select_all_icon_white_24dp)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            menu.add(0, R.id.om_backups_restore, 1, R.string.om_backup_restore)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM or MenuItem.SHOW_AS_ACTION_WITH_TEXT)
            menu.add(0, R.id.om_backups_delete, 2, R.string.delete)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val apps = rows.map { it.app }.filter { it.packageName in selected }
            when (item.itemId) {
                R.id.om_backups_select_all -> {
                    rows.forEach { selected += it.app.packageName }
                    mode.title = getString(R.string.om_apps_selected_count, selected.size)
                    adapter.notifyDataSetChanged()
                }
                R.id.om_backups_restore -> confirmRestore(apps)
                R.id.om_backups_delete -> ui.confirmDelete(apps.flatMap { it.backups })
                else -> return false
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            selectionMode = null
            toolbar.visibility = View.VISIBLE
            selected.clear()
            adapter.notifyDataSetChanged()
        }
    }

    private fun confirmRestore(apps: List<AppBackupManager.AppBackups>) {
        val names = apps.joinToString("\n") { "• ${it.label}" }
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.om_backup_batch_restore_confirm, apps.size, names))
            .setPositiveButton(R.string.om_backup_restore) { _, _ ->
                selectionMode?.finish()
                ui.restore(apps.map { it.newest }, AppBackupScripts.Mode.KEEP_INSTALLED)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private inner class Holder(val binding: InstalledAppItemBinding) : RecyclerView.ViewHolder(binding.root) {
        var iconJob: Job? = null
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(InstalledAppItemBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = rows[position]
            val app = row.app
            with(holder.binding) {
                appName.text = app.label
                appName.setTextColor(palette.textPrimary)
                appPackage.text = buildString {
                    if (row.installedVersion == null) append(getString(R.string.om_backup_not_installed)).append(" · ")
                    append(app.newest.versionName)
                    if (app.backups.size > 1) append(" (+").append(app.backups.size - 1).append(')')
                    if (app.newest.format == AppBackupScripts.Format.ROM_SHIFTER) append(" · ROM-Shifter")
                    append(" · ").append(app.packageName)
                }
                // The end is the package name: the part to lose on a narrow screen.
                appPackage.ellipsize = TextUtils.TruncateAt.END
                appPackage.setTextColor(palette.textSecondary)
                appSize.text = Formatter.formatShortFileSize(this@AppBackupsActivity, app.backups.sumOf { it.sizeBytes })
                appSize.setTextColor(palette.textSecondary)
                holder.iconJob?.cancel()
                val known = icons[app.packageName]
                if (known != null) {
                    appIcon.setImageDrawable(known)
                } else {
                    appIcon.setImageResource(R.drawable.file_apk_icon)
                    holder.iconJob = lifecycleScope.launch {
                        val icon = withContext(Dispatchers.IO) { loadIcon(row) } ?: return@launch
                        icons[app.packageName] = icon
                        appIcon.setImageDrawable(icon)
                    }
                }
                root.foreground = if (app.packageName in selected) {
                    ColorDrawable((palette.accentColor and 0x00FFFFFF) or 0x33000000)
                } else {
                    null
                }
                root.setOnClickListener {
                    if (selectionMode != null) toggle(row) else ui.showBackups(app.packageName, app.label)
                }
                root.setOnLongClickListener {
                    toggle(row)
                    true
                }
            }
        }
    }

    companion object {
        private const val TAG = "OMBackup"
    }
}
