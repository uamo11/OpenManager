/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.dex

import me.zhanghai.android.files.ui.tintNavigationIconLikeActions
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.widget.SearchView
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.ActivityDexEditorBinding
import me.zhanghai.android.files.databinding.ItemDexClassBinding
import me.zhanghai.android.files.databinding.ItemDexStringBinding
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.util.extraPath
import java.io.File

class DexEditorActivity : AppActivity() {

    private lateinit var binding: ActivityDexEditorBinding
    private lateinit var path: Path
    private var localDexFile: File? = null
    private var lastDexModified: Long = 0L

    private val allClasses = mutableListOf<DexClassModel>()
    private val displayedClasses = mutableListOf<ClassRow>()
    private lateinit var classAdapter: ClassesAdapter

    /** Rows of the Classes tab: packages are folders (see [DexPackageTree]). */
    sealed class ClassRow {
        object Up : ClassRow()
        data class Folder(val folder: DexPackageTree.Folder) : ClassRow()
        data class Class(val model: DexClassModel) : ClassRow()
    }

    private var packageTree = DexPackageTree(emptyList<DexClassModel>()) { it.packageName }
    private var currentPackage = ""
    private val showAsTree: Boolean
        get() = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_TREE, true)

    private val upPackageCallback = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            openPackage(packageTree.parentShown(currentPackage))
        }
    }

    private val allStrings = mutableListOf<DexStringModel>()
    private val displayedStrings = mutableListOf<DexStringModel>()
    private lateinit var stringAdapter: StringsAdapter

    private var activeTab = 0 // 0: Clases, 1: Cadenas
    private var searchQuery = ""

    override fun onResume() {
        super.onResume()
        val dex = localDexFile
        if (dex != null && dex.exists() && dex.lastModified() > lastDexModified && lastDexModified != 0L) {
            loadDex()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityDexEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.appBarLayout.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        binding.rvClasses.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true)
        binding.rvStrings.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true)

        path = intent.extraPath ?: run {
            finish()
            return
        }

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        // After the up option: it can put the layout's untinted (white) arrow back.
        binding.toolbar.tintNavigationIconLikeActions()
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.title = path.fileName.toString()

        activeTab = intent.getIntExtra(EXTRA_INITIAL_TAB, 0)

        setupTabs()
        setupRecyclerViews()
        loadDex()
    }

    private fun setupTabs() {
        val tabClasses = binding.tabLayout.newTab().setText(R.string.dex_tab_classes)
        val tabStrings = binding.tabLayout.newTab().setText(R.string.dex_tab_strings)
        binding.tabLayout.addTab(tabClasses)
        binding.tabLayout.addTab(tabStrings)

        if (activeTab in 0..1) {
            binding.tabLayout.getTabAt(activeTab)?.select()
            updateTabVisibility()
        }

        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                activeTab = tab?.position ?: 0
                updateTabVisibility()
                filterContent()
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })
    }

    private fun updateTabVisibility() {
        if (activeTab == 0) {
            binding.rvClasses.visibility = View.VISIBLE
            binding.rvStrings.visibility = View.GONE
        } else {
            binding.rvClasses.visibility = View.GONE
            binding.rvStrings.visibility = View.VISIBLE
        }
    }

    private fun setupRecyclerViews() {
        classAdapter = ClassesAdapter(
            displayedClasses,
            onClick = { classModel -> openSmaliInCodeEditor(classModel) },
            onLongClick = { classModel -> showClassActionDialog(classModel) },
            onFolder = { pkg -> openPackage(pkg) }
        )
        onBackPressedDispatcher.addCallback(this, upPackageCallback)
        binding.rvClasses.layoutManager = LinearLayoutManager(this)
        binding.rvClasses.adapter = classAdapter

        stringAdapter = StringsAdapter(displayedStrings) { stringModel ->
            showEditStringDialog(stringModel)
        }
        binding.rvStrings.layoutManager = LinearLayoutManager(this)
        binding.rvStrings.adapter = stringAdapter
    }

    private fun loadDex() {
        binding.progressBar.visibility = View.VISIBLE
        binding.tvEmpty.visibility = View.GONE

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val prepared = DexEngine.prepareLocalDexFile(this@DexEditorActivity, path)
                localDexFile = prepared

                val (classes, strings) = DexEngine.parseDexClasses(prepared)

                withContext(Dispatchers.Main) {
                    lastDexModified = prepared.lastModified()
                    allClasses.clear()
                    allClasses.addAll(classes)
                    packageTree = DexPackageTree(allClasses) { it.packageName }
                    // A reload (after editing a class) stays in the same folder when it still exists.
                    if (currentPackage.isNotEmpty() && packageTree.classes(currentPackage).isEmpty() &&
                        packageTree.folders(currentPackage).isEmpty()
                    ) {
                        currentPackage = ""
                    }

                    allStrings.clear()
                    allStrings.addAll(strings)

                    binding.tabLayout.getTabAt(0)?.text = "${getString(R.string.dex_tab_classes)} (${classes.size})"
                    binding.tabLayout.getTabAt(1)?.text = "${getString(R.string.dex_tab_strings)} (${strings.size})"
                    binding.toolbar.subtitle = getString(R.string.om_dex_subtitle_format, classes.size, strings.size)

                    binding.progressBar.visibility = View.GONE
                    filterContent()
                    android.util.Log.i("OMDex", "Loaded classes=${classes.size} strings=${strings.size} rows=${displayedClasses.size}")
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    binding.progressBar.visibility = View.GONE
                    Toast.makeText(this@DexEditorActivity, getString(R.string.om_dex_load_error_format, e.message ?: ""), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun filterContent() {
        val q = searchQuery.trim().lowercase()

        if (activeTab == 0) {
            displayedClasses.clear()
            if (q.isEmpty() && showAsTree) {
                // Folders first, then the classes of this package, like a file list.
                if (currentPackage.isNotEmpty()) displayedClasses.add(ClassRow.Up)
                packageTree.folders(currentPackage).mapTo(displayedClasses) { ClassRow.Folder(it) }
                packageTree.classes(currentPackage).sortedBy { it.simpleName.lowercase() }
                    .mapTo(displayedClasses) { ClassRow.Class(it) }
            } else if (q.isEmpty()) {
                allClasses.mapTo(displayedClasses) { ClassRow.Class(it) }
            } else {
                // A search looks through every package.
                for (cls in allClasses) {
                    if (cls.simpleName.lowercase().contains(q) ||
                        cls.packageName.lowercase().contains(q) ||
                        cls.descriptor.lowercase().contains(q)
                    ) {
                        displayedClasses.add(ClassRow.Class(cls))
                    }
                }
            }
            upPackageCallback.isEnabled = q.isEmpty() && showAsTree && currentPackage.isNotEmpty()
            updatePackageSubtitle()
            classAdapter.notifyDataSetChanged()
            binding.tvEmpty.visibility = if (displayedClasses.isEmpty()) View.VISIBLE else View.GONE
        } else {
            displayedStrings.clear()
            if (q.isEmpty()) {
                displayedStrings.addAll(allStrings)
            } else {
                for (str in allStrings) {
                    if (str.value.lowercase().contains(q)) {
                        displayedStrings.add(str)
                    }
                }
            }
            stringAdapter.notifyDataSetChanged()
            binding.tvEmpty.visibility = if (displayedStrings.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun openPackage(pkg: String) {
        currentPackage = pkg
        filterContent()
        binding.rvClasses.scrollToPosition(0)
        android.util.Log.i("OMDex", "Package '${pkg}' rows=${displayedClasses.size}")
    }

    private fun updatePackageSubtitle() {
        if (allClasses.isEmpty()) return
        binding.toolbar.subtitle = if (activeTab == 0 && showAsTree && currentPackage.isNotEmpty() && searchQuery.isBlank()) {
            currentPackage
        } else {
            getString(R.string.om_dex_subtitle_format, allClasses.size, allStrings.size)
        }
    }

    private fun openClassEditor(classModel: DexClassModel, initialTab: Int = 0) {
        val dex = localDexFile ?: return
        val intent = Intent(this, DexClassEditorActivity::class.java).apply {
            extraPath = path
            putExtra(DexClassEditorActivity.EXTRA_DEX_PATH, dex.absolutePath)
            putExtra(DexClassEditorActivity.EXTRA_CLASS_DESCRIPTOR, classModel.descriptor)
            putExtra(DexClassEditorActivity.EXTRA_CLASS_NAME, classModel.simpleName)
            putExtra(DexClassEditorActivity.EXTRA_PACKAGE_NAME, classModel.packageName)
            putExtra(DexClassEditorActivity.EXTRA_INITIAL_TAB, initialTab)
        }
        startActivity(intent)
    }

    /** A tap on a class: its smali in the full code editor; saving there compiles it (MT Manager). */
    private fun openSmaliInCodeEditor(classModel: DexClassModel) {
        val dex = localDexFile ?: return
        binding.progressBar.visibility = View.VISIBLE
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching { DexSmaliEditing.prepare(this@DexEditorActivity, dex, classModel.descriptor, path) }
            }
            binding.progressBar.visibility = View.GONE
            file.onSuccess { startActivity(DexSmaliEditing.editorIntent(this@DexEditorActivity, it)) }
                .onFailure {
                    Toast.makeText(this@DexEditorActivity, getString(R.string.om_error_format, it.message ?: ""), Toast.LENGTH_LONG).show()
                }
        }
    }

    private fun showClassActionDialog(classModel: DexClassModel) {
        val options = arrayOf(
            getString(R.string.dex_tab_smali),
            getString(R.string.dex_tab_java),
            getString(R.string.dex_tab_methods),
            getString(R.string.dex_tab_fields),
            getString(R.string.dex_tab_class_details)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(classModel.simpleName)
            .setItems(options) { _, which ->
                if (which == 0) {
                    openSmaliInCodeEditor(classModel)
                    return@setItems
                }
                val targetTab = when (which) {
                    0 -> 0 // Smali
                    1 -> 4 // Java
                    2 -> 1 // Methods
                    3 -> 2 // Fields
                    4 -> 3 // Details
                    else -> 0
                }
                openClassEditor(classModel, targetTab)
            }
            .show()
    }

    private fun showEditStringDialog(stringModel: DexStringModel) {
        val editText = EditText(this).apply {
            setText(stringModel.value)
            setSelection(stringModel.value.length)
            setPadding(40, 30, 40, 30)
            textSize = 13.5f
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.om_dex_edit_string_title, stringModel.index))
            .setView(editText)
            .setPositiveButton(R.string.save) { _, _ ->
                val newValue = editText.text.toString()
                stringModel.value = newValue
                stringAdapter.notifyDataSetChanged()
                Toast.makeText(this, R.string.om_dex_string_changed, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.dex_editor_menu, menu)

        val searchItem = menu.findItem(R.id.action_search)
        val searchView = searchItem?.actionView as? SearchView
        searchView?.queryHint = getString(R.string.search)
        searchView?.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                searchQuery = query ?: ""
                filterContent()
                return true
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                searchQuery = newText ?: ""
                filterContent()
                return true
            }
        })

        menu.findItem(R.id.action_dex_tree)?.isChecked = showAsTree
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> {
                finish()
                return true
            }
            R.id.action_save -> {
                saveDex()
                return true
            }
            R.id.action_dex_tree -> {
                val tree = !showAsTree
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_TREE, tree).apply()
                item.isChecked = tree
                currentPackage = ""
                filterContent()
                return true
            }
            R.id.action_export_java -> {
                exportAllJavaSources()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    private fun exportAllJavaSources() {
        val dex = localDexFile ?: return
        if (!dex.exists()) {
            Toast.makeText(this, R.string.om_dex_not_exists, Toast.LENGTH_SHORT).show()
            return
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dex_export_java_sources)
            .setMessage(getString(R.string.om_dex_export_confirm_format, allClasses.size))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val baseName = path.fileName.toString().removeSuffix(".dex").removeSuffix(".apk")
                val parentDir = if (path.isLinuxPath) path.toFile().parentFile ?: cacheDir else cacheDir
                val outZip = File(parentDir, "${baseName}_java_sources.zip")

                binding.progressBar.visibility = View.VISIBLE
                val progressDialog = MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.dex_decompile_progress)
                    .setMessage(R.string.om_dex_decompile_starting)
                    .setCancelable(false)
                    .create()
                progressDialog.show()

                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        JadxDecompilerEngine.decompileToZip(dex, outZip) { current, total, clsName ->
                            if (current % 15 == 0 || current == total) {
                                lifecycleScope.launch(Dispatchers.Main) {
                                    progressDialog.setMessage(getString(R.string.om_dex_decompile_class_format, current, total, clsName))
                                }
                            }
                        }

                        withContext(Dispatchers.Main) {
                            progressDialog.dismiss()
                            binding.progressBar.visibility = View.GONE
                            MaterialAlertDialogBuilder(this@DexEditorActivity)
                                .setTitle(R.string.dex_export_java_sources)
                                .setMessage(getString(R.string.dex_decompile_success, outZip.name))
                                .setPositiveButton(android.R.string.ok, null)
                                .show()
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        withContext(Dispatchers.Main) {
                            progressDialog.dismiss()
                            binding.progressBar.visibility = View.GONE
                            Toast.makeText(this@DexEditorActivity, getString(R.string.om_dex_decompile_error_format, e.message ?: ""), Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun saveDex() {
        val dex = localDexFile ?: run {
            Toast.makeText(this, R.string.om_dex_no_file_loaded, Toast.LENGTH_SHORT).show()
            return
        }
        if (!dex.exists()) {
            Toast.makeText(this, R.string.om_dex_not_exists, Toast.LENGTH_SHORT).show()
            return
        }
        if (!path.isLinuxPath) {
            binding.progressBar.visibility = View.VISIBLE
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val bytes = dex.readBytes()
                    FileJobService.write(path, bytes, this@DexEditorActivity) { success ->
                        binding.progressBar.visibility = View.GONE
                        if (success) {
                            Toast.makeText(this@DexEditorActivity, R.string.dex_save_success, Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this@DexEditorActivity, R.string.om_dex_write_dest_error, Toast.LENGTH_LONG).show()
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                    withContext(Dispatchers.Main) {
                        binding.progressBar.visibility = View.GONE
                        Toast.makeText(this@DexEditorActivity, getString(R.string.om_error_format, e.message ?: ""), Toast.LENGTH_LONG).show()
                    }
                }
            }
        } else {
            Toast.makeText(this, R.string.dex_save_success, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val EXTRA_INITIAL_TAB = "extra_initial_tab"
        private const val PREFS = "om_dex_editor"
        private const val KEY_TREE = "packages_as_folders"
    }

    inner class ClassesAdapter(
        private val items: List<ClassRow>,
        private val onClick: (DexClassModel) -> Unit,
        private val onLongClick: (DexClassModel) -> Unit,
        private val onFolder: (String) -> Unit
    ) : RecyclerView.Adapter<ClassesAdapter.ViewHolder>() {

        inner class ViewHolder(val binding: ItemDexClassBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val b = ItemDexClassBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return ViewHolder(b)
        }

        private fun badge(holder: ViewHolder, letter: String, color: Int) {
            val view = holder.binding.tvClassBadge
            view.text = letter
            val bg = view.background as? GradientDrawable
                ?: GradientDrawable().apply { shape = GradientDrawable.OVAL }
            bg.setColor(color)
            view.background = bg
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            when (val row = items[position]) {
                is ClassRow.Up -> with(holder.binding) {
                    badge(holder, "↑", FOLDER_COLOR)
                    tvClassName.text = ".."
                    tvClassPackage.text = DexPackageTree.parentOf(currentPackage).ifEmpty { "/" }
                    tvAccessFlags.text = ""
                    tvClassDetails.text = ""
                    root.setOnClickListener { onFolder(packageTree.parentShown(currentPackage)) }
                    root.setOnLongClickListener(null)
                }
                is ClassRow.Folder -> with(holder.binding) {
                    badge(holder, "P", FOLDER_COLOR)
                    tvClassName.text = row.folder.label
                    tvClassPackage.text = row.folder.fullName
                    tvAccessFlags.text = ""
                    tvClassDetails.text = getString(R.string.om_dex_folder_classes_format, row.folder.classCount)
                    root.setOnClickListener { onFolder(row.folder.fullName) }
                    root.setOnLongClickListener(null)
                }
                is ClassRow.Class -> with(holder.binding) {
                    val item = row.model
                    badge(holder, item.badgeLetter, item.badgeColor)
                    tvClassName.text = item.simpleName
                    tvClassPackage.text = if (item.packageName.isNotEmpty()) item.packageName else "<default package>"
                    tvAccessFlags.text = item.accessFlagsString

                    val superName = formatType(item.superclass)
                    val superStr = if (superName.isNotEmpty() && superName != "java.lang.Object") "extends $superName  •  " else ""
                    tvClassDetails.text = getString(R.string.om_dex_class_details_format, superStr, item.methodCount, item.fieldCount)

                    root.setOnClickListener { onClick(item) }
                    root.setOnLongClickListener {
                        onLongClick(item)
                        true
                    }
                }
            }
        }

        override fun getItemCount(): Int = items.size
    }

    private val FOLDER_COLOR = android.graphics.Color.parseColor("#F9A825")

    inner class StringsAdapter(
        private val items: List<DexStringModel>,
        private val onClick: (DexStringModel) -> Unit
    ) : RecyclerView.Adapter<StringsAdapter.ViewHolder>() {

        inner class ViewHolder(val binding: ItemDexStringBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val b = ItemDexStringBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return ViewHolder(b)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            with(holder.binding) {
                tvStringIndex.text = "#%04d".format(item.index)
                tvStringValue.text = item.value
                btnEditString.setOnClickListener { onClick(item) }
                root.setOnClickListener { onClick(item) }
            }
        }

        override fun getItemCount(): Int = items.size
    }
}
