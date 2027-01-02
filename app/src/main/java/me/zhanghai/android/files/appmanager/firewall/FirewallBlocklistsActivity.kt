/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.app.Application
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.text.format.DateUtils
import android.util.Log
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.NumberFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.ActivityFirewallBlocklistsBinding
import me.zhanghai.android.files.databinding.ItemBlocklistBinding
import me.zhanghai.android.files.databinding.ItemNetworkSwitchBinding
import me.zhanghai.android.files.file.formatBinaryFileSize
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.ui.bindToLifecycle

/** The downloads of [FirewallBlocklistsActivity], that go on when the phone is turned around. */
internal class BlocklistDownloads(application: Application) : AndroidViewModel(application) {
    /** [error]: null if it went well. */
    class Finished(val list: Blocklist, val error: String?)

    /** How many bytes came of each one that is being downloaded, or that waits for its turn. */
    val progress = MutableStateFlow<Map<String, Long>>(emptyMap())

    /** Each one is for only one that listens, and waits for it. */
    val finished = Channel<Finished>(Channel.UNLIMITED)
    private val turn = Mutex()

    fun start(lists: List<Blocklist>) {
        for (list in lists.filter { it.id !in progress.value }) {
            progress.update { it + (list.id to 0L) }
            viewModelScope.launch { turn.withLock { download(list) } }
        }
    }

    private suspend fun download(list: Blocklist) {
        var shownAt = 0L
        val error = try {
            BlocklistManager.download(getApplication<Application>(), list.id) { bytes ->
                val now = SystemClock.elapsedRealtime()
                if (now - shownAt >= SHOW_MS) {
                    shownAt = now
                    progress.update { it + (list.id to bytes) }
                }
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("OMFirewall", "${list.id} was not downloaded", e)
            e.message ?: e.javaClass.simpleName
        }
        progress.update { it - list.id }
        finished.trySend(Finished(list, error))
    }

    private companion object {
        const val SHOW_MS = 200L
    }
}

/** The lists of what is better not to talk to, where they are used, and what of all this may use the network. */
class FirewallBlocklistsActivity : AppActivity() {
    private lateinit var binding: ActivityFirewallBlocklistsBinding
    private lateinit var palette: OpenManagerPalette
    private val downloads: BlocklistDownloads by viewModels()
    private val changer = FirewallChanger(this) {
        showPrivacy()
        checkAddresses()
    }

    private val rows = HashMap<String, ItemBlocklistBinding>()
    private var statuses = emptyList<BlocklistStatus>()

    /** The kinds of lists that changed since they were last put where they work. */
    private val changedKinds = HashSet<BlocklistKind>()
    private var hasRoot = false
    private var isHostsOn = false
    private var isHostsBusy = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        theme.applyStyle(R.style.ThemeOverlay_OmCompactBar, true)
        palette = OpenManagerPalette.from(this)
        binding = ActivityFirewallBlocklistsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.appBarLayout.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        binding.scrollView.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true)
        applyPalette()

        for ((row, category) in listOf(
            binding.rowAllAds to BlocklistCategory.ADS_TRACKERS, binding.rowAllMalware to BlocklistCategory.MALWARE_C2
        )) {
            setUpSwitch(row, R.string.om_bl_category) { setCategoryEnabled(category, it) }
            row.switchValue.contentDescription = getString(
                if (category == BlocklistCategory.ADS_TRACKERS) R.string.om_bl_ads else R.string.om_bl_malware
            )
            row.tvSummary.setText(R.string.om_bl_category_summary)
        }
        BlocklistManager.CATALOG.forEach { addRow(it) }
        setUpSwitch(binding.rowAdd, R.string.om_bl_add) {}
        binding.rowAdd.switchValue.isVisible = false
        binding.rowAdd.tvSummary.setText(R.string.om_bl_add_summary)
        binding.rowAdd.root.setOnClickListener { askList() }
        setUpSwitch(binding.rowDns, R.string.om_dns_row) {}
        binding.rowDns.switchValue.isVisible = false
        binding.rowDns.root.setOnClickListener { askDns() }
        showDns()
        binding.btnUpdateAll.setOnClickListener { updateAll() }
        setUpSwitch(binding.rowHosts, R.string.om_bl_hosts_title) { setHosts(it) }
        setUpSwitch(binding.rowOffline, R.string.om_net_offline) {
            NetworkIntelClient.setOfflineMode(this, it)
            showLists()
        }
        binding.rowOffline.tvSummary.setText(R.string.om_net_offline_summary)
        setUpSwitch(binding.rowLog, R.string.om_net_log_background) { changer.setLogConnections(it) }
        binding.rowLog.tvSummary.setText(R.string.om_net_log_background_summary)
        setUpSwitch(binding.rowKey, R.string.om_bl_key_title) {}
        binding.rowKey.switchValue.isVisible = false
        binding.rowKey.root.setOnClickListener { askKey() }
        showHosts()

        lifecycleScope.launch {
            changer.state = withContext(Dispatchers.IO) { FirewallEngine.state(applicationContext) }
            showPrivacy()
            load()
            launch { downloads.progress.collect { showLists() } }
            launch { for (one in downloads.finished) onFinished(one) }
            // It may have to ask for root, and the lists do not wait for it.
            loadHosts()
        }
    }

    override fun onResume() {
        super.onResume()
        // Another screen may have changed it.
        showPrivacy()
        showDns()
    }

    private fun applyPalette() {
        FirewallUi.applyBars(this, palette, binding.rootLayout, binding.appBarLayout, binding.toolbar)
        binding.headerDivider.setBackgroundColor(palette.dividerLineColor)
        binding.pbDownloading.setIndicatorColor(palette.accentColor)
        binding.pbDownloading.trackColor = palette.dividerLineColor
        for (title in listOf(
            binding.tvAds, binding.tvMalware, binding.tvCustom, binding.tvHosts, binding.tvDns, binding.tvPrivacy
        )) title.setTextColor(palette.accentColor)
        binding.tvIpHint.setTextColor(palette.textSecondary)
        for (card in listOf(
            binding.cardAds, binding.cardMalware, binding.cardCustom, binding.cardHosts, binding.cardDns, binding.cardPrivacy
        )) {
            card.background =
                FirewallUi.box(this, palette, palette.cardBg, palette.dividerLineColor, FirewallUi.dp(this, 1).coerceAtLeast(1))
            card.clipToOutline = true
        }
        FirewallUi.showButton(binding.btnUpdateAll, palette, R.drawable.download_icon_white_24dp, isMain = true)
    }

    private fun setUpSwitch(row: ItemNetworkSwitchBinding, title: Int, onChange: (Boolean) -> Unit) {
        row.tvTitle.setText(title)
        row.tvTitle.setTextColor(palette.textPrimary)
        row.tvSummary.setTextColor(palette.textSecondary)
        FirewallUi.tintSwitch(row.switchValue, palette)
        row.switchValue.contentDescription = getString(title)
        // There are many with the same id, and Android would give the state of one of them to all.
        row.switchValue.isSaveEnabled = false
        row.switchValue.setOnClickListener { onChange(row.switchValue.isChecked) }
        row.root.setOnClickListener { row.switchValue.performClick() }
    }

    // region The lists

    private fun addRow(list: Blocklist) {
        val card = when (list.category) {
            BlocklistCategory.ADS_TRACKERS -> binding.cardAds
            BlocklistCategory.MALWARE_C2 -> binding.cardMalware
            BlocklistCategory.CUSTOM -> binding.cardCustom
        }
        val row = ItemBlocklistBinding.inflate(layoutInflater, card, false)
        // The one to add more is always the last.
        card.addView(row.root, if (list.category == BlocklistCategory.CUSTOM) card.childCount - 1 else card.childCount)
        rows[list.id] = row
        row.tvName.text = list.name
        row.tvName.setTextColor(palette.textPrimary)
        row.tvDescription.setTextColor(palette.textSecondary)
        val description = DESCRIPTIONS[list.id]
        row.tvDescription.isVisible = description != null
        if (description != null) row.tvDescription.setText(description)
        row.tvStatus.setTextColor(palette.textSecondary)
        FirewallUi.showPill(
            row.tvKind, palette, if (list.kind == BlocklistKind.IP) "IP/CIDR" else getString(R.string.om_bl_kind_domains), palette.accentColor
        )
        FirewallUi.tintSwitch(row.switchEnabled, palette)
        row.switchEnabled.isSaveEnabled = false
        row.switchEnabled.contentDescription = list.name
        row.switchEnabled.setOnClickListener { setEnabled(list, row.switchEnabled.isChecked) }
        row.root.setOnClickListener { row.switchEnabled.performClick() }
        row.btnDownload.setOnClickListener { download(listOf(list)) }
        if (list.category == BlocklistCategory.CUSTOM) {
            row.tvDescription.isVisible = true
            row.tvDescription.text = list.url
            row.root.setOnLongClickListener {
                askRemove(list)
                true
            }
        }
    }

    private suspend fun load() {
        statuses = withContext(Dispatchers.IO) { BlocklistManager.statuses(applicationContext) }
        for (status in statuses) if (status.list.id !in rows) addRow(status.list)
        showLists()
    }

    private fun showLists() {
        val progress = downloads.progress.value
        val isOffline = NetworkIntelClient.isOfflineMode(this)
        binding.pbDownloading.isInvisible = progress.isEmpty()
        binding.btnUpdateAll.alpha = if (isOffline) DISABLED_ALPHA else 1f
        binding.rowAllAds.switchValue.isChecked = hasEnabled(BlocklistCategory.ADS_TRACKERS)
        binding.rowAllMalware.switchValue.isChecked = hasEnabled(BlocklistCategory.MALWARE_C2)
        for (status in statuses) {
            val row = rows[status.list.id] ?: continue
            val bytes = progress[status.list.id]
            row.switchEnabled.isChecked = status.isEnabled
            // One that is already in the phone says so; to touch it updates it.
            row.btnDownload.setImageResource(
                if (status.isDownloaded) R.drawable.check_icon_control_normal_24dp else R.drawable.download_icon_white_24dp
            )
            row.btnDownload.imageTintList =
                ColorStateList.valueOf(if (status.isDownloaded) palette.accentColor else palette.iconTint)
            row.btnDownload.isEnabled = bytes == null
            row.btnDownload.alpha = if (isOffline || bytes != null) DISABLED_ALPHA else 1f
            row.tvStatus.text = if (bytes != null) getString(R.string.om_bl_downloading, formatBinaryFileSize(bytes)) else metaText(status.meta)
        }
    }

    private fun metaText(meta: BlocklistMeta?): String {
        if (meta == null) return getString(R.string.om_bl_not_downloaded)
        val flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL
        val date = DateUtils.formatDateTime(this, meta.updatedAt, flags)
        return getString(R.string.om_bl_entries, NumberFormat.getIntegerInstance().format(meta.entryCount), date)
    }

    private fun updateAll() {
        val enabled = statuses.filter { it.isEnabled }.map { it.list }
        if (enabled.isEmpty()) toast(getString(R.string.om_bl_none_enabled)) else download(enabled)
    }

    private fun download(lists: List<Blocklist>) {
        if (NetworkIntelClient.isOfflineMode(this)) toast(getString(R.string.om_net_intel_offline)) else downloads.start(lists)
    }

    /** One that is not in the phone would do nothing, so to choose it also downloads it. */
    private fun setEnabled(list: Blocklist, isEnabled: Boolean) {
        lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) {
                runCatching { BlocklistManager.setEnabled(applicationContext, list.id, isEnabled) }.exceptionOrNull()
            }
            load()
            if (error != null) {
                toast(getString(R.string.om_fw_save_failed))
                return@launch
            }
            if (statuses.any { it.list.id == list.id && it.isDownloaded }) {
                changedKinds += list.kind
                useChanged()
            } else if (isEnabled) {
                download(listOf(list))
            }
        }
    }

    private fun hasEnabled(category: BlocklistCategory) = statuses.any { it.list.category == category && it.isEnabled }

    private fun setCategoryEnabled(category: BlocklistCategory, isEnabled: Boolean) {
        lifecycleScope.launch {
            val before = statuses.filter { it.isActive }.map { it.list }
            val result = withContext(Dispatchers.IO) {
                runCatching { BlocklistManager.setCategoryEnabled(applicationContext, category, isEnabled) }
            }
            load()
            val now = result.getOrElse {
                toast(getString(R.string.om_fw_save_failed))
                return@launch
            }
            changedKinds += (before.filter { it.category == category } + now).map { it.kind }
            useChanged()
            val missing = statuses.filter { !it.isDownloaded && it.list in now }.map { it.list }
            if (missing.isNotEmpty()) download(missing)
        }
    }

    private fun askList() {
        val side = FirewallUi.dp(this, 20)
        fun field(hint: Int, type: Int) = EditText(this).apply {
            setHint(hint)
            inputType = InputType.TYPE_CLASS_TEXT or type
            setSingleLine(true)
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
        }
        val url = field(R.string.om_bl_add_url, InputType.TYPE_TEXT_VARIATION_URI)
        val name = field(R.string.om_bl_add_name, InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val isIp = CheckBox(this).apply {
            setText(R.string.om_bl_add_ip)
            setTextColor(palette.textPrimary)
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, FirewallUi.dp(context, 8), side, 0)
            for (view in listOf(url, name, isIp)) addView(view)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_bl_add)
            .setView(body)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create().bindToLifecycle(this)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val address = BlocklistManager.listUrl(url.text.toString())
                if (address == null) {
                    url.error = getString(R.string.om_bl_add_invalid)
                    return@setOnClickListener
                }
                val title = name.text.toString().trim().ifEmpty { Uri.parse(address).host ?: address }
                dialog.dismiss()
                addList(title, address, if (isIp.isChecked) BlocklistKind.IP else BlocklistKind.DOMAIN)
            }
        }
        dialog.show()
    }

    private fun addList(name: String, url: String, kind: BlocklistKind) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { BlocklistManager.addCustom(applicationContext, name, url, kind) }
            }
            load()
            val list = result.getOrNull()
            when {
                result.isFailure -> toast(getString(R.string.om_fw_save_failed))
                list == null -> toast(getString(R.string.om_bl_add_repeated))
                // Chosen, and downloaded because of that.
                else -> setEnabled(list, true)
            }
        }
    }

    private fun askRemove(list: Blocklist) {
        MaterialAlertDialogBuilder(this)
            .setTitle(list.name)
            .setMessage(R.string.om_bl_remove)
            .setPositiveButton(R.string.remove) { _, _ ->
                lifecycleScope.launch {
                    if (list.id in downloads.progress.value) return@launch
                    val wasActive = statuses.any { it.list.id == list.id && it.isActive }
                    withContext(Dispatchers.IO) { runCatching { BlocklistManager.removeCustom(applicationContext, list.id) } }
                    load()
                    if (statuses.none { it.list.id == list.id }) rows.remove(list.id)?.let { binding.cardCustom.removeView(it.root) }
                    if (wasActive) {
                        changedKinds += list.kind
                        useChanged()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create().bindToLifecycle(this).show()
    }

    private suspend fun onFinished(one: BlocklistDownloads.Finished) {
        load()
        if (one.error != null) toast(getString(R.string.om_bl_failed, one.list.name, one.error))
        else if (statuses.any { it.list.id == one.list.id && it.isEnabled }) changedKinds += one.list.kind
        // With several of them, once at the end.
        if (downloads.progress.value.isEmpty()) useChanged()
    }

    /** Puts the changes in the firewall, and in /etc/hosts if the lists are there. */
    private suspend fun useChanged() {
        val kinds = changedKinds.toSet()
        changedKinds.clear()
        // Off, the firewall reads them when it is turned on.
        if (BlocklistKind.IP in kinds && changer.state.enabled) changer.apply()
        if (BlocklistKind.DOMAIN in kinds && isHostsOn && !isHostsBusy) changeHosts(true, isSilent = true)
    }

    // endregion

    // region /etc/hosts

    private suspend fun loadHosts() {
        val (isRoot, isOn) = withContext(Dispatchers.IO) { FirewallEngine.hasRoot().let { it to (it && BlocklistManager.isHostsActive()) } }
        hasRoot = isRoot
        isHostsOn = isOn
        isHostsBusy = false
        showHosts()
        checkAddresses()
    }

    /** The lists of addresses must not seem to work where the kernel has nothing to look them up with. */
    private fun checkAddresses() {
        if (changer.isApplying) return
        lifecycleScope.launch {
            val isMissing = withContext(Dispatchers.IO) { FirewallEngine.isMissingLists(applicationContext) }
            binding.tvIpHint.setText(if (isMissing) R.string.om_bl_ip_unsupported else R.string.om_bl_ip_hint)
        }
    }

    private fun showHosts() {
        val row = binding.rowHosts
        val isUsable = hasRoot && !isHostsBusy
        row.switchValue.isChecked = isHostsOn
        row.switchValue.isEnabled = isUsable
        row.root.isEnabled = isUsable
        row.root.alpha = if (hasRoot) 1f else DISABLED_ALPHA
        val summary = getString(R.string.om_bl_hosts_summary)
        row.tvSummary.text = if (hasRoot || isHostsBusy) summary else "$summary\n${getString(R.string.om_bl_hosts_root)}"
    }

    private fun setHosts(isOn: Boolean) {
        if (isHostsBusy) return
        lifecycleScope.launch { changeHosts(isOn, isSilent = false) }
    }

    private suspend fun changeHosts(isOn: Boolean, isSilent: Boolean) {
        val context = applicationContext
        isHostsBusy = true
        showHosts()
        val result = withContext(Dispatchers.IO) {
            if (isOn) BlocklistManager.applyHosts(context) else BlocklistManager.HostsResult(BlocklistManager.removeHosts())
        }
        val message = when {
            !result.isDone -> getString(R.string.om_bl_hosts_failed)
            !isOn -> null
            result.entries == 0 -> getString(R.string.om_bl_hosts_empty)
            result.isTruncated -> getString(R.string.om_bl_hosts_truncated, result.entries)
            else -> getString(R.string.om_bl_hosts_done, result.entries)
        }
        if (message != null && (!isSilent || !result.isDone)) toast(message)
        // What the phone says, and not what was asked for.
        loadHosts()
    }

    // endregion

    // region DNS

    private fun showDns() {
        binding.rowDns.tvSummary.text = if (PrivateDns.isSupported) {
            val state = PrivateDns.state(this)
            val now = when (state.mode) {
                PrivateDns.Mode.OFF -> getString(R.string.om_dns_off)
                PrivateDns.Mode.AUTOMATIC -> getString(R.string.om_dns_automatic)
                PrivateDns.Mode.HOST -> PrivateDns.PROVIDERS.firstOrNull { it.host == state.host }?.name ?: state.host
                null -> null
            }
            listOfNotNull(now, getString(R.string.om_dns_summary)).joinToString("\n")
        } else {
            getString(R.string.om_dns_old)
        }
        binding.rowDns.root.isEnabled = PrivateDns.isSupported
        binding.rowDns.root.alpha = if (PrivateDns.isSupported) 1f else DISABLED_ALPHA
    }

    private fun askDns() {
        lifecycleScope.launch {
            val canChange = withContext(Dispatchers.IO) { PrivateDns.canChange(applicationContext) }
            val state = PrivateDns.state(this@FirewallBlocklistsActivity)
            val names = listOf(getString(R.string.om_dns_off), getString(R.string.om_dns_automatic)) +
                PrivateDns.PROVIDERS.map { "${it.name} · ${it.host}" } + getString(R.string.om_dns_other)
            val chosen = when (state.mode) {
                PrivateDns.Mode.OFF -> 0
                PrivateDns.Mode.AUTOMATIC -> 1
                PrivateDns.Mode.HOST ->
                    PrivateDns.PROVIDERS.indexOfFirst { it.host == state.host }.let { if (it < 0) names.lastIndex else it + 2 }
                null -> -1
            }
            val builder = MaterialAlertDialogBuilder(this@FirewallBlocklistsActivity)
                .setTitle(R.string.om_dns_row)
                .setNegativeButton(android.R.string.cancel, null)
            if (canChange) {
                builder.setSingleChoiceItems(names.toTypedArray(), chosen) { dialog, which ->
                    dialog.dismiss()
                    when (which) {
                        0 -> setDns(PrivateDns.Mode.OFF, null)
                        1 -> setDns(PrivateDns.Mode.AUTOMATIC, null)
                        names.lastIndex -> askDnsHost(state.host.orEmpty())
                        else -> setDns(PrivateDns.Mode.HOST, PrivateDns.PROVIDERS[which - 2].host)
                    }
                }
            } else {
                // Android lets nobody else change it: the names are there to be copied by hand.
                val hosts = PrivateDns.PROVIDERS.joinToString("\n") { "${it.name}: ${it.host}" }
                builder.setMessage("${getString(R.string.om_dns_by_hand)}\n\n$hosts")
                    .setPositiveButton(R.string.om_dns_open_settings) { _, _ ->
                        runCatching { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
                    }
            }
            builder.create().bindToLifecycle(this@FirewallBlocklistsActivity).show()
        }
    }

    private fun askDnsHost(now: String) {
        val input = EditText(this).apply {
            setText(now)
            setHint(R.string.om_dns_host)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
        }
        val side = FirewallUi.dp(this, 20)
        val body = FrameLayout(this).apply {
            setPadding(side, FirewallUi.dp(context, 8), side, 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_dns_other)
            .setView(body)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create().bindToLifecycle(this)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val host = PrivateDns.host(input.text.toString())
                if (host == null) {
                    input.error = getString(R.string.om_dns_host)
                } else {
                    dialog.dismiss()
                    setDns(PrivateDns.Mode.HOST, host)
                }
            }
        }
        dialog.show()
    }

    private fun setDns(mode: PrivateDns.Mode, host: String?) {
        lifecycleScope.launch {
            if (host != null) {
                binding.rowDns.tvSummary.text = getString(R.string.om_dns_checking, host)
                val error = withContext(Dispatchers.IO) { runCatching { PrivateDns.check(host) }.exceptionOrNull() }
                if (error != null) {
                    Log.w("OMFirewall", "$host is not used", error)
                    showDns()
                    toast(getString(R.string.om_dns_no_answer, host))
                    return@launch
                }
            }
            val error = withContext(Dispatchers.IO) { PrivateDns.set(applicationContext, mode, host) }
            showDns()
            toast(getString(if (error == null) R.string.om_dns_done else R.string.om_fw_save_failed))
        }
    }

    // endregion

    // region Privacy

    private fun showPrivacy() {
        binding.rowOffline.switchValue.isChecked = NetworkIntelClient.isOfflineMode(this)
        binding.rowLog.switchValue.isChecked = changer.state.logConnections
        binding.rowKey.tvSummary.setText(
            if (NetworkIntelClient.ipApiIsKey(this) == null) R.string.om_bl_key_none else R.string.om_bl_key_set
        )
    }

    private fun askKey() {
        val input = EditText(this).apply {
            setText(NetworkIntelClient.ipApiIsKey(this@FirewallBlocklistsActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            setTextColor(palette.textPrimary)
        }
        val side = FirewallUi.dp(this, 20)
        val body = FrameLayout(this).apply {
            setPadding(side, FirewallUi.dp(context, 8), side, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_bl_key_title)
            .setView(body)
            .setPositiveButton(R.string.save) { _, _ ->
                if (!NetworkIntelClient.setIpApiIsKey(this, input.text.toString())) toast(getString(R.string.om_bl_key_invalid))
                showPrivacy()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create().bindToLifecycle(this).show()
    }

    // endregion

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    companion object {
        private const val DISABLED_ALPHA = 0.5f

        private val DESCRIPTIONS = mapOf(
            "hagezi_multi" to R.string.om_bl_desc_hagezi_multi,
            "hagezi_pro" to R.string.om_bl_desc_hagezi_pro,
            "stevenblack" to R.string.om_bl_desc_stevenblack,
            "oisd_big" to R.string.om_bl_desc_oisd_big,
            "hagezi_tif" to R.string.om_bl_desc_hagezi_tif,
            "hagezi_tif_mini" to R.string.om_bl_desc_hagezi_tif_mini,
            "bitwire_outbound" to R.string.om_bl_desc_bitwire,
            "firehol_l1" to R.string.om_bl_desc_firehol
        )
    }
}
