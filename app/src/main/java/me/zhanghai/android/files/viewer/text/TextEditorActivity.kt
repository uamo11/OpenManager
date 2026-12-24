/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.graphics.ColorUtils
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.commitNow
import java.io.File
import java.lang.ref.WeakReference
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.TextEditorActivityBinding
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.putArgs

/**
 * The text editor's window. Like MT Manager's it holds several files: the list on the left
 * (swipe from the edge or tap the file name) switches between them, closes them, and
 * "Minimize" goes back to the files keeping them open; a file opened then joins the list.
 */
class TextEditorActivity : AppActivity() {
    private lateinit var binding: TextEditorActivityBinding

    /** The open documents, in the order they were opened. */
    private val documents = mutableListOf<TextEditorFragment>()
    private var current: TextEditorFragment? = null
    private var nextTag = 0

    /** Set by Minimize: a file opened from now on is added here instead of a new window. */
    private var minimized = false

    private lateinit var adapter: OpenFilesAdapter

    /** Back with several files open closes the shown one (unsaved text still asks first). */
    private val closeCurrentCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            current?.let { closeDocument(it) }
        }
    }

    private val closeDrawerCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)

        if (savedInstanceState == null && forwardToMinimizedEditor()) return

        binding = TextEditorActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Each document lays out its own bars, so every one of them gets the whole insets (a
        // hidden one would otherwise keep them from the next on older Android versions).
        for (group in listOf<ViewGroup>(binding.drawerLayout, binding.documentContainer)) {
            ViewCompat.setOnApplyWindowInsetsListener(group) { view, insets ->
                val group2 = view as ViewGroup
                for (i in 0 until group2.childCount) {
                    ViewCompat.dispatchApplyWindowInsets(group2.getChildAt(i), WindowInsetsCompat(insets))
                }
                insets
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.openFilesPanel) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.openFilesHeader.updatePadding(top = bars.top)
            view.updatePadding(bottom = bars.bottom)
            insets
        }
        setupOpenFilesPanel()

        // Registered before the documents' own callbacks, so theirs (unsaved text, search) win.
        onBackPressedDispatcher.addCallback(this, closeCurrentCallback)
        onBackPressedDispatcher.addCallback(this, closeDrawerCallback)

        if (savedInstanceState == null) {
            // Opened without a file (side bar "Text editor"): start a new, untitled document
            // instead of closing at once.
            if (intent.extraPath == null) {
                val draft = createDraft(this)
                if (draft == null) {
                    finish()
                    return
                }
                intent.extraPath = draft
                intent.putExtra(EXTRA_DRAFT, true)
            }
            openDocument(intent)
        } else {
            nextTag = savedInstanceState.getInt(STATE_NEXT_TAG)
            val tags = savedInstanceState.getStringArrayList(STATE_TAGS).orEmpty()
            for (tag in tags) {
                (supportFragmentManager.findFragmentByTag(tag) as? TextEditorFragment)?.let { documents += it }
            }
            current = supportFragmentManager.findFragmentByTag(savedInstanceState.getString(STATE_CURRENT))
                as? TextEditorFragment ?: documents.lastOrNull()
            onDocumentsChanged()
        }
        live = WeakReference(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_NEXT_TAG, nextTag)
        outState.putStringArrayList(STATE_TAGS, ArrayList(documents.mapNotNull { it.tag }))
        outState.putString(STATE_CURRENT, current?.tag)
    }

    override fun onResume() {
        super.onResume()
        minimized = false
    }

    override fun onDestroy() {
        if (live?.get() === this) live = null
        super.onDestroy()
    }

    /**
     * Another file opened while this window is minimized in the same task: it goes to the open
     * window (onNewIntent), and this new one closes. Files sent by other apps live in their task
     * and open as before.
     */
    private fun forwardToMinimizedEditor(): Boolean {
        val open = live?.get() ?: return false
        if (open === this || open.isFinishing || open.isDestroyed || !open.minimized) return false
        if (open.taskId != taskId || openedFromOtherApp) return false
        // Already forwarded once and still a new window: open here, never bounce again.
        if (intent.getBooleanExtra(EXTRA_FORWARDED, false)) return false
        val forward = Intent(intent).apply {
            component = android.content.ComponentName(this@TextEditorActivity, TextEditorActivity::class.java)
            flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            putExtra(EXTRA_FORWARDED, true)
        }
        // Finished first, so the system brings the open window forward and not this one. The open
        // window starts it: some Android versions launch from a finishing activity in a new task
        // as a new instance, which then forwarded again, in a loop.
        finish()
        overridePendingTransition(0, 0)
        open.startActivity(forward)
        return true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The side bar's "Text editor" only shows the open window again.
        if (intent.extraPath == null) return
        openDocument(intent)
    }

    /** Shows the document of [intent]'s file, opening it if it is not open yet. */
    fun openDocument(intent: Intent) {
        val path = intent.extraPath ?: return
        val isDraft = intent.getBooleanExtra(EXTRA_DRAFT, false)
        val existing = if (isDraft) null else documents.firstOrNull { it.documentPath == path }
        if (existing != null) {
            showDocument(existing)
            val line = intent.getIntExtra("EXTRA_GOTO_LINE", -1)
            if (line > 0) existing.goToLine(line)
            return
        }
        val fragment = TextEditorFragment().putArgs(TextEditorFragment.Args(Intent(intent)))
        val previous = current
        supportFragmentManager.commitNow {
            previous?.let { hide(it) }
            add(R.id.documentContainer, fragment, "doc_" + nextTag++)
        }
        documents += fragment
        current = fragment
        onDocumentsChanged()
    }

    private fun showDocument(fragment: TextEditorFragment) {
        val previous = current
        if (previous === fragment) return
        supportFragmentManager.commitNow {
            previous?.let { hide(it) }
            show(fragment)
        }
        current = fragment
        onDocumentsChanged()
        ViewCompat.requestApplyInsets(binding.documentContainer)
    }

    /**
     * Closes [fragment] when another document stays open, and shows the one before it. False
     * when it is the last one: the caller closes the window as before.
     */
    fun closeDocument(fragment: TextEditorFragment): Boolean {
        if (!::binding.isInitialized || documents.size <= 1 || fragment !in documents) return false
        val index = documents.indexOf(fragment)
        documents.remove(fragment)
        val next = if (fragment === current) documents[(index - 1).coerceAtLeast(0)] else current
        supportFragmentManager.commitNow {
            remove(fragment)
            if (fragment === current && next != null) show(next)
        }
        current = next
        onDocumentsChanged()
        ViewCompat.requestApplyInsets(binding.documentContainer)
        return true
    }

    val documentCount: Int
        get() = documents.size

    /** The list of open files, from a document (its file name in the status strip). */
    fun showOpenFiles() {
        if (::binding.isInitialized) binding.drawerLayout.openDrawer(GravityCompat.START)
    }

    /** Called by a document when its name or its unsaved state changes. */
    fun onDocumentStateChanged() {
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()
    }

    private fun onDocumentsChanged() {
        closeCurrentCallback.isEnabled = documents.size > 1
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()
        if (BuildConfig.DEBUG) {
            Log.i(
                "OMEditorDocs",
                "docs=${documents.size} current=${current?.documentPath?.fileName} " +
                    "all=${documents.joinToString(",") { it.documentPath?.fileName.toString() }}"
            )
        }
    }

    private fun setupOpenFilesPanel() {
        adapter = OpenFilesAdapter()
        binding.openFilesList.adapter = adapter
        binding.closeAllButton.setOnClickListener { closeAll() }
        binding.minimizeButton.setOnClickListener { minimize() }
        // Opened only from the file name or the menu, never by a swipe: an edge swipe took the
        // touch meant to select a word at the line start, and with gesture navigation the same
        // swipe is the system's back.
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.START)
        binding.drawerLayout.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerStateChanged(newState: Int) {
                if (newState != DrawerLayout.STATE_IDLE) adapter.notifyDataSetChanged()
            }

            override fun onDrawerOpened(drawerView: View) {
                // Added again, so it is above the documents' callbacks: back closes the list.
                closeDrawerCallback.remove()
                onBackPressedDispatcher.addCallback(this@TextEditorActivity, closeDrawerCallback)
                closeDrawerCallback.isEnabled = true
                // Open: a swipe may close it.
                binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, GravityCompat.START)
                current?.hideKeyboard()
                if (BuildConfig.DEBUG) Log.i("OMEditorDocs", "panel open docs=${documents.size}")
            }

            override fun onDrawerClosed(drawerView: View) {
                closeDrawerCallback.isEnabled = false
                binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.START)
            }
        })
    }

    /** Closes every saved file; the first one with unsaved text is shown and asks. */
    private fun closeAll() {
        binding.drawerLayout.closeDrawer(GravityCompat.START)
        val unsaved = documents.filter { it.hasUnsavedChanges }
        if (unsaved.isEmpty()) {
            for (document in documents.toList()) {
                if (!closeDocument(document)) document.requestClose()
            }
            return
        }
        for (document in documents.toList()) {
            if (document !in unsaved) closeDocument(document)
        }
        showDocument(unsaved.first())
        unsaved.first().requestClose()
    }

    /** Back to the files, the open ones kept here (MT Manager). */
    private fun minimize() {
        binding.drawerLayout.closeDrawer(GravityCompat.START, false)
        current?.hideKeyboard()
        minimized = true
        if (BuildConfig.DEBUG) Log.i("OMEditorDocs", "minimized docs=${documents.size}")
        if (openedFromOtherApp || isTaskRoot) {
            moveTaskToBack(true)
        } else {
            startActivity(
                Intent(this, FileListActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        val fragment = current
        if (fragment != null && fragment.onSupportNavigateUp()) return true
        if (fragment != null && closeDocument(fragment)) return true
        return super.onSupportNavigateUp()
    }

    private inner class OpenFilesAdapter : BaseAdapter() {
        override fun getCount(): Int = documents.size
        override fun getItem(position: Int): Any = documents[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(R.layout.text_editor_open_file_item, parent, false)
            val document = documents[position]
            val isCurrent = document === current
            val accent = getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
            val name = document.documentName
            view.findViewById<TextView>(R.id.openFileName).apply {
                text = if (document.hasUnsavedChanges) "*$name" else name
                setTextColor(if (isCurrent) accent else getColorByAttr(android.R.attr.textColorPrimary))
                setTypeface(null, if (isCurrent) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            }
            view.findViewById<TextView>(R.id.openFilePath).text =
                if (document.isDraftDocument) "" else document.documentPath?.toString().orEmpty()
            view.findViewById<ImageView>(R.id.openFileIcon).apply {
                setImageResource(if (isCurrent) R.drawable.edit_icon else R.drawable.file_document_icon)
                imageTintList = ColorStateList.valueOf(
                    if (isCurrent) accent else getColorByAttr(android.R.attr.textColorSecondary)
                )
            }
            // On the row itself: a ListView's item click never fires for rows with a button.
            view.setOnClickListener {
                showDocument(document)
                binding.drawerLayout.closeDrawer(GravityCompat.START)
            }
            view.findViewById<ImageButton>(R.id.openFileClose).apply {
                isFocusable = false
                contentDescription = getString(R.string.om_text_editor_close_file, name)
                setOnClickListener {
                    if (document !== current) showDocument(document)
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    document.requestClose()
                }
            }
            val radius = 12 * resources.displayMetrics.density
            val shape = GradientDrawable().apply {
                cornerRadius = radius
                setColor(if (isCurrent) ColorUtils.setAlphaComponent(accent, 0x24) else 0)
            }
            val mask = GradientDrawable().apply {
                cornerRadius = radius
                setColor(0xFFFFFFFF.toInt())
            }
            view.background = RippleDrawable(
                ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 0x33)), shape, mask
            )
            return view
        }
    }

    companion object {
        /** Boolean: a text made from something else (the Java of a class), which is not saved back. */
        const val EXTRA_ONLY_TO_READ = "com.y.om.extra.EDITOR_ONLY_TO_READ"
        /** Boolean: the file is a scratch file for a new document ("Save" asks where). */
        const val EXTRA_DRAFT = "com.y.om.extra.EDITOR_DRAFT"
        /** String: folder suggested by "Save as" for a new document (the open panel). */
        const val EXTRA_TARGET_DIR = "com.y.om.extra.EDITOR_TARGET_DIR"

        private const val STATE_TAGS = "open_documents"
        private const val STATE_CURRENT = "current_document"
        private const val EXTRA_FORWARDED = "om.text_editor.forwarded"
        private const val STATE_NEXT_TAG = "next_document_tag"

        private const val DRAFT_DIR = "editor_drafts"
        private const val DRAFT_MAX_AGE_MS = 3L * 24 * 60 * 60 * 1000

        /** The editor window that is open, for files opened while it is minimized. */
        private var live: WeakReference<TextEditorActivity>? = null

        /** An empty scratch file in the app's private storage; old leftovers are removed. */
        fun createDraft(context: Context): Path? = try {
            val dir = File(context.filesDir, DRAFT_DIR).apply { mkdirs() }
            val now = System.currentTimeMillis()
            dir.listFiles()?.forEach { if (now - it.lastModified() > DRAFT_MAX_AGE_MS) it.delete() }
            val file = File(dir, "untitled-$now.txt")
            file.createNewFile()
            Paths.get(file.absolutePath)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }

        /** Removes a scratch file made by [createDraft] (never anything else). */
        fun deleteDraft(path: Path) {
            try {
                if (!path.isLinuxPath) return
                val file = path.toFile()
                if (file.parentFile?.name == DRAFT_DIR && file.name.startsWith("untitled-")) file.delete()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
}
