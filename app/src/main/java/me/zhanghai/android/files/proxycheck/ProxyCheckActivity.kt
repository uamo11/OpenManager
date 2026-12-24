/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.proxycheck

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.extensions.OmPluginManager
import me.zhanghai.android.files.linux.OmToolUi
import me.zhanghai.android.files.linux.OmTools
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.startActivitySafe
import kotlin.math.roundToInt

/**
 * The screen of the NetVex plugin: paste a list, choose a website and see which proxies reach it,
 * the fastest first. The list may have passwords, so it is never written anywhere by itself.
 */
class ProxyCheckActivity : AppActivity() {
    private lateinit var palette: OpenManagerPalette
    private lateinit var website: EditText
    private lateinit var list: EditText
    private lateinit var count: TextView
    private lateinit var lock: TextView
    private lateinit var start: TextView
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var actions: View
    private lateinit var recycler: RecyclerView
    private val results = ResultAdapter()

    private var protocol = "auto"
    private var measurements = 1
    private var allowLocal = false
    private var proxyResolves = false

    private val openList = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) loadList(uri)
    }
    private val saveResults = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri: Uri? ->
        if (uri != null) save(uri)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = OpenManagerPalette.from(this)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        protocol = prefs.getString(KEY_PROTOCOL, null)?.takeIf { it in ProxyList.PROTOCOLS } ?: "auto"
        measurements = prefs.getInt(KEY_MEASUREMENTS, 1).takeIf { it in MODES } ?: 1
        allowLocal = prefs.getBoolean(KEY_LOCAL, false)
        proxyResolves = prefs.getBoolean(KEY_PROXY_RESOLVES, false)
        buildUi(prefs.getString(KEY_WEBSITE, null) ?: DEFAULT_WEBSITE)
        lifecycleScope.launch { ProxyCheck.state.collect { show(it) } }
    }

    override fun onPause() {
        super.onPause()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_WEBSITE, website.text.toString().trim()).putString(KEY_PROTOCOL, protocol)
            .putInt(KEY_MEASUREMENTS, measurements).putBoolean(KEY_LOCAL, allowLocal)
            .putBoolean(KEY_PROXY_RESOLVES, proxyResolves).apply()
    }

    override fun onDestroy() {
        super.onDestroy()
        // Leaving the screen ends it; turning the phone does not.
        if (isFinishing) ProxyCheck.stop()
    }

    private fun buildUi(savedWebsite: String) {
        val toolbar = MaterialToolbar(this).apply {
            setTitle(R.string.om_proxy_title)
            // The engine is not ours: whose it is, always in sight.
            subtitle = "NetVex · drag-team"
            menu.add("GitHub: drag-team/netvex-go").apply {
                setIcon(R.drawable.github_icon_white_24dp)
                icon?.mutate()?.setTint(palette.iconTint)
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                setOnMenuItemClickListener {
                    startActivitySafe(Uri.parse(ENGINE_URL).createViewIntent())
                    true
                }
            }
            setBackgroundColor(palette.toolbarBg)
            setTitleTextColor(palette.textPrimary)
            setSubtitleTextColor(palette.textSecondary)
            setNavigationIcon(R.drawable.arrow_back_icon_white_24dp)
            navigationIcon?.setTint(palette.iconTint)
            setNavigationOnClickListener { finish() }
        }
        website = field(getString(R.string.om_proxy_website), InputType.TYPE_TEXT_VARIATION_URI).apply {
            setText(savedWebsite)
            setOnFocusChangeListener { _, _ -> updateLock() }
        }
        list = field(getString(R.string.om_proxy_list_hint), InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply {
            typeface = Typeface.MONOSPACE
            textSize = 13f
            minLines = 4
            maxLines = 8
            gravity = Gravity.TOP
            isVerticalScrollBarEnabled = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) = updateCount()
            })
            // It scrolls inside, not the screen behind.
            setOnTouchListener { view, _ ->
                view.parent.requestDisallowInterceptTouchEvent(view.hasFocus())
                false
            }
        }
        count = text(12.5f, palette.textSecondary)
        lock = text(12.5f, palette.textSecondary).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.lock_icon_white_24dp, 0, 0, 0)
            compoundDrawablePadding = dp(8)
            compoundDrawablesRelative[0]?.mutate()?.setTint(palette.accentColor)
            gravity = Gravity.CENTER_VERTICAL
        }
        start = OmToolUi.pill(this, palette, getString(R.string.om_proxy_start), true) { toggle() }.apply {
            textSize = 15f
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(palette.accentColor)
            isVisible = false
        }
        status = text(14f, palette.textPrimary).apply {
            isVisible = false
            // The same place for every digit: it changes ten times per second.
            fontFeatureSettings = "tnum"
        }
        actions = row(
            OmToolUi.pill(this, palette, getString(R.string.om_proxy_copy), false) { copyAll() },
            OmToolUi.pill(this, palette, getString(R.string.save), false) { saveResults.launch("proxies.txt") }
        ).apply { isVisible = false }

        val input = card(
            label(R.string.om_proxy_website), website,
            label(R.string.om_proxy_list), list, count,
            row(
                OmToolUi.pill(this, palette, getString(android.R.string.paste), false) { paste() },
                OmToolUi.pill(this, palette, getString(R.string.om_proxy_file), false) { openList.launch(arrayOf("text/*", "application/octet-stream")) },
                OmToolUi.pill(this, palette, getString(R.string.om_proxy_clear), false) { list.setText("") }
            )
        )
        val options = card(
            label(R.string.om_proxy_type), choices(ProxyList.PROTOCOLS, { protocol }) { it, view ->
                view.text = if (it == "auto") getString(R.string.om_proxy_type_auto) else it.uppercase()
                view.setOnClickListener { _ -> protocol = it }
            },
            label(R.string.om_proxy_mode), choices(MODES.toList(), { measurements }) { it, view ->
                view.setText(when (it) { 1 -> R.string.om_proxy_mode_fast; 3 -> R.string.om_proxy_mode_normal; else -> R.string.om_proxy_mode_thorough })
                view.setOnClickListener { _ -> measurements = it }
            },
            switch(R.string.om_proxy_resolves, proxyResolves) { proxyResolves = it },
            switch(R.string.om_proxy_local, allowLocal) { allowLocal = it }
        )
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            for (view in listOf(input, options, lock, start, progress, status, actions)) {
                addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10)
                })
            }
        }
        recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = ConcatAdapter(HeaderAdapter(header), results)
            itemAnimator = null
            clipToPadding = false
            // Room to take the button to the top also with few results.
            setPadding(dp(12), 0, dp(12), dp(240))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.screenBg)
            addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(recycler, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        toolbar.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        recycler.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true)
        updateLock()
    }

    // region Pieces

    private fun text(size: Float, color: Int) = TextView(this).apply {
        textSize = size
        setTextColor(color)
    }

    private fun label(res: Int) = text(13.5f, palette.textPrimary).apply {
        setText(res)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(6), 0, dp(4))
    }

    private fun field(hintText: String, type: Int) = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_TEXT or type
        hint = hintText
        textSize = 15f
        setTextColor(palette.textPrimary)
        setHintTextColor(palette.textSecondary)
        // The list may have passwords: the keyboard must not learn them, nor Android keep them.
        imeOptions = imeOptions or IME_FLAG_NO_PERSONALIZED_LEARNING
        if (type and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0) isSaveEnabled = false
        background = GradientDrawable().apply {
            setColor(palette.screenBg)
            cornerRadius = dp(10).toFloat()
            setStroke(1, palette.dividerLineColor)
        }
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun card(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(8), dp(14), dp(14))
        background = GradientDrawable().apply {
            setColor(palette.cardBg)
            cornerRadius = dp(14).toFloat()
            setStroke(1, palette.dividerLineColor)
        }
        views.forEach { addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        setPadding(0, dp(8), 0, 0)
        views.forEachIndexed { index, view ->
            addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (index > 0) marginStart = dp(8)
            })
        }
    }

    /** Buttons of which one is chosen. [bind] gives each its text and what it does. */
    private fun <T> choices(values: List<T>, current: () -> T, bind: (T, TextView) -> Unit): View {
        val pills = ArrayList<TextView>()
        fun style() = values.forEachIndexed { index, value ->
            val isChosen = value == current()
            pills[index].setTextColor(if (isChosen) palette.onAccentColor else palette.textPrimary)
            pills[index].isSelected = isChosen
            pills[index].background = GradientDrawable().apply {
                setColor(if (isChosen) palette.accentColor else palette.screenBg)
                cornerRadius = dp(10).toFloat()
                if (!isChosen) setStroke(1, palette.dividerLineColor)
            }
        }
        for (value in values) {
            val pill = object : androidx.appcompat.widget.AppCompatTextView(this) {
                override fun performClick(): Boolean = super.performClick().also {
                    style()
                    updateCount()
                }
            }
            pill.textSize = 13f
            pill.setPadding(dp(12), dp(7), dp(12), dp(7))
            bind(value, pill)
            pills += pill
        }
        style()
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row(*pills.toTypedArray()).apply { setPadding(0, 0, 0, dp(4)) })
        }
    }

    private fun switch(res: Int, isOn: Boolean, onChange: (Boolean) -> Unit) = SwitchCompat(this).apply {
        setText(res)
        textSize = 13.5f
        setTextColor(palette.textPrimary)
        isChecked = isOn
        setPadding(0, dp(8), 0, 0)
        setOnCheckedChangeListener { _, checked -> onChange(checked) }
    }

    // endregion

    private var countJob: kotlinx.coroutines.Job? = null

    private fun updateCount() {
        val text = list.text.toString()
        countJob?.cancel()
        countJob = lifecycleScope.launch {
            val parsed = withContext(Dispatchers.Default) { ProxyList.parse(text, protocol) }
            count.text = when {
                text.isBlank() -> ""
                parsed.invalidLines > 0 -> getString(R.string.om_proxy_count_invalid_format, parsed.entries.size, parsed.invalidLines)
                else -> getString(R.string.om_proxy_count_format, parsed.entries.size)
            }
        }
    }

    private fun updateLock() {
        val host = ProxyCheck.normalizeWebsite(website.text.toString())?.let { Uri.parse(it).host } ?: "…"
        lock.text = getString(R.string.om_proxy_lock_format, host)
    }

    private fun paste() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        setList(clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty())
    }

    private fun setList(text: String) {
        if (text.isBlank()) return
        val old = list.text.toString().trimEnd()
        list.setText(if (old.isEmpty()) text.trim() else "$old\n${text.trim()}")
    }

    private fun loadList(uri: Uri) {
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openInputStream(uri)!!.use { input ->
                        val bytes = input.readBytesUpTo(MAX_FILE_BYTES + 1)
                        if (bytes.size > MAX_FILE_BYTES) throw java.io.IOException(getString(R.string.om_proxy_file_too_big))
                        String(bytes, Charsets.UTF_8)
                    }
                }
            }
            if (!isUiAlive) return@launch
            text.onSuccess { setList(it) }.onFailure { toast(it.message ?: it.toString()) }
        }
    }

    private fun java.io.InputStream.readBytesUpTo(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (out.size() < limit) {
            val read = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (read < 0) break
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun toggle() {
        if (ProxyCheck.state.value.isRunning) {
            ProxyCheck.stop()
            return
        }
        val address = ProxyCheck.normalizeWebsite(website.text.toString())
        if (address == null) {
            website.error = getString(R.string.om_ext_api_check_field)
            website.requestFocus()
            return
        }
        val entries = ProxyList.parse(list.text.toString(), protocol).entries
        if (entries.isEmpty()) {
            list.error = getString(R.string.om_ext_api_check_field)
            list.requestFocus()
            return
        }
        val manifest = OmPluginManager.installedPlugins().firstOrNull { it.manifest.id == intent.getStringExtra(EXTRA_PLUGIN) }?.manifest
        val program = manifest?.let { OmTools.program(this, it) }
        if (program == null) {
            finish()
            return
        }
        website.setText(address)
        updateLock()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(list.windowToken, 0)
        list.clearFocus()
        ProxyCheck.start(this, program, entries, ProxyCheck.Options(address, measurements, allowLocal, proxyResolves))
        // The button to the top: below it there is room to see the results arrive.
        start.post {
            val top = IntArray(2).also { start.getLocationInWindow(it) }[1] - IntArray(2).also { recycler.getLocationInWindow(it) }[1]
            recycler.smoothScrollBy(0, top - dp(10))
        }
    }

    private fun show(state: ProxyCheck.State) {
        start.setText(if (state.isRunning) R.string.om_proxy_stop else R.string.om_proxy_start)
        progress.isVisible = state.isRunning
        progress.isIndeterminate = state.done == 0
        progress.progress = if (state.total == 0) 0 else (state.done * 1000L / state.total).toInt()
        status.isVisible = state.total > 0
        status.text = when {
            state.error != null -> state.error
            state.isRunning -> getString(R.string.om_proxy_progress_format, state.done, state.total, state.working.size) +
                state.secondsLeft?.let { " · " + getString(R.string.om_proxy_left_format, it) }.orEmpty()
            state.working.isEmpty() && !state.isStopped -> getString(R.string.om_proxy_none)
            else -> getString(R.string.om_proxy_done_format, state.working.size, state.done)
        }
        actions.isVisible = !state.isRunning && state.working.isNotEmpty()
        results.submit(state.working)
    }

    private fun workingLines(): String = ProxyCheck.state.value.working.joinToString("\n") { it.entry.line }

    private fun copy(text: String) {
        val clip = ClipData.newPlainText("proxies", text)
        // Android 13+ shows what is copied: not the passwords.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
        toast(getString(R.string.om_proxy_copied))
    }

    private fun copyAll() = copy(workingLines())

    private fun save(uri: Uri) {
        val text = workingLines() + "\n"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } }
            }
            toast(result.exceptionOrNull()?.message ?: getString(R.string.om_proxy_saved))
        }
    }

    private fun showDetails(result: ProxyResult) {
        val lines = buildList {
            add("${getString(R.string.om_proxy_detail_type)}: ${result.protocol.uppercase()}")
            add("${getString(R.string.om_proxy_detail_time)}: ${result.medianMs.roundToInt()} ms")
            if (result.score != null) {
                add("${getString(R.string.om_proxy_detail_jitter)}: ± ${result.jitterMs.roundToInt()} ms")
                add("${getString(R.string.om_proxy_detail_rate)}: ${(result.successRate * 100).roundToInt()} %")
                add("${getString(R.string.om_proxy_detail_score)}: ${result.score.roundToInt()} / 100")
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(result.entry.endpoint)
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton(R.string.copy) { _, _ -> copy(result.entry.line) }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private class HeaderAdapter(private val view: View) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(view) {}.apply {
            // It has the text being written: it must not be thrown away when it scrolls out.
            setIsRecyclable(false)
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {}
    }

    private inner class ResultAdapter : RecyclerView.Adapter<ResultAdapter.Holder>() {
        private var items: List<ProxyResult> = emptyList()

        inner class Holder(val root: LinearLayout, val name: TextView, val type: TextView, val time: TextView) : RecyclerView.ViewHolder(root)

        fun submit(new: List<ProxyResult>) {
            if (new === items) return
            val old = items.size
            items = new
            // They only grow during a check: the visible rows are drawn again, nothing is compared.
            when {
                new.size > old -> {
                    notifyItemRangeChanged(0, old)
                    notifyItemRangeInserted(old, new.size - old)
                }
                new.size < old -> {
                    notifyItemRangeRemoved(new.size, old - new.size)
                    notifyItemRangeChanged(0, new.size)
                }
                else -> notifyItemRangeChanged(0, old)
            }
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val name = text(14f, palette.textPrimary).apply {
                typeface = Typeface.MONOSPACE
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.MIDDLE
            }
            val type = text(11.5f, palette.textSecondary)
            val time = text(14f, palette.accentColor).apply { typeface = Typeface.DEFAULT_BOLD }
            val root = LinearLayout(this@ProxyCheckActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                val ripple = TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
                setBackgroundResource(ripple.resourceId)
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(name)
                    addView(type)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(time)
            }
            return Holder(root, name, type, time)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            holder.name.text = item.entry.endpoint
            holder.type.text = item.protocol.uppercase() + item.score?.let { " · ${it.roundToInt()}/100" }.orEmpty()
            holder.time.text = "${item.medianMs.roundToInt()} ms"
            holder.root.setOnClickListener { showDetails(item) }
        }
    }

    companion object {
        private const val EXTRA_PLUGIN = "me.zhanghai.android.files.proxycheck.extra.PLUGIN"
        private const val PREFS = "om_proxy_check"
        private const val KEY_WEBSITE = "website"
        private const val KEY_PROTOCOL = "protocol"
        private const val KEY_MEASUREMENTS = "measurements"
        private const val KEY_LOCAL = "allow_local"
        private const val KEY_PROXY_RESOLVES = "proxy_resolves"
        private const val ENGINE_URL = "https://github.com/drag-team/netvex-go"
        private const val DEFAULT_WEBSITE = "https://example.com/"
        private const val MAX_FILE_BYTES = 8 * 1024 * 1024
        /** EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, ignored before Android 8. */
        private const val IME_FLAG_NO_PERSONALIZED_LEARNING = 0x1000000
        private val MODES = intArrayOf(1, 3, 5)

        fun createIntent(context: Context, pluginId: String): Intent =
            Intent(context, ProxyCheckActivity::class.java).putExtra(EXTRA_PLUGIN, pluginId)
    }
}
