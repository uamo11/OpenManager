/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.Environment
import android.provider.MediaStore
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.Log
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContract
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.vault.VaultAuth.secure
import java.io.File
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPathList
import java.util.concurrent.atomic.AtomicInteger

/**
 * The vault: its videos with their real names and thumbnails (decrypted in memory only), + to
 * import, tap to play, long press for Export to MP4 / Rename / Delete. Locks (keys wiped) as soon
 * as it leaves the foreground; coming back asks again.
 */
class VaultActivity : VaultBaseActivity() {
    private data class Item(val file: File, val meta: VaultMeta, val thumb: Bitmap?)

    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyView: View
    private lateinit var fab: FloatingActionButton
    private lateinit var progressView: View
    private lateinit var progressText: TextView
    private lateinit var progressBar: LinearProgressIndicator
    private lateinit var skipButton: View
    /** When the current re-encode step started, for the time left. */
    private var stepKey = ""
    private var stepStartMs = 0L

    private val items = mutableListOf<Item>()
    private val adapter = Adapter()
    private var authorizing = false
    private var pendingImport: List<Uri>? = null
    private var importer: VaultImporter? = null
    private val loadGeneration = AtomicInteger()

    private val onLocked: () -> Unit = { clearItems() }

    private val pickVideos = registerForActivityResult(PickVideosContract()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        pendingImport = uris
        if (VaultSession.isUnlocked) confirmImport()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.vault_activity)
        setSupportActionBar(findViewById<Toolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        setTitle(R.string.om_vault_title)
        recyclerView = findViewById(R.id.recyclerView)
        emptyView = findViewById(R.id.emptyView)
        fab = findViewById(R.id.fab)
        progressView = findViewById(R.id.progressView)
        progressText = findViewById(R.id.progressText)
        progressBar = findViewById(R.id.progressBar)
        skipButton = findViewById(R.id.skipButton)
        skipButton.setOnClickListener {
            importer?.skipCurrent?.set(true)
            skipButton.isEnabled = false
        }
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter
        fab.setOnClickListener {
            if (importer == null) pickVideos.launch(Unit)
        }
        VaultSession.addLockListener(onLocked)
    }

    override fun onDestroy() {
        VaultSession.removeLockListener(onLocked)
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        if (!VaultConfig.isSetUp(this) || !VaultConfig.isActive(this)) {
            finish()
            return
        }
        if (VaultSession.isUnlocked) {
            if (items.isEmpty()) load()
            return
        }
        clearItems()
        recyclerView.visibility = View.INVISIBLE
        fab.visibility = View.INVISIBLE
        if (authorizing) return
        authorizing = true
        VaultAuth.unlock(this) { ok ->
            authorizing = false
            if (!ok) {
                finish()
                return@unlock
            }
            recyclerView.visibility = View.VISIBLE
            fab.visibility = View.VISIBLE
            load()
            if (pendingImport != null) confirmImport()
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(Menu.NONE, MENU_LOCK, Menu.NONE, R.string.om_vault_lock)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        menu.add(Menu.NONE, MENU_SETTINGS, Menu.NONE, R.string.om_vault_settings_title)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> {
            finish()
            true
        }
        MENU_LOCK -> {
            VaultSession.lock()
            finish()
            true
        }
        MENU_SETTINGS -> {
            startActivity(android.content.Intent(this, VaultSettingsActivity::class.java))
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    private fun clearItems() {
        loadGeneration.incrementAndGet()
        // Thumbnails are dropped, not recycled: a row may still draw one this frame.
        items.clear()
        adapter.notifyDataSetChanged()
    }

    private fun load() {
        val generation = loadGeneration.incrementAndGet()
        val dir = VaultConfig.dir(this)
        VaultAuth.background(this, {
            val loaded = mutableListOf<Item>()
            dir.listFiles { f -> f.isFile && f.name.endsWith(".om4") }?.forEach { f ->
                try {
                    val ref = VaultSession.open(f)
                    try {
                        val thumb = ref.thumbnail()?.let { bytes ->
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size).also { bytes.fill(0) }
                        }
                        loaded += Item(f, ref.meta, thumb)
                    } finally {
                        ref.close()
                    }
                } catch (e: VaultException) {
                    Log.w(TAG, "skipped ${f.name}: ${e.code}")
                }
            }
            loaded.sortByDescending { it.meta.addedMs }
            loaded
        }) { loaded ->
            if (generation != loadGeneration.get() || !VaultSession.isUnlocked) return@background
            items.clear()
            items += loaded
            adapter.notifyDataSetChanged()
            emptyView.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            if (BuildConfig.DEBUG) Log.i(TAG, "list items=${items.size}")
        }
    }

    private fun confirmImport() {
        val uris = pendingImport ?: return
        pendingImport = null
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        val pad = (20 * resources.displayMetrics.density).toInt()
        box.setPadding(pad, pad / 2, pad, 0)
        val deleteOriginals = CheckBox(this)
        deleteOriginals.setText(R.string.om_vault_delete_originals)
        deleteOriginals.isChecked = VaultConfig.deleteOriginals(this)
        box.addView(deleteOriginals)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_vault_import)
            .setMessage(getString(R.string.om_vault_import_count, uris.size))
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ -> startImport(uris, deleteOriginals.isChecked) }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .secure()
            .show()
    }

    private fun startImport(uris: List<Uri>, deleteOriginals: Boolean) {
        val job = VaultImporter(applicationContext)
        importer = job
        progressView.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        progressText.text = getString(R.string.om_vault_importing, 1, uris.size)
        VaultSession.jobStarted()
        Thread({
            val result = try {
                job.importAll(uris, deleteOriginals) { index, step ->
                    runOnUiThread { showStep(index, uris.size, step) }
                }
            } finally {
                VaultSession.jobEnded()
            }
            runOnUiThread {
                importer = null
                if (isDestroyed) return@runOnUiThread
                progressView.visibility = View.GONE
                skipButton.visibility = View.GONE
                val message = StringBuilder(
                    getString(
                        R.string.om_vault_import_done, result.imported, result.failed,
                        Formatter.formatShortFileSize(this, result.savedBytes)
                    )
                )
                if (result.originalsNotDeleted > 0) {
                    message.append('\n').append(getString(R.string.om_vault_originals_not_deleted, result.originalsNotDeleted))
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                if (VaultSession.isUnlocked) load()
            }
        }, "om-vault-import").start()
    }

    private fun showStep(index: Int, total: Int, step: VaultImporter.Step) {
        if (isDestroyed) return
        val head = getString(R.string.om_vault_importing, index + 1, total)
        val (line, percent) = when (step) {
            is VaultImporter.Step.Compressing -> getString(R.string.om_vault_compressing, step.percent) to step.percent
            is VaultImporter.Step.Smoothing -> getString(R.string.om_vault_smoothing, step.percent) to step.percent
            is VaultImporter.Step.Encrypting -> getString(R.string.om_vault_encrypting, step.percent) to step.percent
        }
        val reencoding = step is VaultImporter.Step.Compressing || step is VaultImporter.Step.Smoothing
        val key = "$index:${step.javaClass.simpleName}"
        if (key != stepKey) {
            stepKey = key
            stepStartMs = SystemClock.elapsedRealtime()
            skipButton.isEnabled = true
        }
        // Re-encoding a long video takes minutes: say how long, and offer to store it as it is.
        skipButton.visibility = if (reencoding) View.VISIBLE else View.GONE
        val left = if (reencoding) timeLeft(percent) else null
        progressText.text = if (left != null) "$head · $line · $left" else "$head · $line"
        progressBar.isIndeterminate = false
        progressBar.setProgressCompat(percent, true)
    }

    private fun timeLeft(percent: Int): String? {
        val elapsed = SystemClock.elapsedRealtime() - stepStartMs
        if (percent < 2 || elapsed < 3_000) return null
        val leftMs = elapsed * (100 - percent) / percent
        val text = DateUtils.formatElapsedTime(leftMs / 1000)
        return getString(R.string.om_vault_time_left, text)
    }

    private fun play(item: Item) {
        startActivity(VaultPlayerActivity.intent(this, item.file, item.meta.name))
    }

    private fun showActions(item: Item) {
        val actions = arrayOf(
            getString(R.string.om_vault_export),
            getString(R.string.om_vault_rename),
            getString(R.string.om_vault_delete)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(item.meta.name)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> export(item)
                    1 -> rename(item)
                    2 -> delete(item)
                }
            }
            .create()
            .secure()
            .show()
    }

    private fun exportName(meta: VaultMeta): String {
        val name = meta.name.replace('/', '_').ifBlank { "video.mp4" }
        if (!meta.reencoded || name.endsWith(".mp4", ignoreCase = true)) return name
        return name.substringBeforeLast('.', name) + ".mp4"
    }

    private fun export(item: Item) {
        val name = exportName(item.meta)
        VaultSession.jobStarted()
        val wait = VaultAuth.progress(this)
        VaultAuth.background(this, {
            try {
                exportBlocking(item.file, name)
            } finally {
                VaultSession.jobEnded()
            }
        }) { where ->
            wait.dismiss()
            if (where != null) {
                Toast.makeText(this, getString(R.string.om_vault_exported, where), Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, getString(R.string.om_vault_error, OmVaultNative.Code.IO), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Decrypts to Download (a path when the app may write there, else MediaStore); the place, or null. */
    private fun exportBlocking(file: File, name: String): String? {
        val ref = try {
            VaultSession.open(file)
        } catch (e: VaultException) {
            return null
        }
        try {
            @Suppress("DEPRECATION")
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (downloads.isDirectory && downloads.canWrite()) {
                var dst = File(downloads, name)
                var n = 1
                while (dst.exists() || File(dst.path + ".part").exists()) {
                    val base = name.substringBeforeLast('.', name)
                    val ext = name.substringAfterLast('.', "")
                    dst = File(downloads, if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext")
                    n++
                }
                return if (ref.export(dst, null) == OmVaultNative.Code.OK) dst.path else null
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            val ok = runCatching {
                contentResolver.openOutputStream(uri)!!.use { out ->
                    val buffer = ByteArray(1 shl 20)
                    var position = 0L
                    while (true) {
                        val n = ref.read(position, buffer, 0, buffer.size)
                        if (n < 0) throw VaultException(-n)
                        if (n == 0) break
                        out.write(buffer, 0, n)
                        position += n
                    }
                    buffer.fill(0)
                }
            }.isSuccess
            if (!ok) {
                contentResolver.delete(uri, null, null)
                return null
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            return "${Environment.DIRECTORY_DOWNLOADS}/$name"
        } finally {
            ref.close()
        }
    }

    private fun rename(item: Item) {
        val edit = EditText(this)
        edit.setText(item.meta.name)
        edit.isSingleLine = true
        val dot = item.meta.name.lastIndexOf('.')
        edit.setSelection(0, if (dot > 0) dot else item.meta.name.length)
        val box = LinearLayout(this)
        val pad = (20 * resources.displayMetrics.density).toInt()
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(edit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_vault_rename)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val newName = edit.text.toString().trim().take(VaultMeta.MAX_NAME)
                if (newName.isEmpty() || newName == item.meta.name) return@setPositiveButton
                VaultAuth.background(this, {
                    VaultSession.rewriteMeta(item.file, item.meta.copy(name = newName).toJson())
                }) { code ->
                    if (code != OmVaultNative.Code.OK) {
                        Toast.makeText(this, VaultAuth.errorText(this, code), Toast.LENGTH_SHORT).show()
                    }
                    load()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .secure()
            .show()
    }

    private fun delete(item: Item) {
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.om_vault_delete_confirm, item.meta.name))
            .setPositiveButton(R.string.om_vault_delete) { _, _ ->
                item.file.delete()
                load()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .secure()
            .show()
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.vault_item, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            holder.name.text = item.meta.name
            val parts = mutableListOf(Formatter.formatShortFileSize(this@VaultActivity, item.meta.size))
            if (item.meta.width > 0 && item.meta.height > 0) parts += "${item.meta.width}×${item.meta.height}"
            if (item.meta.codec.isNotEmpty()) parts += item.meta.codec.uppercase()
            holder.details.text = parts.joinToString(" · ")
            holder.duration.text = formatDuration(item.meta.durationMs)
            holder.duration.visibility = if (item.meta.durationMs > 0) View.VISIBLE else View.GONE
            holder.thumbnail.setImageBitmap(item.thumb)
            holder.itemView.setOnClickListener { play(item) }
            holder.itemView.setOnLongClickListener {
                showActions(item)
                true
            }
        }
    }

    private class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val thumbnail: ImageView = view.findViewById(R.id.thumbnail)
        val name: TextView = view.findViewById(R.id.name)
        val details: TextView = view.findViewById(R.id.details)
        val duration: TextView = view.findViewById(R.id.duration)
    }

    companion object {
        private const val TAG = "OMVault"
        private const val MENU_LOCK = 1
        private const val MENU_SETTINGS = 2

        fun formatDuration(ms: Long): String {
            val s = ms / 1000
            return if (s >= 3600) {
                "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
            } else {
                "%d:%02d".format(s / 60, s % 60)
            }
        }
    }
}

/**
 * The videos to import, picked in OpenManager's own file list like MT does (all of the storage,
 * the original can be deleted), not in the system picker. Local files come back as file:// so
 * the importer reads and deletes them directly; the rest through OpenManager's provider.
 */
private class PickVideosContract : ActivityResultContract<Unit, List<Uri>>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        FileListActivity::class.createIntent()
            .setAction(Intent.ACTION_OPEN_DOCUMENT)
            .setType("video/*")
            .addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)

    override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> {
        if (resultCode != android.app.Activity.RESULT_OK || intent == null) return emptyList()
        val paths = intent.extraPathList
        if (paths.isNotEmpty()) {
            return paths.map { path ->
                if (path.isLinuxPath) Uri.fromFile(File(path.toString())) else path.fileProviderUri
            }
        }
        // Nothing but URIs (an older picker result): keep what it gave.
        val uris = ArrayList<Uri>()
        intent.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(uris::add) }
        if (uris.isEmpty()) intent.data?.let(uris::add)
        return uris
    }
}
