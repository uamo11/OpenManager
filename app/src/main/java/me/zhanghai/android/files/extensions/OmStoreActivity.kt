/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.extensions

import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.Formatter
import android.text.style.ImageSpan
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.linux.OmLinux
import me.zhanghai.android.files.linux.OmToolInstallService
import me.zhanghai.android.files.linux.OmToolUi
import me.zhanghai.android.files.linux.OmTools
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.update.UpdateChecker
import java.io.File

/**
 * Built-in Store and manager for `.omplugin` and `.omtheme` packages.
 * Supports multi-item GitHub repositories (`registry.json` v1), category filters,
 * icon squares, screenshot detail previews, per-plugin settings (`settings` gear),
 * SHA-256 verification, permission previews, and local file import.
 */
open class OmStoreActivity : AppActivity() {

    private lateinit var palette: OpenManagerPalette
    private lateinit var toolbar: MaterialToolbar
    private lateinit var tabInstalled: TextView
    private lateinit var tabStore: TextView
    private lateinit var tabRepos: TextView
    private lateinit var etSearch: EditText
    private lateinit var searchBox: View
    private lateinit var categoryScroll: HorizontalScrollView
    private lateinit var categoryRow: LinearLayout
    private lateinit var listContainer: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var tvStatus: TextView

    private var activeTab = TAB_INSTALLED
    private var selectedCategory = CATEGORY_ALL
    private var repos: MutableList<String> = mutableListOf()
    private var catalogs: MutableMap<String, OmRegistry> = mutableMapOf()
    private var isBusy = false
    private var isRefreshing = false

    private val importPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) importFromUri(uri)
    }

    private var onFolderChosen: ((String) -> Unit)? = null
    private val folderPicker = registerForActivityResult(FileListActivity.OpenDirectoryContract()) { path ->
        if (path != null && path.isLinuxPath) onFolderChosen?.invoke(path.toFile().path)
        onFolderChosen = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = OpenManagerPalette.from(this)
        OmPluginManager.initialize(this)
        OmThemeManager.initialize(this)
        intent.getStringExtra(EXTRA_SETTINGS)?.let {
            showSettingsOnly(it)
            return
        }
        repos = OmExtensionStorage.loadRepos(filesDir).toMutableList()
        catalogs = OmExtensionStorage.loadCatalogCache(filesDir).toMutableMap()

        buildUi()
        if (savedInstanceState == null) intent.getStringExtra(EXTRA_SEARCH)?.let {
            activeTab = TAB_STORE
            updateTabs()
            etSearch.setText(it)
        }
        render()
        // Without this an update was only seen after tapping Refresh.
        val readAt = OmExtensionStorage.catalogCacheTime(filesDir)
        val age = System.currentTimeMillis() - readAt
        // A catalog read by the previous version lacks the plugins that only this one can install.
        val updatedAt = runCatching { packageManager.getPackageInfo(packageName, 0).lastUpdateTime }.getOrDefault(0L)
        if (age !in 0 until CATALOG_FRESH_MS || readAt < updatedAt) {
            // With nothing to show meanwhile, the store says that it is loading and whether it failed.
            refreshAllRepos(isQuiet = activeTab != TAB_STORE || catalogs.isNotEmpty())
        }

        // One that is being installed, also in the background, shows how it goes in its own button.
        lifecycleScope.launch {
            fun Map<String, OmTools.Progress>.running() = filterValues { it.isRunning }.keys
            var running = OmTools.progress.value.running()
            OmTools.progress.collect { all ->
                val now = all.running()
                if (now != running) {
                    running = now
                    render()
                } else {
                    for ((id, pill) in installingPills) all[id]?.let { pill.text = percentLabel(it) }
                }
            }
        }

        if (savedInstanceState == null) openToolOf(intent)
        intent.getStringExtra(EXTRA_INSTALL_PATH)?.let { path ->
            val file = File(path)
            if (file.isFile) confirmAndInstallLocalFile(file)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openToolOf(intent)
    }

    /** From the notification of the program of a plugin. */
    private fun openToolOf(intent: Intent) {
        val id = intent.getStringExtra(EXTRA_TOOL) ?: return
        val manifest = OmPluginManager.installedPlugins().firstOrNull { it.manifest.id == id }?.manifest ?: return
        OmToolInstallService.cancelEnded(this, id)
        OmToolUi.openEnded(this, manifest) { render() }
    }

    /** The settings of one plugin over the screen that asked for them: see [OmPluginSettingsActivity]. */
    private fun showSettingsOnly(pluginId: String) {
        fun find() = OmPluginManager.installedPlugins().firstOrNull { it.manifest.id == pluginId }
        val rec = find() ?: run {
            OmBundledPlugins.ensureInstalled(this)
            find()
        }
        if (rec == null || !rec.manifest.isConfigurable) finish()
        else showPluginSettingsDialog(rec, isOnly = true)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun buildUi() {
        toolbar = MaterialToolbar(this).apply {
            title = getString(R.string.om_ext_store_title)
            subtitle = getString(
                R.string.om_ext_perf_subtitle_format,
                OmPluginManager.lastLoadDurationMs,
                OmThemeManager.lastApplyDurationMs
            )
            setBackgroundColor(palette.toolbarBg)
            setTitleTextColor(palette.textPrimary)
            setSubtitleTextColor(palette.textSecondary)
            setNavigationIcon(R.drawable.arrow_back_icon_white_24dp)
            navigationIcon?.setTint(palette.iconTint)
            setNavigationOnClickListener { finish() }
            menu.add(Menu.NONE, MENU_IMPORT, 1, R.string.om_ext_import_file).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            }
            menu.add(Menu.NONE, MENU_ADD_REPO, 2, R.string.om_ext_add_repo).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            }
            menu.add(Menu.NONE, MENU_REFRESH, 3, R.string.om_ext_refresh).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            }
            overflowIcon?.setTint(palette.iconTint)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    MENU_IMPORT -> importPicker.launch(arrayOf("*/*"))
                    MENU_ADD_REPO -> showAddRepoDialog()
                    MENU_REFRESH -> refreshAllRepos()
                }
                true
            }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.cardBg)
            setPadding(dp(12), dp(8), dp(12), dp(10))
        }

        val tabsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tabInstalled = makePill(getString(R.string.om_ext_tab_installed), true) {
            activeTab = TAB_INSTALLED
            updateTabs()
            render()
        }
        tabStore = makePill(getString(R.string.om_ext_tab_store), false) {
            activeTab = TAB_STORE
            updateTabs()
            render()
            if (catalogs.isEmpty()) refreshAllRepos()
        }.apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8) }
        tabRepos = makePill(getString(R.string.om_ext_tab_repos), false) {
            activeTab = TAB_REPOS
            updateTabs()
            render()
        }.apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8) }
        tabsRow.addView(tabInstalled)
        tabsRow.addView(tabStore)
        tabsRow.addView(tabRepos)
        tabsScroll.addView(tabsRow)
        header.addView(tabsScroll)

        searchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.screenBg)
                cornerRadius = dp(10).toFloat()
                setStroke(1, palette.dividerLineColor)
            }
            setPadding(dp(10), dp(2), dp(10), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            etSearch = EditText(this@OmStoreActivity).apply {
                hint = getString(R.string.om_ext_search_hint)
                setSingleLine(true)
                background = null
                textSize = 14f
                setTextColor(palette.textPrimary)
                setHintTextColor(palette.textSecondary)
                setPadding(dp(2), dp(8), dp(2), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) = render()
                })
            }
            addView(etSearch)
        }
        header.addView(searchBox)

        categoryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        categoryScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            addView(categoryRow)
        }
        header.addView(categoryScroll)

        tvStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(palette.textSecondary)
            setPadding(dp(14), dp(8), dp(14), dp(2))
            isVisible = false
        }

        val divider = View(this).apply {
            setBackgroundColor(palette.dividerLineColor)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        }

        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(28))
        }
        val scroll = ScrollView(this).apply { addView(listContainer) }
        progressBar = ProgressBar(this).apply {
            isVisible = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        val bodyFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(scroll)
            addView(progressBar)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.screenBg)
            addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(header)
            addView(divider)
            addView(tvStatus)
            addView(bodyFrame)
        }
        setContentView(root)
        toolbar.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        listContainer.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true)
        updateTabs()
    }

    private fun makePill(label: String, selected: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            stylePill(this, selected)
            setOnClickListener { onClick() }
        }

    /** [iconRes] before the text, in its color. */
    private fun TextView.withIcon(iconRes: Int): TextView = apply {
        val icon = AppCompatResources.getDrawable(context, iconRes)?.mutate() ?: return@apply
        icon.setTint(currentTextColor)
        icon.setBounds(0, 0, dp(16), dp(16))
        setCompoundDrawablesRelative(icon, null, null, null)
        compoundDrawablePadding = dp(6)
    }

    private val iconAlignment =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ImageSpan.ALIGN_CENTER else ImageSpan.ALIGN_BOTTOM

    private fun withLeadingIcon(text: CharSequence, iconRes: Int, color: Int): CharSequence {
        val icon = AppCompatResources.getDrawable(this, iconRes)?.mutate() ?: return text
        icon.setTint(color)
        icon.setBounds(0, 0, dp(16), dp(16))
        return SpannableStringBuilder("  ").append(text).apply {
            setSpan(ImageSpan(icon, iconAlignment), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** [iconRes] after the text, with its own colors. */
    private fun TextView.withEndIcon(iconRes: Int, size: Int): TextView = apply {
        val icon = AppCompatResources.getDrawable(context, iconRes) ?: return@apply
        icon.setBounds(0, 0, dp(size), dp(size))
        setCompoundDrawablesRelative(null, null, icon, null)
        compoundDrawablePadding = dp(4)
        gravity = Gravity.CENTER_VERTICAL
    }

    /**
     * The badge of the plugins published by OpenManager itself. It looks at where they come from and
     * not at the author's name, which any repository can write.
     */
    private fun TextView.withVerified(isVerified: Boolean): TextView = apply {
        if (!isVerified) return@apply
        contentDescription = "$text, ${getString(R.string.om_ext_verified)}"
        // Part of the text: it follows the last word also when the name takes two lines.
        val icon = AppCompatResources.getDrawable(context, R.drawable.om_store_verified) ?: return@apply
        icon.setBounds(0, 0, dp(15), dp(15))
        text = SpannableStringBuilder(text).append("\u00A0\u00A0").apply {
            setSpan(ImageSpan(icon, iconAlignment), length - 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** The badge is for who packs the plugin; this, for who made what it has inside. */
    private fun makeCredit(credit: OmCredit): TextView = TextView(this).apply {
        val words = getString(R.string.om_ext_credit_format, credit.name, credit.author)
        text = if (credit.isGitHub) withLeadingIcon(words, R.drawable.github_icon_white_24dp, palette.textSecondary) else words
        contentDescription = if (credit.isGitHub) "GitHub: $words" else words
        textSize = 12f
        setTextColor(palette.textSecondary)
        setPadding(0, dp(10), 0, 0)
        setOnClickListener { startActivitySafe(Uri.parse(credit.url).createViewIntent()) }
    }

    /** By its address, also when the user removed it and wrote it again in another way. */
    private val officialItems: List<OmRegistryItem>
        get() = repos.firstOrNull { it in catalogs && OmStoreClient.isOfficialRepo(it) }
            ?.let { catalogs[it]?.items }.orEmpty()

    private fun isOfficial(item: OmRegistryItem): Boolean = officialItems.any { it === item || it == item }

    /** Installed ones, by their checksum: another package with the same id does not pass. */
    private fun isOfficial(id: String, isPlugin: Boolean, sha256: String?): Boolean = sha256 != null &&
        (officialItems.any { it.id == id && it.isPlugin == isPlugin && it.sha256 == sha256 } ||
            isPlugin && OmBundledPlugins.isBundledPackage(id, sha256))

    private fun makeRemoveButton(name: String, onClick: () -> Unit): ImageButton = ImageButton(this).apply {
        setImageResource(R.drawable.om_store_remove)
        scaleType = ImageView.ScaleType.FIT_CENTER
        background = null
        contentDescription = "${getString(R.string.remove)} $name"
        // The drawing is 30 dp, the place to touch 44.
        setPadding(dp(7), dp(7), dp(7), dp(7))
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        setOnClickListener { onClick() }
    }

    /** An icon is easier to touch by accident than a word. */
    private fun confirmRemove(name: String, onConfirmed: () -> Unit) {
        MaterialAlertDialogBuilder(this).setTitle(name).setMessage(R.string.om_ext_remove_confirm)
            .setPositiveButton(R.string.remove) { _, _ -> onConfirmed() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun stylePill(tv: TextView, selected: Boolean) {
        tv.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        tv.setTextColor(if (selected) palette.onAccentColor else palette.textPrimary)
        tv.background = GradientDrawable().apply {
            setColor(if (selected) palette.accentColor else palette.screenBg)
            cornerRadius = dp(10).toFloat()
            if (!selected) setStroke(1, palette.dividerLineColor)
        }
    }

    private fun updateTabs() {
        val updates = OmPluginManager.installedPlugins().count { updateFor(it.manifest.id, true, it.manifest.version) != null } +
            OmThemeManager.installedThemes().count { updateFor(it.manifest.id, false, it.manifest.version) != null }
        tabInstalled.text = getString(R.string.om_ext_tab_installed) + if (updates > 0) " · ↑$updates" else ""
        stylePill(tabInstalled, activeTab == TAB_INSTALLED)
        stylePill(tabStore, activeTab == TAB_STORE)
        stylePill(tabRepos, activeTab == TAB_REPOS)
        searchBox.isVisible = activeTab == TAB_STORE
        categoryScroll.isVisible = activeTab == TAB_STORE
    }

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(12), dp(12), dp(12))
        background = GradientDrawable().apply {
            setColor(palette.cardBg)
            cornerRadius = dp(14).toFloat()
            setStroke(1, palette.dividerLineColor)
        }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
    }

    private fun makeIconSquare(
        sizeDp: Int,
        localFile: File?,
        remoteUrl: String?,
        fallbackColor: Int,
        fallbackRes: Int
    ): ImageView {
        val px = dp(sizeDp)
        val iv = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(px, px).apply { marginEnd = dp(12) }
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = GradientDrawable().apply {
                setColor(fallbackColor)
                cornerRadius = dp(12).toFloat()
                setStroke(1, palette.dividerLineColor)
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setImageResource(fallbackRes)
            setColorFilter(palette.accentColor)
        }
        val localBmp = localFile?.let { OmMediaCache.loadLocal(it, px * 2) }
        if (localBmp != null) {
            showIcon(iv, localBmp)
        } else if (remoteUrl != null) {
            iv.tag = remoteUrl
            lifecycleScope.launch {
                val bmp = OmMediaCache.loadRemote(this@OmStoreActivity, remoteUrl, px * 2)
                if (bmp != null && isUiAlive && iv.tag == remoteUrl) showIcon(iv, bmp)
            }
        }
        return iv
    }

    private fun showIcon(view: ImageView, icon: Bitmap) {
        view.setPadding(0, 0, 0, 0)
        view.clearColorFilter()
        (view.background as? GradientDrawable)?.setColor(OmIconTile.colorFor(icon, palette.screenBg))
        view.setImageBitmap(icon)
    }

    private fun makeSettingsGearButton(onClick: () -> Unit): ImageButton = ImageButton(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(6) }
        setImageResource(R.drawable.settings_icon_white_24dp)
        setColorFilter(palette.iconTint)
        background = GradientDrawable().apply {
            setColor(palette.screenBg)
            cornerRadius = dp(10).toFloat()
            setStroke(1, palette.dividerLineColor)
        }
        contentDescription = getString(R.string.om_ext_plugin_settings)
        setPadding(dp(7), dp(7), dp(7), dp(7))
        setOnClickListener { onClick() }
    }

    private fun renderCategoryChips(allItems: List<OmRegistryItem>) {
        categoryRow.removeAllViews()
        val categories = LinkedHashSet<String>()
        categories.add(CATEGORY_ALL)
        categories.add("Plugins")
        categories.add("Themes")
        allItems.forEach { if (it.category.isNotBlank()) categories.add(it.category) }
        if (selectedCategory !in categories) selectedCategory = CATEGORY_ALL
        for (cat in categories) {
            val label = if (cat == CATEGORY_ALL) getString(R.string.om_ext_cat_all) else cat
            val chip = makePill(label, selectedCategory == cat) {
                selectedCategory = cat
                render()
            }.apply {
                if (categoryRow.childCount > 0) {
                    (layoutParams as LinearLayout.LayoutParams).marginStart = dp(6)
                }
            }
            categoryRow.addView(chip)
        }
    }

    private fun render() {
        if (!::listContainer.isInitialized) return
        updateTabs()
        listContainer.removeAllViews()
        installingPills.clear()
        when (activeTab) {
            TAB_INSTALLED -> renderInstalled()
            TAB_STORE -> renderStore()
            TAB_REPOS -> renderRepos()
        }
    }

    private fun renderInstalled() {
        val plugins = OmPluginManager.installedPlugins()
        val themes = OmThemeManager.installedThemes()

        listContainer.addView(sectionHeader(getString(R.string.om_ext_section_plugins, plugins.size)))
        if (plugins.isEmpty()) {
            listContainer.addView(emptyCard(getString(R.string.om_ext_no_plugins)))
        } else {
            plugins.forEach { rec -> listContainer.addView(buildInstalledPluginCard(rec)) }
        }

        listContainer.addView(sectionHeader(getString(R.string.om_ext_section_themes, themes.size)))
        if (OmThemeManager.activeThemeId != null) {
            listContainer.addView(makePill(getString(R.string.om_ext_reset_theme), false) {
                val ms = OmThemeManager.applyTheme(this, null)
                toast(getString(R.string.om_ext_theme_reset_ms, ms))
                recreateWithResult()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            })
        }
        if (themes.isEmpty()) {
            listContainer.addView(emptyCard(getString(R.string.om_ext_no_themes)))
        } else {
            themes.forEach { rec -> listContainer.addView(buildInstalledThemeCard(rec)) }
        }
    }

    private fun buildInstalledPluginCard(rec: OmExtensionStorage.InstalledPluginRecord): View {
        val card = makeCard()
        val m = rec.manifest
        val catalogItem = findCatalogItem(m.id, true)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val iconView = makeIconSquare(
            52,
            OmPluginManager.localIconFile(this, m.id),
            catalogItem?.iconUrl,
            palette.screenBg,
            R.drawable.ic_perf_bolt_24dp
        ).apply { setOnClickListener { showPluginDetailDialog(rec, catalogItem) } }
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { showPluginDetailDialog(rec, catalogItem) }
        }
        info.addView(TextView(this).apply {
            text = "${m.name}  v${m.version}"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            withVerified(isOfficial(m.id, true, rec.sha256))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        info.addView(TextView(this).apply {
            text = m.localizedDescription.ifBlank { m.id }
            textSize = 12.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(palette.textSecondary)
            setPadding(0, dp(2), dp(6), 0)
        })
        top.addView(iconView)
        top.addView(info)
        if (m.isConfigurable) {
            top.addView(makeSettingsGearButton { showPluginSettingsDialog(rec) })
        }
        top.addView(SwitchCompat(this).apply {
            isChecked = rec.enabled
            setOnCheckedChangeListener { _, checked ->
                OmPluginManager.setEnabled(this@OmStoreActivity, m.id, checked)
                setResult(RESULT_OK)
            }
        })
        card.addView(top)

        val meta = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        meta.addView(TextView(this).apply {
            text = m.permissions.joinToString(" · ").ifEmpty { getString(R.string.om_ext_no_permissions) }
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(palette.accentColor)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (OmBundledPlugins.isBundled(m.id)) meta.addView(TextView(this).apply {
            setText(R.string.om_ext_included)
            textSize = 11f
            setTextColor(palette.textSecondary)
        }) else meta.addView(makeRemoveButton(m.name) {
            val uninstall = {
                OmPluginManager.uninstall(this, m.id)
                setResult(RESULT_OK)
                render()
            }
            // Its program goes with it: hundreds of MB that nothing else would delete.
            if (m.tool != null) OmToolUi.confirmRemove(this, m, uninstall) else confirmRemove(m.name, uninstall)
        })
        card.addView(meta)
        updateFor(m.id, true, m.version)?.let { card.addView(makeUpdatePill(it)) }
        if (m.tool != null || OmToolUi.canOpen(m)) card.addView(makeOpenPill(m))
        return card
    }

    /** What is left to do with the plugin's program: download it, open it, or see its packages. */
    private fun openLabel(m: OmPluginManifest): String = installing(m)?.let { percentLabel(it) } ?: getString(
        when {
            !OmTools.isReady(this, m) -> R.string.install
            OmToolUi.canOpen(m) -> R.string.om_action_open
            OmToolUi.isOnlyForFiles(m) -> R.string.om_tool_how
            else -> R.string.om_pip_title
        }
    )

    /** The buttons of the plugins whose program is being installed: only their text changes. */
    private val installingPills = HashMap<String, TextView>()

    private fun installing(m: OmPluginManifest): OmTools.Progress? = OmTools.progress.value[m.id]?.takeIf { it.isRunning }

    private fun percentLabel(progress: OmTools.Progress): String = if (progress.percent < 0) "…" else "${progress.percent} %"

    /** Opens the program, or how its installation goes. */
    private fun openTool(m: OmPluginManifest) =
        if (installing(m) != null) OmToolUi.openEnded(this, m) { render() } else OmToolUi.open(this, m, null)

    private fun makeOpenPill(m: OmPluginManifest): TextView =
        makePill(openLabel(m), true) { openTool(m) }.apply {
            if (installing(m) != null) installingPills[m.id] = this
            else if (!OmTools.isReady(context, m)) text = withLeadingIcon(text, R.drawable.om_store_install_24dp, currentTextColor)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }

    private fun buildInstalledThemeCard(rec: OmExtensionStorage.InstalledThemeRecord): View {
        val card = makeCard()
        val m = rec.manifest
        val catalogItem = findCatalogItem(m.id, false)
        val isActive = OmThemeManager.activeThemeId == m.id
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val themeIconFile = File(OmExtensionStorage.themeDir(filesDir, m.id), "icon.png").takeIf { it.isFile }
        val swatchColor = m.themeColors.accent ?: palette.accentColor
        val iconView = makeIconSquare(
            52,
            themeIconFile,
            catalogItem?.iconUrl,
            swatchColor,
            R.drawable.ic_apps_white_24dp
        ).apply {
            if (themeIconFile == null && catalogItem?.iconUrl == null) setColorFilter(0xFFFFFFFF.toInt())
            setOnClickListener { showThemeDetailDialog(rec, catalogItem) }
        }
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { showThemeDetailDialog(rec, catalogItem) }
        }
        info.addView(TextView(this).apply {
            text = "${m.name}  v${m.version}" + if (isActive) " ✓" else ""
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            withVerified(isOfficial(m.id, false, rec.sha256))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        info.addView(TextView(this).apply {
            text = m.description.ifBlank { m.id }
            textSize = 12.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(palette.textSecondary)
            setPadding(0, dp(2), dp(6), 0)
        })
        top.addView(iconView)
        top.addView(info)
        card.addView(top)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        row.addView(TextView(this).apply {
            text = getString(R.string.om_ext_theme_icons_format, m.mode, m.icons.size)
            textSize = 11.5f
            setTextColor(palette.textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(makePill(
            if (isActive) getString(R.string.om_ext_active) else getString(R.string.om_ext_apply),
            !isActive
        ) {
            if (!isActive) {
                val ms = OmThemeManager.applyTheme(this, m.id)
                toast(getString(R.string.om_ext_theme_applied_ms, m.name, ms))
                recreateWithResult()
            }
        })
        row.addView(makeRemoveButton(m.name) {
            confirmRemove(m.name) {
                OmThemeManager.uninstall(this, m.id)
                recreateWithResult()
            }
        })
        card.addView(row)
        updateFor(m.id, false, m.version)?.let { card.addView(makeUpdatePill(it)) }
        return card
    }

    private fun renderStore() {
        val rawAll = catalogs.values.flatMap { it.items }
        renderCategoryChips(rawAll)
        val query = etSearch.text.toString()
        val allItems = rawAll.filter { item ->
            val matchesCat = when (selectedCategory) {
                CATEGORY_ALL -> true
                "Plugins" -> item.isPlugin
                "Themes" -> !item.isPlugin
                else -> item.category.equals(selectedCategory, ignoreCase = true)
            }
            matchesCat && item.matches(query)
        }
        if (allItems.isEmpty()) {
            listContainer.addView(emptyCard(getString(R.string.om_ext_store_empty)))
            listContainer.addView(makePill(getString(R.string.om_ext_refresh), true) { refreshAllRepos() })
            return
        }
        val installedPlugins = OmPluginManager.installedPlugins().associateBy { it.manifest.id }
        val installedThemes = OmThemeManager.installedThemes().associateBy { it.manifest.id }
        for (item in allItems) {
            val installedPlugin = if (item.isPlugin) installedPlugins[item.id] else null
            val installedTheme = if (!item.isPlugin) installedThemes[item.id] else null
            val installedVer = installedPlugin?.manifest?.version ?: installedTheme?.manifest?.version
            val card = makeCard()
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            // The installed icon is the one of its version: the store shows the published one.
            val localIcon = if (installedVer != item.version) null
            else installedPlugin?.let { OmPluginManager.localIconFile(this, it.manifest.id) }
                ?: installedTheme?.let {
                    File(OmExtensionStorage.themeDir(filesDir, it.manifest.id), "icon.png").takeIf { f -> f.isFile }
                }
            val iconView = makeIconSquare(
                54,
                localIcon,
                item.iconUrl,
                palette.screenBg,
                if (item.isPlugin) R.drawable.ic_perf_bolt_24dp else R.drawable.ic_apps_white_24dp
            ).apply { setOnClickListener { showStoreItemDetailDialog(item, installedPlugin, installedVer) } }
            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { showStoreItemDetailDialog(item, installedPlugin, installedVer) }
            }
            info.addView(TextView(this).apply {
                text = "${item.name}  v${item.version}"
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.textPrimary)
            })
            info.addView(TextView(this).apply {
                text = item.displayCategory + if (item.author.isNotBlank()) " · ${item.author}" else ""
                textSize = 11.5f
                setTextColor(palette.accentColor)
                setPadding(0, dp(1), 0, dp(2))
                withVerified(isOfficial(item))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            info.addView(TextView(this).apply {
                text = item.localizedDescription
                textSize = 12.5f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(palette.textSecondary)
            })
            top.addView(iconView)
            top.addView(info)
            card.addView(top)

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            val size = sizeText(item, installedPlugin?.manifest)
            val verified = if (item.sha256 != null) "SHA-256" else ""
            val metaText = listOfNotNull(
                size.ifEmpty { null },
                verified.ifEmpty { null }
            ).joinToString(" · ")
            row.addView(TextView(this).apply {
                text = metaText
                textSize = 11f
                setTextColor(palette.textSecondary)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (item.screenshots.isNotEmpty()) {
                // The drawing alone: with its word too there was no room for the buttons.
                row.addView(ImageView(this).apply {
                    setImageResource(R.drawable.om_store_preview)
                    contentDescription = getString(R.string.om_ext_has_screenshots)
                    setOnClickListener { showStoreItemDetailDialog(item, installedPlugin, installedVer) }
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                }, LinearLayout.LayoutParams(dp(36), dp(32)))
            }
            if (installedPlugin != null && installedPlugin.manifest.isConfigurable) {
                row.addView(makeSettingsGearButton { showPluginSettingsDialog(installedPlugin) })
            }
            val isUpdate = installedVer != null && UpdateChecker.isVersionNewer(item.version, installedVer)
            val tool = installedPlugin?.manifest?.takeIf { (it.tool != null || OmToolUi.canOpen(it)) && !isUpdate }
            if (tool != null) {
                row.addView(makePill(openLabel(tool), true) { openTool(tool) }.apply {
                    if (installing(tool) != null) installingPills[tool.id] = this
                    else if (!OmTools.isReady(this@OmStoreActivity, tool)) withIcon(R.drawable.om_store_install_24dp)
                })
            } else {
                row.addView(makePill(installLabel(item, installedVer), installedVer == null || isUpdate) {
                    confirmAndInstallRemoteItem(item)
                }.apply {
                    if (installedVer == null) withIcon(R.drawable.om_store_install_24dp)
                    else if (isUpdate) withIcon(R.drawable.om_store_update_24dp)
                })
            }
            card.addView(row)
            listContainer.addView(card)
        }
    }

    /** With its program, which is nearly all of it: the plugin itself is some KB. */
    private fun sizeText(item: OmRegistryItem, installed: OmPluginManifest?): String {
        val program = OmTools.sizeToInstall(this, item)
        if (program == null) return if (item.sizeBytes > 0) Formatter.formatShortFileSize(this, item.sizeBytes) else ""
        val total = program + OmProgramSize(item.sizeBytes, item.sizeBytes)
        val uses = Formatter.formatShortFileSize(this, total.installedBytes)
        return if (installed?.tool != null && OmTools.isReady(this, installed)) getString(R.string.om_ext_size_uses_format, uses)
        else getString(R.string.om_ext_size_format, Formatter.formatShortFileSize(this, total.downloadBytes), uses)
    }

    private fun installLabel(item: OmRegistryItem, installedVersion: String?): String = when {
        installedVersion == null -> getString(R.string.install)
        UpdateChecker.isVersionNewer(item.version, installedVersion) -> getString(R.string.om_ext_update)
        else -> getString(R.string.om_ext_reinstall)
    }

    private fun showStoreItemDetailDialog(
        item: OmRegistryItem,
        installedPlugin: OmExtensionStorage.InstalledPluginRecord?,
        installedVersion: String?
    ) {
        val tool = installedPlugin?.manifest
            ?.takeIf { (it.tool != null || OmToolUi.canOpen(it)) && !UpdateChecker.isVersionNewer(item.version, it.version) }
        val localIcon = installedPlugin?.takeIf { installedVersion == item.version }
            ?.let { OmPluginManager.localIconFile(this, it.manifest.id) }
        val perms = if (item.permissions.isEmpty()) getString(R.string.om_ext_no_permissions)
        else item.permissions.joinToString("\n• ", prefix = "• ")
        showDetailDialog(
            title = item.name,
            subtitle = "v${item.version} · ${item.displayCategory} · ${item.author}",
            isVerified = isOfficial(item),
            credit = item.credit,
            description = item.localizedDescription,
            permissionsText = perms,
            sha256 = item.sha256,
            sizeText = sizeText(item, installedPlugin?.manifest),
            localIcon = localIcon,
            iconUrl = item.iconUrl,
            screenshots = item.screenshots,
            isPlugin = item.isPlugin,
            settingsRecord = installedPlugin,
            primaryLabel = if (tool != null) openLabel(tool) else installLabel(item, installedVersion),
            onPrimary = { if (tool != null) openTool(tool) else confirmAndInstallRemoteItem(item) }
        )
    }

    private fun showPluginDetailDialog(
        rec: OmExtensionStorage.InstalledPluginRecord,
        catalogItem: OmRegistryItem?
    ) {
        val m = rec.manifest
        val perms = if (m.permissions.isEmpty()) getString(R.string.om_ext_no_permissions)
        else m.permissions.joinToString("\n• ", prefix = "• ")
        // The published ones are the newest; the plugin's own are for one installed from a file.
        val shots = catalogItem?.screenshots.orEmpty().ifEmpty { m.screenshots }
        val update = updateFor(m.id, true, m.version)
        showDetailDialog(
            title = m.name,
            subtitle = "v${m.version} · ${m.category.ifBlank { "Plugins" }} · ${m.author}",
            isVerified = isOfficial(m.id, true, rec.sha256),
            credit = m.credit ?: catalogItem?.credit,
            description = m.localizedDescription,
            permissionsText = perms,
            sha256 = rec.sha256,
            sizeText = catalogItem?.let { sizeText(it, m) }.orEmpty(),
            localIcon = OmPluginManager.localIconFile(this, m.id),
            iconUrl = catalogItem?.iconUrl,
            screenshots = shots,
            isPlugin = true,
            settingsRecord = rec,
            primaryLabel = when {
                update != null -> getString(R.string.om_ext_update_to_format, update.version)
                m.tool != null || OmToolUi.canOpen(m) -> openLabel(m)
                m.isConfigurable -> getString(R.string.om_ext_plugin_settings)
                else -> null
            },
            onPrimary = when {
                update != null -> ({ confirmAndInstallRemoteItem(update) })
                m.tool != null || OmToolUi.canOpen(m) -> ({ openTool(m) })
                m.isConfigurable -> ({ showPluginSettingsDialog(rec) })
                else -> null
            }
        )
    }

    private fun showThemeDetailDialog(
        rec: OmExtensionStorage.InstalledThemeRecord,
        catalogItem: OmRegistryItem?
    ) {
        val m = rec.manifest
        val themeIcon = File(OmExtensionStorage.themeDir(filesDir, m.id), "icon.png").takeIf { it.isFile }
        val isActive = OmThemeManager.activeThemeId == m.id
        val update = updateFor(m.id, false, m.version)
        showDetailDialog(
            title = m.name,
            subtitle = "v${m.version} · ${getString(R.string.om_ext_theme_icons_format, m.mode, m.icons.size)} · ${m.author}",
            isVerified = isOfficial(m.id, false, rec.sha256),
            credit = null,
            description = m.description,
            permissionsText = getString(R.string.om_ext_no_permissions),
            sha256 = rec.sha256,
            sizeText = catalogItem?.let { sizeText(it, null) }.orEmpty(),
            localIcon = themeIcon,
            iconUrl = catalogItem?.iconUrl,
            screenshots = catalogItem?.screenshots.orEmpty(),
            isPlugin = false,
            settingsRecord = null,
            primaryLabel = when {
                update != null -> getString(R.string.om_ext_update_to_format, update.version)
                isActive -> null
                else -> getString(R.string.om_ext_apply)
            },
            onPrimary = when {
                update != null -> ({ confirmAndInstallRemoteItem(update) })
                isActive -> null
                else -> ({
                    val ms = OmThemeManager.applyTheme(this, m.id)
                    toast(getString(R.string.om_ext_theme_applied_ms, m.name, ms))
                    recreateWithResult()
                })
            }
        )
    }

    private fun showDetailDialog(
        title: String,
        subtitle: String,
        isVerified: Boolean,
        credit: OmCredit?,
        description: String,
        permissionsText: String,
        sha256: String?,
        sizeText: String,
        localIcon: File?,
        iconUrl: String?,
        screenshots: List<String>,
        isPlugin: Boolean,
        settingsRecord: OmExtensionStorage.InstalledPluginRecord?,
        primaryLabel: String?,
        onPrimary: (() -> Unit)?
    ) {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(8))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            makeIconSquare(
                60, localIcon, iconUrl, palette.screenBg,
                if (isPlugin) R.drawable.ic_perf_bolt_24dp else R.drawable.ic_apps_white_24dp
            )
        )
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = title
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
        })
        titleCol.addView(TextView(this).apply {
            text = subtitle
            textSize = 12.5f
            setTextColor(palette.accentColor)
            withVerified(isVerified)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        header.addView(titleCol)
        // Not a third button of the dialog: they were stacked and the last one cut off.
        val gear = settingsRecord
            ?.takeIf { it.manifest.isConfigurable && primaryLabel != getString(R.string.om_ext_plugin_settings) }
            ?.let { makeSettingsGearButton {} }
        gear?.let { header.addView(it) }
        body.addView(header)
        if (credit != null) {
            body.addView(makeCredit(credit))
        }

        body.addView(TextView(this).apply {
            text = description
            textSize = 14f
            setTextColor(palette.textPrimary)
            setPadding(0, dp(12), 0, dp(10))
        })

        if (screenshots.isNotEmpty()) {
            body.addView(
                sectionHeader(getString(R.string.om_ext_screenshots_title)).withEndIcon(R.drawable.om_store_preview, 18),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
            val galleryScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
            val galleryRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (shotUrl in screenshots) {
                val frame = FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(150), dp(300)).apply { marginEnd = dp(10) }
                    background = GradientDrawable().apply {
                        setColor(palette.screenBg)
                        cornerRadius = dp(12).toFloat()
                        setStroke(1, palette.dividerLineColor)
                    }
                    clipToOutline = true
                }
                val img = ImageView(this).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                val spinner = ProgressBar(this).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER)
                }
                frame.addView(img)
                frame.addView(spinner)
                galleryRow.addView(frame)
                lifecycleScope.launch {
                    val bmp = OmMediaCache.loadRemote(this@OmStoreActivity, shotUrl, 960)
                    if (!isUiAlive) return@launch
                    spinner.isVisible = false
                    if (bmp != null) {
                        // Whole, whatever its shape: a phone's screen is tall, a banner is wide.
                        val scale = minOf(dp(300f / bmp.height), dp(260f / bmp.width))
                        frame.layoutParams = frame.layoutParams.apply {
                            width = (bmp.width * scale).toInt()
                            height = (bmp.height * scale).toInt()
                        }
                        img.setImageBitmap(bmp)
                        frame.setOnClickListener { showFullscreenImage(title, bmp) }
                    }
                }
            }
            galleryScroll.addView(galleryRow)
            body.addView(galleryScroll)
        }

        body.addView(sectionHeader(getString(R.string.om_ext_permissions_header)))
        body.addView(TextView(this).apply {
            text = permissionsText
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setTextColor(palette.textSecondary)
        })

        val extra = buildList {
            if (sizeText.isNotEmpty()) add(sizeText)
            if (!sha256.isNullOrBlank()) add("SHA-256: $sha256")
        }.joinToString("\n")
        if (extra.isNotEmpty()) {
            body.addView(TextView(this).apply {
                text = extra
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setTextColor(palette.textSecondary)
                setPadding(0, dp(10), 0, 0)
            })
        }

        val builder = MaterialAlertDialogBuilder(this)
            .setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton(R.string.close, null)
        if (primaryLabel != null && onPrimary != null) {
            builder.setPositiveButton(primaryLabel) { _, _ -> onPrimary() }
        }
        val dialog = builder.show()
        gear?.setOnClickListener {
            dialog.dismiss()
            settingsRecord?.let { showPluginSettingsDialog(it) }
        }
    }

    private fun showFullscreenImage(title: String, bitmap: Bitmap) {
        val img = ImageView(this).apply {
            setImageBitmap(bitmap)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(img)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    /** [isOnly]: there is no card behind it with the switch, and nothing to go back to. */
    private fun showPluginSettingsDialog(rec: OmExtensionStorage.InstalledPluginRecord, isOnly: Boolean = false) {
        val m = rec.manifest
        if (!m.isConfigurable) return
        val current = OmPluginManager.settingsFor(m.id).toMutableMap()
        if (m.isTranslator) {
            // The one the translations really use: the last one picked, or the app's.
            val action = m.actions.first { it.runner.kind == OmRunnerKind.HTTP_TRANSLATE }
            current["default_lang"] = OmTranslateLanguages.load(this, action.runner.defaultTargetLang)
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
        }
        val enabled = if (!isOnly) null else SwitchCompat(this).apply {
            setText(R.string.om_plugin_enabled)
            textSize = 15f
            setTextColor(palette.textPrimary)
            minHeight = dp(48)
            isChecked = rec.enabled
            form.addView(this, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        val readers = LinkedHashMap<String, () -> String>()
        val service = if (m.isTranslator) TranslateServiceForm(rec, form) else null
        var dismiss: () -> Unit = {}
        if (m.tool != null) OmToolUi.addStatus(this, m, form) { dismiss() }
        for (def in m.settings) {
            val label = TextView(this).apply {
                text = OmToolUi.settingTitle(this@OmStoreActivity, m, def)
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.textPrimary)
                setPadding(0, dp(10), 0, dp(2))
            }
            form.addView(label)
            val description = OmToolUi.settingDescription(this, m, def)
            if (description.isNotBlank()) {
                form.addView(TextView(this).apply {
                    text = description
                    textSize = 12f
                    setTextColor(palette.textSecondary)
                })
            }
            val value = current[def.key] ?: def.defaultValue
            when (def.type) {
                OmSettingType.BOOL -> {
                    val sw = SwitchCompat(this).apply {
                        isChecked = value.equals("true", ignoreCase = true)
                    }
                    form.addView(sw)
                    readers[def.key] = { if (sw.isChecked) "true" else "false" }
                }
                OmSettingType.SELECT -> {
                    val rg = RadioGroup(this)
                    val optIds = LinkedHashMap<Int, String>()
                    for (opt in def.options) {
                        val rb = RadioButton(this).apply {
                            id = View.generateViewId()
                            text = if (m.isTranslator && def.key == "default_lang") OmTranslateLanguages.displayName(opt)
                            else OmBundledPlugins.optionLabel(this@OmStoreActivity, m, def.key, opt) ?: opt
                            setTextColor(palette.textPrimary)
                            isChecked = (opt == value)
                        }
                        optIds[rb.id] = opt
                        rg.addView(rb)
                    }
                    form.addView(rg)
                    readers[def.key] = { optIds[rg.checkedRadioButtonId] ?: def.defaultValue }
                }
                else -> {
                    val et = EditText(this).apply {
                        setText(value)
                        setSingleLine(true)
                        setTextColor(palette.textPrimary)
                        setHintTextColor(palette.textSecondary)
                        if (def.type == OmSettingType.INT) {
                            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
                        }
                    }
                    val choose: (() -> Unit)? = when {
                        def.type == OmSettingType.FOLDER -> {
                            {
                                onFolderChosen = { et.setText(it) }
                                val start = et.text.toString().takeIf { File(it).isDirectory }
                                folderPicker.launch(start?.let { java8.nio.file.Paths.get(it) })
                            }
                        }
                        def.optionsCommand.isNotEmpty() -> {
                            { OmToolUi.chooseOption(this, m, def) { et.setText(it) } }
                        }
                        else -> null
                    }
                    if (choose == null) form.addView(et) else {
                        et.textSize = 14f
                        form.addView(LinearLayout(this).apply {
                            gravity = Gravity.CENTER_VERTICAL
                            addView(et, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                            addView(makePill(getString(R.string.om_tool_choose), false) { choose() })
                        })
                    }
                    readers[def.key] = { et.text.toString().trim() }
                }
            }
        }
        // Not a third button of the dialog: they were stacked and the last ones cut off.
        val reset = makePill(getString(R.string.om_ext_settings_reset), false) {}
        form.addView(reset, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("${m.name} · ${getString(R.string.om_ext_plugin_settings)}")
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dismiss = { dialog.dismiss() }
        if (isOnly) dialog.setOnDismissListener { finish() }
        reset.isVisible = m.settings.isNotEmpty() || m.isTranslator
        reset.setOnClickListener {
            OmPluginManager.saveSettings(this, m.id, emptyMap())
            applyAccess(m)
            OmTranslateApi.clear(this, m.id)
            if (m.isTranslator) OmTranslateLanguages.clear(this)
            toast(getString(R.string.om_ext_settings_saved))
            dialog.dismiss()
        }
        // Set here so that a service with something missing keeps the dialog open.
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            if (service != null && !service.save()) return@setOnClickListener
            val saved = readers.mapValues { (_, getter) -> getter() }
            OmPluginManager.saveSettings(this, m.id, saved)
            enabled?.let { OmPluginManager.setEnabled(this, m.id, it.isChecked) }
            applyAccess(m)
            if (m.isTranslator) {
                saved["default_lang"]?.takeIf { it.isNotBlank() }?.let { OmTranslateLanguages.save(this, it) }
            }
            toast(getString(R.string.om_ext_settings_saved))
            dialog.dismiss()
            val isOutdated = m.settings.any { it.reinstall && saved[it.key] != current[it.key] }
            if (isOutdated && OmTools.isReady(this, m)) OmToolUi.installNow(this, m) { render() }
        }
    }

    /** What a Linux may see, from the next time it starts: one that is running keeps what it had. */
    private fun applyAccess(manifest: OmPluginManifest) {
        if (manifest.tool?.isSystem == true && OmTools.isReady(this, manifest)) OmLinux.refreshLinks(this)
    }

    /** The user's own translation service: which one, its address and key, and a button to try it. */
    private inner class TranslateServiceForm(
        private val rec: OmExtensionStorage.InstalledPluginRecord,
        form: LinearLayout
    ) {
        private val saved = OmTranslateApi.load(this@OmStoreActivity, rec.manifest.id)
        private var provider = saved.provider
        /** What was typed for each service: the key of one is never offered to another. */
        private val drafts = hashMapOf(saved.provider to saved)

        private val url = field(R.string.om_ext_api_url, InputType.TYPE_TEXT_VARIATION_URI)
        private val key = field(R.string.om_ext_api_key, InputType.TYPE_TEXT_VARIATION_PASSWORD)
        private val model = field(R.string.om_ext_api_model, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        private val region = field(R.string.om_ext_api_region, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        private val note = TextView(this@OmStoreActivity).apply {
            setText(R.string.om_ext_api_note)
            textSize = 12f
            setTextColor(palette.textSecondary)
            setPadding(0, dp(6), 0, dp(6))
        }
        private val status = TextView(this@OmStoreActivity).apply {
            textSize = 13f
            setPadding(0, dp(6), 0, 0)
            isVisible = false
        }
        private val test = makePill(getString(R.string.om_ext_api_test), false) { runTest() }

        init {
            form.addView(TextView(this@OmStoreActivity).apply {
                setText(R.string.om_ext_api_service)
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.textPrimary)
                setPadding(0, dp(10), 0, dp(2))
            })
            val group = RadioGroup(this@OmStoreActivity)
            val ids = HashMap<Int, OmTranslateApi.Provider>()
            for (option in OmTranslateApi.Provider.entries) {
                val button = RadioButton(this@OmStoreActivity).apply {
                    id = View.generateViewId()
                    text = option.label ?: getString(R.string.om_ext_api_default)
                    setTextColor(palette.textPrimary)
                }
                ids[button.id] = option
                group.addView(button)
                // Once in the group, or it does not know which one to uncheck.
                button.isChecked = option == provider
            }
            group.setOnCheckedChangeListener { _, id ->
                drafts[provider] = read()
                provider = ids[id] ?: OmTranslateApi.Provider.PLUGIN
                show()
            }
            form.addView(group)
            listOf(url, key, model, region, note, test, status).forEach { form.addView(it) }
            show()
        }

        private fun field(hintRes: Int, variation: Int): EditText = EditText(this@OmStoreActivity).apply {
            setHint(hintRes)
            // First: after the input type it would show the key instead of dots.
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or variation
            textSize = 15f
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
        }

        private fun show() {
            val config = drafts[provider] ?: OmTranslateApi.Config(provider)
            val isOwn = provider != OmTranslateApi.Provider.PLUGIN
            url.setText(config.url)
            url.hint = getString(R.string.om_ext_api_url) + provider.urlHint?.let { " ($it)" }.orEmpty()
            key.setText(config.key)
            key.setHint(if (provider.isKeyRequired) R.string.om_ext_api_key else R.string.om_ext_api_key_optional)
            model.setText(config.model)
            region.setText(config.region)
            url.isVisible = provider.needsUrl
            key.isVisible = isOwn
            model.isVisible = provider.hasModel
            region.isVisible = provider.hasRegion
            note.isVisible = isOwn
            test.isVisible = isOwn
            status.isVisible = false
        }

        private fun read() = OmTranslateApi.Config(
            provider,
            url = if (provider.needsUrl) url.text.toString().trim() else "",
            key = key.text.toString().trim(),
            model = if (provider.hasModel) model.text.toString().trim() else "",
            region = if (provider.hasRegion) region.text.toString().trim() else ""
        )

        private fun showStatus(text: String, isError: Boolean) {
            status.text = text
            status.setTextColor(if (isError) 0xFFE5534B.toInt() else palette.accentColor)
            status.isVisible = true
        }

        /** What is typed, or null after marking the field that has to be filled in. */
        private fun readValid(): OmTranslateApi.Config? {
            val config = read()
            val field = when (config.problem()) {
                null -> return config
                OmTranslateApi.Field.URL -> url
                OmTranslateApi.Field.KEY -> key
                OmTranslateApi.Field.MODEL -> model
            }
            field.error = getString(R.string.om_ext_api_check_field)
            field.requestFocus()
            return null
        }

        private fun runTest() {
            val config = readValid() ?: return
            val action = rec.manifest.actions.first { it.runner.kind == OmRunnerKind.HTTP_TRANSLATE }
            val language = OmTranslateLanguages.load(this@OmStoreActivity, action.runner.defaultTargetLang)
            test.isEnabled = false
            showStatus("…", false)
            lifecycleScope.launch {
                val sample = if (language == "en") "Buenos días" else "Good morning"
                val result = runCatching {
                    OmActionExecutor.translate(this@OmStoreActivity, action, config, sample, language)
                }
                if (!isUiAlive) return@launch
                test.isEnabled = true
                // Another service was picked meanwhile: this answer is not about it.
                if (provider != config.provider) return@launch
                result.onSuccess { showStatus("✓ $sample → $it", false) }.onFailure {
                    showStatus(getString(R.string.om_ext_translate_error_format, it.message ?: it.toString()), true)
                }
            }
        }

        fun save(): Boolean {
            val config = readValid() ?: return false
            if (OmTranslateApi.save(this@OmStoreActivity, rec.manifest.id, config)) return true
            showStatus(getString(R.string.om_ext_api_not_saved), true)
            return false
        }
    }

    /** In the order of the Repos tab: a repository added later can not take over an extension's id. */
    private fun findCatalogItem(id: String, isPlugin: Boolean): OmRegistryItem? =
        repos.asSequence()
            .mapNotNull { catalogs[it] }
            .flatMap { it.items.asSequence() }
            .firstOrNull { it.id == id && it.isPlugin == isPlugin }

    /** The published version of an installed extension, if it is newer. */
    private fun updateFor(id: String, isPlugin: Boolean, installedVersion: String): OmRegistryItem? =
        findCatalogItem(id, isPlugin)?.takeIf { UpdateChecker.isVersionNewer(it.version, installedVersion) }

    /** In a row of its own: next to the other buttons it left no room for the text. */
    private fun makeUpdatePill(item: OmRegistryItem): TextView =
        makePill(getString(R.string.om_ext_update_to_format, item.version), true) {
            confirmAndInstallRemoteItem(item)
        }.apply {
            // Together in the middle: an icon of the view itself would stay at the far left.
            text = withLeadingIcon(text, R.drawable.om_store_update_24dp, currentTextColor)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }

    private fun renderRepos() {
        listContainer.addView(makePill(getString(R.string.om_ext_add_repo), true) {
            showAddRepoDialog()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        })
        for (repoUrl in repos) {
            val card = makeCard()
            val reg = catalogs[repoUrl]
            val isVerified = OmStoreClient.isOfficialRepo(repoUrl)
            card.addView(TextView(this).apply {
                text = reg?.name?.ifBlank { repoUrl } ?: repoUrl
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.textPrimary)
                withVerified(isVerified)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            OmStoreClient.repoOwner(repoUrl)?.let { owner ->
                card.addView(TextView(this).apply {
                    text = owner
                    textSize = 12.5f
                    setTextColor(palette.accentColor)
                    setPadding(0, dp(2), 0, 0)
                    withVerified(isVerified)
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            card.addView(TextView(this).apply {
                text = repoUrl
                textSize = 11.5f
                typeface = Typeface.MONOSPACE
                setTextColor(palette.textSecondary)
                setPadding(0, dp(2), 0, dp(6))
            })
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(TextView(this).apply {
                text = if (reg != null) getString(R.string.om_ext_repo_count_format, reg.items.size)
                else getString(R.string.om_ext_repo_not_loaded)
                textSize = 12f
                setTextColor(palette.accentColor)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(makeRemoveButton(repoUrl) {
                confirmRemove(repoUrl) {
                    repos.remove(repoUrl)
                    catalogs.remove(repoUrl)
                    OmExtensionStorage.saveRepos(filesDir, repos)
                    OmExtensionStorage.saveCatalogCache(filesDir, catalogs)
                    render()
                }
            })
            card.addView(row)
            listContainer.addView(card)
        }
    }

    private fun confirmAndInstallRemoteItem(item: OmRegistryItem) {
        val installedVersion = if (item.isPlugin) {
            OmPluginManager.installedPlugins().firstOrNull { it.manifest.id == item.id }?.manifest?.version
        } else {
            OmThemeManager.installedThemes().firstOrNull { it.manifest.id == item.id }?.manifest?.version
        }
        val perms = if (item.permissions.isEmpty()) getString(R.string.om_ext_no_permissions)
        else item.permissions.joinToString("\n• ", prefix = "• ")
        val shaNote = if (item.sha256 != null) "\n\nSHA-256: ${item.sha256.take(16)}…" else ""
        MaterialAlertDialogBuilder(this)
            .setTitle(item.name)
            .setMessage(getString(R.string.om_ext_install_confirm_format, item.version, item.author, perms) + shaNote)
            .setPositiveButton(installLabel(item, installedVersion)) { _, _ ->
                setBusy(true)
                lifecycleScope.launch {
                    val result = OmStoreClient.downloadAndInstall(
                        // Updating a theme that is not in use must not switch to it.
                        this@OmStoreActivity, item, autoApplyTheme = installedVersion == null
                    )
                    if (!isUiAlive) return@launch
                    setBusy(false)
                    result.onSuccess { ms ->
                        toast(getString(R.string.om_ext_installed_ms, item.name, ms))
                        if (!item.isPlugin) recreateWithResult() else {
                            setResult(RESULT_OK)
                            render()
                            offerProgram(item.id)
                        }
                    }.onFailure { err ->
                        toast(getString(R.string.om_ext_install_failed_format, err.message ?: err.toString()))
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** A plugin with a program is of no use until that program is downloaded too. */
    private fun offerProgram(pluginId: String) {
        val manifest = OmPluginManager.installedPlugins().firstOrNull { it.manifest.id == pluginId }?.manifest ?: return
        if (manifest.tool != null && !OmTools.isReady(this, manifest)) {
            OmToolUi.confirmInstall(this, manifest) { render() }
        } else if (manifest.tool != null) {
            // The new plugin may bring a new program with it.
            lifecycleScope.launch {
                if (OmTools.hasUpdate(this@OmStoreActivity, manifest) == true && isUiAlive) {
                    OmToolUi.installNow(this@OmStoreActivity, manifest) { render() }
                }
            }
        }
    }

    private fun confirmAndInstallLocalFile(file: File) {
        lifecycleScope.launch {
            val preview = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = file.readBytes()
                    bytes to OmPackageSecurity.readPackage(bytes)
                }
            }
            if (!isUiAlive) return@launch
            preview.onFailure { err ->
                toast(getString(R.string.om_ext_install_failed_format, err.message ?: err.toString()))
            }.onSuccess { (bytes, pkg) ->
                val title = pkg.plugin?.name ?: pkg.theme!!.name
                val version = pkg.plugin?.version ?: pkg.theme!!.version
                val author = pkg.plugin?.author ?: pkg.theme!!.author
                val perms = pkg.plugin?.permissions.orEmpty().let {
                    if (it.isEmpty()) getString(R.string.om_ext_no_permissions)
                    else it.joinToString("\n• ", prefix = "• ")
                }
                MaterialAlertDialogBuilder(this@OmStoreActivity)
                    .setTitle(title)
                    .setMessage(getString(R.string.om_ext_install_confirm_format, version, author, perms))
                    .setPositiveButton(R.string.install) { _, _ ->
                        val start = System.nanoTime()
                        val res = if (pkg.plugin != null) {
                            OmPluginManager.installFromBytes(filesDir, bytes)
                        } else {
                            OmThemeManager.installFromBytes(filesDir, bytes, autoApply = true)
                        }
                        val ms = (System.nanoTime() - start) / 1_000_000L
                        res.onSuccess {
                            toast(getString(R.string.om_ext_installed_ms, title, ms))
                            if (pkg.theme != null) recreateWithResult() else {
                                setResult(RESULT_OK)
                                render()
                                offerProgram(pkg.plugin!!.id)
                            }
                        }.onFailure { err ->
                            toast(getString(R.string.om_ext_install_failed_format, err.message ?: err.toString()))
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun importFromUri(uri: Uri) {
        setBusy(true)
        lifecycleScope.launch {
            val tempResult = withContext(Dispatchers.IO) {
                runCatching {
                    val tmp = File(cacheDir, "om_import_${System.currentTimeMillis()}.pkg")
                    contentResolver.openInputStream(uri)?.use { input ->
                        tmp.outputStream().use { out -> input.copyTo(out) }
                    } ?: throw OmFormatException("Cannot open selected file")
                    tmp
                }
            }
            if (!isUiAlive) return@launch
            setBusy(false)
            tempResult.onSuccess { tmp ->
                confirmAndInstallLocalFile(tmp)
            }.onFailure { err ->
                toast(getString(R.string.om_ext_install_failed_format, err.message ?: err.toString()))
            }
        }
    }

    private fun showAddRepoDialog() {
        val input = EditText(this).apply {
            hint = "https://github.com/owner/repo"
            setSingleLine(true)
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_ext_add_repo)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val raw = input.text.toString().trim()
                if (OmStoreClient.normalizeRegistryUrls(raw).isEmpty()) {
                    toast(getString(R.string.om_ext_invalid_repo))
                    return@setPositiveButton
                }
                if (raw !in repos) {
                    repos.add(raw)
                    OmExtensionStorage.saveRepos(filesDir, repos)
                }
                refreshAllRepos()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** [isQuiet]: started by the screen itself, so it neither covers the list nor reports errors. */
    private fun refreshAllRepos(isQuiet: Boolean = false) {
        if (isRefreshing) {
            // The user does not want to wait for the quiet one blindly.
            if (!isQuiet) setBusy(true)
            return
        }
        isRefreshing = true
        if (!isQuiet) setBusy(true)
        lifecycleScope.launch {
            var errors = 0
            val before = catalogs.toMap()
            val asked = repos.toList()
            for (repoUrl in asked) {
                val res = OmStoreClient.fetchRegistry(repoUrl)
                // Removed meanwhile: it must not come back.
                if (repoUrl !in repos) continue
                res.onSuccess { reg -> catalogs[repoUrl] = reg }.onFailure { errors++ }
            }
            isRefreshing = false
            // Its date tells when to look again, so a failed one does not count.
            if (errors < asked.size) OmExtensionStorage.saveCatalogCache(filesDir, catalogs)
            if (!isUiAlive) return@launch
            val isWaiting = isBusy
            setBusy(false)
            tvStatus.isVisible = errors > 0 && isWaiting
            if (errors > 0) tvStatus.text = getString(R.string.om_ext_repo_errors_format, errors)
            // A repository added while this one was running.
            if (repos.any { it !in asked }) refreshAllRepos(isQuiet = !isWaiting)
            if (isWaiting || catalogs != before) render()
        }
    }

    private fun setBusy(busy: Boolean) {
        isBusy = busy
        progressBar.isVisible = busy
    }

    private fun sectionHeader(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(palette.accentColor)
        setPadding(dp(4), dp(8), dp(4), dp(6))
    }

    private fun emptyCard(message: String): TextView = TextView(this).apply {
        text = message
        textSize = 13.5f
        setTextColor(palette.textSecondary)
        setPadding(dp(16), dp(18), dp(16), dp(18))
        gravity = Gravity.CENTER
    }

    private fun recreateWithResult() {
        setResult(RESULT_OK)
        recreate()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val EXTRA_INSTALL_PATH = "om.ext.install_path"
        private const val EXTRA_SEARCH = "om.ext.search"
        private const val EXTRA_SETTINGS = "om.ext.settings"
        private const val EXTRA_TOOL = "om.ext.tool"
        private const val TAB_INSTALLED = 0
        private const val TAB_STORE = 1
        private const val TAB_REPOS = 2
        private const val CATEGORY_ALL = "__all__"
        private const val CATALOG_FRESH_MS = 30L * 60 * 1000
        private const val MENU_IMPORT = 1
        private const val MENU_ADD_REPO = 2
        private const val MENU_REFRESH = 3

        /** [search]: opens the store with it already searched. */
        fun start(context: Context, installPath: String? = null, search: String? = null) {
            val intent = Intent(context, OmStoreActivity::class.java)
            if (search != null) intent.putExtra(EXTRA_SEARCH, search)
            if (installPath != null) intent.putExtra(EXTRA_INSTALL_PATH, installPath)
            context.startActivity(intent)
        }

        /** For the notification of the program of a plugin. */
        fun createToolIntent(context: Context, pluginId: String): Intent =
            Intent(context, OmStoreActivity::class.java).putExtra(EXTRA_TOOL, pluginId)

        fun startSettings(context: Context, pluginId: String) = context.startActivity(
            Intent(context, OmPluginSettingsActivity::class.java).putExtra(EXTRA_SETTINGS, pluginId)
        )
    }
}

/** Only the settings of a plugin, see-through: opened from the app's settings. */
class OmPluginSettingsActivity : OmStoreActivity()
