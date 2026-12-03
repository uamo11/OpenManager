/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.detections

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.appmanager.InstalledAppsActivity
import me.zhanghai.android.files.appmanager.PrivilegedCommand
import me.zhanghai.android.files.appmanager.Ssaid
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.util.escapeShellArg
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Applications > ⋮ > Detections: what lets apps and web pages recognise this device, with real
 * counts and the realistic actions (app ops, clearing data, leftover folders). Everything is
 * computed when the screen opens or a button is pressed: no service, nothing in the background.
 */
class DetectionsActivity : AppActivity() {

    private class AppEntry(
        val packageName: String,
        val label: String,
        val apks: List<String>,
        val lastUpdate: Long,
        val permissions: List<IdentityPermission>,
        var trackers: Set<Int>?
    )

    private lateinit var palette: OpenManagerPalette
    private lateinit var content: LinearLayout
    private val dp by lazy { resources.displayMetrics.density }

    private var apps: List<AppEntry> = emptyList()
    private var index: TrackerScanner.Index? = null
    private var via = PrivilegedCommand.Via.NONE
    private var residualCount: Int? = null
    private var scanJob: Job? = null
    private var scanProgress: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = OpenManagerPalette.from(this)
        val toolbar = Toolbar(this).apply {
            setBackgroundColor(palette.appBarBg)
            setTitleTextColor(palette.textPrimary)
            title = getString(R.string.om_det_title)
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt())
        }
        val scroll = ScrollView(this).apply { addView(content) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.screenBg)
            addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(top = bars.top, bottom = bars.bottom)
            insets
        }
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.navigationIcon?.mutate()?.setTint(palette.iconTint)
        load()
    }

    private fun load() {
        lifecycleScope.launch {
            val started = System.currentTimeMillis()
            val loaded = withContext(Dispatchers.IO) {
                via = PrivilegedCommand.available()
                index = runCatching {
                    TrackerScanner.Index(TrackerScanner.parseList(assets.open(TRACKERS_ASSET).bufferedReader().readText()))
                }.getOrNull()
                val cache = readCache()
                @Suppress("DEPRECATION")
                packageManager.getInstalledPackages(PackageManager.GET_PERMISSIONS)
                    .filter { it.applicationInfo != null && it.applicationInfo!!.flags and ApplicationInfo.FLAG_SYSTEM == 0 }
                    .filter { it.packageName != packageName }
                    .map { info ->
                        val ai = info.applicationInfo!!
                        val cached = cache[info.packageName]?.takeIf { it.first == info.lastUpdateTime }?.second
                        AppEntry(
                            info.packageName,
                            ai.loadLabel(packageManager).toString(),
                            listOf(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList()),
                            info.lastUpdateTime,
                            IdentityPermission.active(info.requestedPermissions, info.requestedPermissionsFlags),
                            cached
                        )
                    }
            }
            apps = loaded
            Log.d(TAG, "Loaded apps=${apps.size} via=$via trackers=${index?.byId?.size} " +
                "ms=${System.currentTimeMillis() - started}")
            render()
            if (BuildConfig.DEBUG) debugHooks()
        }
    }

    // --- Screen ------------------------------------------------------------------------------

    private fun render() {
        content.removeAllViews()
        val scanned = apps.count { it.trackers != null }
        val withTrackers = apps.count { !it.trackers.isNullOrEmpty() }
        val withPermissions = apps.count { it.permissions.isNotEmpty() }
        heading(R.string.om_det_title)
        line(getString(R.string.om_det_counter_trackers, withTrackers, scanned, apps.size), bold = true)
        line(getString(R.string.om_det_counter_permissions, withPermissions), bold = true)
        line(getString(R.string.om_det_counter_residual, residualCount?.toString() ?: "—"), bold = true)
        line(getString(
            R.string.om_det_access,
            if (via == PrivilegedCommand.Via.ROOT) "✓" else "✗",
            if (via == PrivilegedCommand.Via.SHIZUKU) "✓" else "✗",
            DeviceSignals.otherProfiles(this)
        ), secondary = true)
        Log.d(TAG, "Counters trackers=$withTrackers scanned=$scanned/${apps.size} permissions=$withPermissions " +
            "residual=${residualCount ?: "-"}")

        heading(R.string.om_det_section_device)
        pair(R.string.om_det_model, DeviceSignals.model())
        pair(R.string.om_det_fingerprint, DeviceSignals.fingerprint())
        val device = TextView(this)
        content.addView(device)
        line(getString(R.string.om_det_device_note), secondary = true)
        lifecycleScope.launch {
            val widevine = withContext(Dispatchers.IO) { DeviceSignals.widevineHash() }
            val accounts = withContext(Dispatchers.IO) {
                if (via == PrivilegedCommand.Via.NONE) null
                else DeviceSignals.parseAccounts(PrivilegedCommand.run(DeviceSignals.ACCOUNTS_COMMAND).output)
            }
            val isolation = DeviceSignals.isolationAppsInstalled(packageManager)
            device.text = listOf(
                getString(R.string.om_det_widevine) + ": " + (widevine ?: getString(R.string.om_det_not_available)),
                getString(R.string.om_det_accounts) + ": " + when {
                    accounts == null -> getString(R.string.om_det_needs_privilege)
                    accounts.isEmpty() -> getString(R.string.om_det_none)
                    else -> accounts.joinToString(", ")
                },
                getString(R.string.om_det_isolation) + ": " +
                    (isolation.joinToString(", ").ifEmpty { getString(R.string.om_det_none) })
            ).joinToString("\n")
            device.setTextColor(palette.textPrimary)
            device.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            Log.d(TAG, "Device widevine=${widevine != null} accounts=${accounts?.size} isolation=$isolation")
        }

        heading(R.string.om_det_section_apps)
        button(scanProgress ?: getString(R.string.om_det_scan_trackers), enabled = scanJob == null && index != null) {
            scanTrackers()
        }
        button(getString(R.string.om_det_find_residual)) { findResidual() }
        val sorted = apps.sortedWith(compareByDescending<AppEntry> { (it.trackers?.size ?: 0) + it.permissions.size }
            .thenBy { it.label.lowercase() })
        for (app in sorted) {
            val parts = mutableListOf<String>()
            parts += app.trackers?.let { getString(R.string.om_det_app_trackers, it.size) }
                ?: getString(R.string.om_det_not_scanned)
            if (app.permissions.isNotEmpty()) parts += app.permissions.joinToString(", ") { shortName(it) }
            row(app.label, parts.joinToString(" · ")) { showApp(app) }
        }

        heading(R.string.om_det_section_browser)
        line(getString(R.string.om_det_browser_note), secondary = true)
        button(getString(R.string.om_det_browser_test)) { openFingerprintPage() }

        line(getString(R.string.om_det_attribution), secondary = true)
    }

    private fun shortName(p: IdentityPermission): String = p.op ?: p.permission.substringAfterLast('.')

    private fun heading(res: Int) {
        content.addView(TextView(this).apply {
            setText(res)
            setTextColor(palette.accentColor)
            setTypeface(typeface, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, (16 * dp).toInt(), 0, (6 * dp).toInt())
        })
    }

    private fun line(text: String, bold: Boolean = false, secondary: Boolean = false) {
        content.addView(TextView(this).apply {
            this.text = text
            setTextColor(if (secondary) palette.textSecondary else palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (secondary) 12f else 14f)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, (2 * dp).toInt(), 0, (2 * dp).toInt())
        })
    }

    private fun pair(label: Int, value: String) = line(getString(label) + ": " + value)

    private fun row(title: String, subtitle: String, onClick: () -> Unit) {
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
            val outValue = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
            setBackgroundResource(outValue.resourceId)
            addView(TextView(context).apply {
                text = title
                setTextColor(palette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            })
            addView(TextView(context).apply {
                text = subtitle
                setTextColor(palette.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            })
            setOnClickListener { onClick() }
        })
    }

    private fun button(text: String, enabled: Boolean = true, onClick: () -> Unit) {
        content.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.text = text
            isEnabled = enabled
            isAllCaps = false
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    // --- Trackers ----------------------------------------------------------------------------

    /** Only the apps not scanned since their last update; the result is kept per package. */
    private fun scanTrackers() {
        val index = index ?: return
        val todo = apps.filter { it.trackers == null }
        if (todo.isEmpty()) return
        scanJob = lifecycleScope.launch {
            val started = System.currentTimeMillis()
            todo.forEachIndexed { i, app ->
                scanProgress = getString(R.string.om_det_scanning, i + 1, todo.size)
                if (i % 5 == 0) render()
                app.trackers = withContext(Dispatchers.IO) {
                    TrackerScanner.scanApks(app.apks, index) { ensureActive() }
                }
                Log.d(TAG, "Scanned ${app.packageName} trackers=${app.trackers!!.map { index.byId[it]?.name }}")
            }
            withContext(Dispatchers.IO) { writeCache() }
            Log.d(TAG, "Scan done apps=${todo.size} ms=${System.currentTimeMillis() - started}")
            scanJob = null
            scanProgress = null
            render()
        }
    }

    private fun cacheFile() = File(cacheDir, "detections_trackers.json")

    private fun readCache(): Map<String, Pair<Long, Set<Int>>> = runCatching {
        val obj = JSONObject(cacheFile().readText())
        obj.keys().asSequence().associateWith { pkg ->
            val e = obj.getJSONObject(pkg)
            val ids = e.getJSONArray("ids")
            e.getLong("t") to (0 until ids.length()).map { ids.getInt(it) }.toSet()
        }
    }.getOrDefault(emptyMap())

    private fun writeCache() {
        val obj = JSONObject()
        for (app in apps) {
            val t = app.trackers ?: continue
            obj.put(app.packageName, JSONObject().put("t", app.lastUpdate).put("ids", JSONArray(t.toList())))
        }
        cacheFile().writeText(obj.toString())
    }

    // --- One app -----------------------------------------------------------------------------

    private fun showApp(app: AppEntry) {
        lifecycleScope.launch {
            val blockable = app.permissions.filter { it.op != null } +
                listOf(IdentityPermission.CLIPBOARD).filter { via != PrivilegedCommand.Via.NONE }
            val (ssaid, blocked) = withContext(Dispatchers.IO) {
                if (via == PrivilegedCommand.Via.NONE) {
                    null to emptySet()
                } else {
                    val id = Ssaid.read()?.firstOrNull { it.packageName == app.packageName }?.value
                    id to blockable.filter {
                        IdentityPermission.isBlocked(PrivilegedCommand.run(IdentityPermission.queryCommand(app.packageName, it.op!!)).output)
                    }.toSet()
                }
            }
            val trackerNames = app.trackers?.mapNotNull { index?.byId?.get(it)?.name }?.sorted()
            val message = buildString {
                append(getString(R.string.om_det_ssaid)).append(": ")
                    .append(ssaid ?: getString(R.string.om_det_needs_privilege)).append("\n\n")
                append(getString(R.string.om_det_trackers_in_code)).append(": ")
                append(when {
                    trackerNames == null -> getString(R.string.om_det_not_scanned)
                    trackerNames.isEmpty() -> getString(R.string.om_det_none)
                    else -> "\n• " + trackerNames.joinToString("\n• ")
                }).append("\n\n")
                append(getString(R.string.om_det_identity_permissions)).append(": ")
                append(app.permissions.joinToString(", ") { shortName(it) }.ifEmpty { getString(R.string.om_det_none) })
            }
            val builder = MaterialAlertDialogBuilder(this@DetectionsActivity)
                .setTitle(app.label)
                .setMessage(message)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.om_det_open_app) { _, _ ->
                    startActivity(Intent(this@DetectionsActivity, InstalledAppsActivity::class.java)
                        .putExtra("package_name", app.packageName))
                }
            if (blockable.isNotEmpty() && via != PrivilegedCommand.Via.NONE) {
                builder.setPositiveButton(R.string.om_det_block_title) { _, _ -> chooseBlocked(app, blockable, blocked) }
            }
            if (SSAID_WRITE_ENABLED && ssaid != null) {
                builder.setNegativeButton(R.string.om_det_ssaid_change) { _, _ -> chooseSsaid(app, ssaid) }
            }
            builder.show()
        }
    }

    /** Ticked = blocked with an app op (ignore); unticked goes back to the default. */
    private fun chooseBlocked(app: AppEntry, ops: List<IdentityPermission>, blocked: Set<IdentityPermission>) {
        val checked = BooleanArray(ops.size) { ops[it] in blocked }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_det_block_title)
            .setMultiChoiceItems(ops.map { shortName(it) }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val commands = ops.indices.filter { checked[it] != (ops[it] in blocked) }.map { i ->
                    if (checked[i]) IdentityPermission.blockCommand(app.packageName, ops[i].op!!)
                    else IdentityPermission.restoreCommand(app.packageName, ops[i].op!!)
                }
                if (commands.isEmpty()) return@setPositiveButton
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) { PrivilegedCommand.run(commands.joinToString("; ")) }
                    Log.d(TAG, "Appops ${app.packageName} ok=${result.isSuccess}: ${commands.joinToString("; ")}")
                    Toast.makeText(
                        this@DetectionsActivity,
                        if (result.isSuccess) getString(R.string.om_apps_batch_done, commands.size, commands.size)
                        else getString(R.string.om_apps_needs_root_or_shizuku),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // --- ANDROID_ID (SSAID) ------------------------------------------------------------------

    private val userId: Int get() = android.os.Process.myUid() / 100000

    private fun backupDir() = File(filesDir, "ssaid_backups")

    /** The file as it was before OM changed anything, in OM's private folder (it holds the userkey). */
    private fun saveBackup(bytes: ByteArray): File {
        val dir = backupDir().apply { mkdirs() }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
        return File(dir, "settings_ssaid_u${userId}_$stamp.xml").apply { writeBytes(bytes) }
    }

    /** The app's ID in the oldest backup: the one it had before OM first changed it. */
    private fun originalSsaid(packageName: String): String? =
        backupDir().listFiles { f -> f.name.startsWith("settings_ssaid_u${userId}_") }.orEmpty()
            .sortedBy { it.name }
            .firstNotNullOfOrNull { f ->
                runCatching { Ssaid.parse(f.readBytes()) }.getOrNull()?.firstOrNull { it.packageName == packageName }?.value
            }

    private fun chooseSsaid(app: AppEntry, current: String) {
        if (via != PrivilegedCommand.Via.ROOT) {
            Toast.makeText(this, R.string.om_det_ssaid_needs_root, Toast.LENGTH_LONG).show()
            return
        }
        lifecycleScope.launch {
            val original = withContext(Dispatchers.IO) { originalSsaid(app.packageName) }
            val builder = MaterialAlertDialogBuilder(this@DetectionsActivity)
                .setTitle(R.string.om_det_ssaid_change)
                .setMessage(getString(R.string.om_det_ssaid_dialog, current, original ?: current, app.label))
                .setPositiveButton(R.string.om_det_ssaid_new) { _, _ -> confirmNewSsaid(app, current) }
                .setNegativeButton(android.R.string.cancel, null)
            if (original != null && original != current) {
                builder.setNeutralButton(R.string.om_det_ssaid_restore) { _, _ ->
                    MaterialAlertDialogBuilder(this@DetectionsActivity)
                        .setTitle(R.string.om_det_ssaid_restore)
                        .setMessage(getString(R.string.om_det_ssaid_restore_confirm, app.label, original))
                        .setPositiveButton(R.string.om_det_ssaid_apply) { _, _ -> applySsaid(app, original) }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
            builder.show()
        }
    }

    /** Two confirmations: what the app may do with a new ID, then the values and the restart. */
    private fun confirmNewSsaid(app: AppEntry, current: String) {
        val newValue = Ssaid.newValue()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_det_ssaid_change)
            .setMessage(getString(R.string.om_det_ssaid_confirm1, app.label))
            .setPositiveButton(R.string.om_det_ssaid_new) { _, _ ->
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.om_det_ssaid_change)
                    .setMessage(getString(R.string.om_det_ssaid_confirm2, current, newValue, app.label))
                    .setPositiveButton(R.string.om_det_ssaid_apply) { _, _ -> applySsaid(app, newValue) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Backup, change only this app's entry, replace the file atomically as root, restart. The
     * restart is part of it: SettingsProvider holds the file in memory and would write its own
     * copy back otherwise.
     */
    private fun applySsaid(app: AppEntry, newValue: String) {
        lifecycleScope.launch {
            val error: String? = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = Ssaid.readBytes(userId) ?: return@runCatching getString(R.string.om_det_ssaid_needs_root)
                    val entry = Ssaid.parse(bytes).firstOrNull { it.packageName == app.packageName }
                        ?: return@runCatching getString(R.string.om_det_ssaid_no_entry)
                    val backup = saveBackup(bytes)
                    val changed = Ssaid.withValue(bytes, entry.uid, newValue)
                    val source = File(cacheDir, "settings_ssaid.om-new").apply { writeBytes(changed) }
                    PrivilegedCommand.run("am force-stop ${app.packageName.escapeShellArg()}")
                    val result = PrivilegedCommand.run(Ssaid.writeCommand(userId, source.path, Ssaid.sha256(changed)))
                    source.delete()
                    Log.d(TAG, "Ssaid ${app.packageName} uid=${entry.uid} backup=${backup.name} " +
                        "ok=${result.output.contains("OM_SSAID_OK")}")
                    if (!result.output.contains("OM_SSAID_OK")) {
                        return@runCatching result.output.lines().firstOrNull { it.startsWith("OM_SSAID_ERR") }
                            ?: result.output.take(200)
                    }
                    null
                }.getOrElse { it.message ?: it.toString() }
            }
            if (error != null) {
                Toast.makeText(this@DetectionsActivity, getString(R.string.om_det_ssaid_failed, error), Toast.LENGTH_LONG).show()
                return@launch
            }
            Toast.makeText(this@DetectionsActivity, R.string.om_det_ssaid_restarting, Toast.LENGTH_LONG).show()
            withContext(Dispatchers.IO) { PrivilegedCommand.run("svc power reboot || reboot") }
        }
    }

    // --- Leftover folders --------------------------------------------------------------------

    private fun findResidual() {
        lifecycleScope.launch {
            val installed = withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                packageManager.getInstalledPackages(PackageManager.MATCH_UNINSTALLED_PACKAGES).map { it.packageName }.toSet()
            }
            val found = withContext(Dispatchers.IO) { ResidualFolders.find(listFolders(), installed) }
            residualCount = found.size
            Log.d(TAG, "Residual ${found.joinToString(",") { it.path }}")
            render()
            if (found.isEmpty()) {
                Toast.makeText(this@DetectionsActivity, R.string.om_det_residual_none, Toast.LENGTH_SHORT).show()
                return@launch
            }
            MaterialAlertDialogBuilder(this@DetectionsActivity)
                .setTitle(R.string.om_det_counter_residual.let { getString(it, found.size.toString()) })
                .setMessage(getString(R.string.om_det_residual_delete_confirm, found.size,
                    found.joinToString("\n") { it.path.removePrefix("/storage/emulated/0/") }))
                .setPositiveButton(R.string.delete) { _, _ -> deleteResidual(found.map { it.path }) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /** Android/data, media, obb and the top of the storage; Android 11+ hides Android/data and obb. */
    private fun listFolders(): List<String> {
        val result = mutableListOf<String>()
        val top = File("/storage/emulated/0")
        top.listFiles()?.filter { it.isDirectory }?.forEach { result += it.path }
        val hidden = Build.VERSION.SDK_INT >= 30
        if (hidden && via != PrivilegedCommand.Via.NONE) {
            result += PrivilegedCommand.run(ResidualFolders.listCommand()).output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        } else {
            for (dir in ResidualFolders.APP_DIRS) File(dir).listFiles()?.filter { it.isDirectory }?.forEach { result += it.path }
        }
        return result
    }

    private fun deleteResidual(paths: List<String>) {
        lifecycleScope.launch {
            val deleted = withContext(Dispatchers.IO) {
                paths.count { path ->
                    val file = File(path)
                    file.deleteRecursively() || (via != PrivilegedCommand.Via.NONE &&
                        PrivilegedCommand.run(ResidualFolders.deleteCommand(listOf(path))).isSuccess && !file.exists())
                }
            }
            Log.d(TAG, "Residual deleted $deleted of ${paths.size}")
            Toast.makeText(this@DetectionsActivity, getString(R.string.om_det_deleted, deleted), Toast.LENGTH_SHORT).show()
            residualCount = (residualCount ?: deleted) - deleted
            render()
        }
    }

    // --- Browser -----------------------------------------------------------------------------

    /** A local page in OM's own HTML viewer (no new browser): what a site reads without cookies. */
    private fun openFingerprintPage() {
        val page = File(cacheDir, "fingerprint.html")
        runCatching {
            assets.open("fingerprint.html").use { input -> page.outputStream().use { input.copyTo(it) } }
            me.zhanghai.android.files.viewer.html.HtmlViewerActivity.start(this, java8.nio.file.Paths.get(page.path))
        }.onFailure { Log.e(TAG, "Fingerprint page", it) }
    }

    // --- E2E ---------------------------------------------------------------------------------

    /** The emulator's app has no root: the test runs the logged commands itself with su. */
    private fun debugHooks() {
        intent.getStringExtra("DEMO_DET_PKG")?.let { pkg ->
            Log.d(TAG, "Commands block=[${IdentityPermission.blockCommand(pkg, "READ_PHONE_STATE")}] " +
                "restore=[${IdentityPermission.restoreCommand(pkg, "READ_PHONE_STATE")}] " +
                "query=[${IdentityPermission.queryCommand(pkg, "READ_PHONE_STATE")}]")
            apps.firstOrNull { it.packageName == pkg }?.let { showApp(it) }
        }
        intent.getStringExtra("DEMO_DET_APK")?.let { apk ->
            val index = index ?: return@let
            lifecycleScope.launch {
                val found = withContext(Dispatchers.IO) { TrackerScanner.scanApks(listOf(apk), index) }
                Log.d(TAG, "Apk trackers=${found.mapNotNull { index.byId[it]?.name }.sorted()}")
            }
        }
        intent.getStringExtra("DEMO_SSAID_RESET_IN")?.let { input ->
            val output = intent.getStringExtra("DEMO_SSAID_RESET_OUT") ?: return@let
            val pkg = intent.getStringExtra("DEMO_SSAID_RESET_PKG") ?: return@let
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching {
                    val bytes = File(input).readBytes()
                    val entry = Ssaid.parse(bytes).first { it.packageName == pkg }
                    val backup = saveBackup(bytes)
                    val newValue = intent.getStringExtra("DEMO_SSAID_RESET_VALUE") ?: Ssaid.newValue()
                    val changed = Ssaid.withValue(bytes, entry.uid, newValue)
                    File(output).writeBytes(changed)
                    File(output + ".sh").writeText(Ssaid.writeCommand(userId, output, Ssaid.sha256(changed)) + "\n")
                    Log.d(TAG, "Ssaid reset pkg=$pkg uid=${entry.uid} old=${entry.value} new=$newValue " +
                        "bytes=${bytes.size}->${changed.size} backup=${backup.name} same=${backup.readBytes().contentEquals(bytes)}")
                }.onFailure { Log.e(TAG, "Ssaid reset failed: ${it.message}") }
            }
        }
        if (intent.getBooleanExtra("DEMO_DET_SCAN", false)) scanTrackers()
        if (intent.getBooleanExtra("DEMO_DET_RESIDUAL", false)) findResidual()
        if (intent.getBooleanExtra("DEMO_DET_BROWSER", false)) openFingerprintPage()
    }

    companion object {
        private const val TAG = "OMDetections"
        private const val TRACKERS_ASSET = "trackers_exodus.json"
        // Changing an app's ANDROID_ID stays read only for users until the 5-step emulator
        // protocol passes on every image (step 4 once failed on Android 16). The debug hook
        // (DEMO_SSAID_RESET_*) still runs it in CI.
        private const val SSAID_WRITE_ENABLED = false
    }
}
