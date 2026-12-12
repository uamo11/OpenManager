/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatDialog
import androidx.appcompat.widget.SearchView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.AxmlDecoder
import com.topjohnwu.superuser.Shell
import me.zhanghai.android.files.filelist.ApkInstallHelper
import me.zhanghai.android.files.provider.root.ShizukuShell
import me.zhanghai.android.files.util.escapeShellArg
import java.io.File
import java.util.zip.ZipFile

object AppDetailsViewerHelper {

    enum class ComponentType {
        ACTIVITY, SERVICE, RECEIVER, PROVIDER, PERMISSION
    }

    data class ComponentItem(
        val name: String,
        val subtitle: String,
        val type: ComponentType,
        val isExported: Boolean = false,
        val isGranted: Boolean = false,
        /** How a permission of an installed app is granted or revoked (null for an APK file). */
        val permission: PermissionToggle.Info? = null
    )

    /**
     * Displays a dialog exploring components: Activities (with launch action), Services,
     * Broadcast Receivers, Content Providers, and Permissions (App Manager Style).
     */
    fun showComponentsViewer(
        activity: Activity,
        packageName: String,
        appLabel: String,
        apkFile: File? = null
    ) {
        val pm = activity.packageManager
        var flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or
            PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS

        val pkgInfo = try {
            if (apkFile != null && apkFile.exists()) {
                pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            } else {
                pm.getPackageInfo(packageName, flags)
            }
        } catch (e: Exception) {
            Toast.makeText(activity, activity.getString(R.string.om_comp_load_error_format, e.message ?: ""), Toast.LENGTH_SHORT).show()
            return
        }

        if (pkgInfo == null) {
            Toast.makeText(activity, R.string.om_comp_pkg_info_error, Toast.LENGTH_SHORT).show()
            return
        }

        val permLabel = activity.getString(R.string.om_comp_permission_label)
        val activitiesList = pkgInfo.activities?.map {
            ComponentItem(
                name = it.name,
                subtitle = "Exported: ${it.exported}${if (it.permission != null) " • $permLabel: ${it.permission}" else ""}",
                type = ComponentType.ACTIVITY,
                isExported = it.exported
            )
        } ?: emptyList()

        val servicesList = pkgInfo.services?.map {
            ComponentItem(
                name = it.name,
                subtitle = "Exported: ${it.exported}${if (it.permission != null) " • $permLabel: ${it.permission}" else ""}",
                type = ComponentType.SERVICE,
                isExported = it.exported
            )
        } ?: emptyList()

        val receiversList = pkgInfo.receivers?.map {
            ComponentItem(
                name = it.name,
                subtitle = "Exported: ${it.exported}${if (it.permission != null) " • $permLabel: ${it.permission}" else ""}",
                type = ComponentType.RECEIVER,
                isExported = it.exported
            )
        } ?: emptyList()

        val providersList = pkgInfo.providers?.map {
            ComponentItem(
                name = it.name,
                subtitle = "Authority: ${it.authority} • Exported: ${it.exported}",
                type = ComponentType.PROVIDER,
                isExported = it.exported
            )
        } ?: emptyList()

        // An installed app (opened from Apps, or its own APK): its permissions as they are now,
        // each one with a switch (App Manager). An APK file's archive info has no grant state.
        val installedInfo = try {
            pm.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)?.takeIf { info ->
                apkFile == null || info.applicationInfo?.sourceDir == apkFile.absolutePath
            }
        } catch (_: Exception) {
            null
        }
        val permSource = installedInfo ?: pkgInfo
        val permFlags = permSource.requestedPermissionsFlags
        val permissionsList = permSource.requestedPermissions?.mapIndexed { idx, perm ->
            val granted = if (permFlags != null && idx < permFlags.size) {
                (permFlags[idx] and PackageInfoCompat.REQUESTED_PERMISSION_GRANTED) != 0
            } else {
                pm.checkPermission(perm, packageName) == PackageManager.PERMISSION_GRANTED
            }
            ComponentItem(
                name = perm,
                subtitle = activity.getString(if (granted) R.string.om_app_perm_granted else R.string.om_app_perm_denied),
                type = ComponentType.PERMISSION,
                isGranted = granted,
                permission = if (installedInfo != null) PermissionToggle.classify(pm, perm) else null
            )
        } ?: emptyList()
        // The current state of each permission (app ops are read with root or Shizuku).
        val permGranted = HashMap<String, Boolean>()
        for (item in permissionsList) permGranted[item.name] = item.isGranted
        val busyPermissions = HashSet<String>()

        val dialog = AppCompatDialog(activity)
        dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_app_components_viewer, null)
        dialog.setContentView(view)

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val dm = activity.resources.displayMetrics
            val targetWidth = (dm.widthPixels * 0.95).toInt().coerceAtMost((600 * dm.density).toInt())
            val targetHeight = (dm.heightPixels * 0.85).toInt()
            setLayout(targetWidth, targetHeight)
        }

        view.findViewById<TextView>(R.id.tvDialogAppTitle).text = appLabel
        view.findViewById<TextView>(R.id.tvDialogAppSubtitle).text = packageName

        val cachedIcon = NativeAppIconLoader.getCached(packageName)
        if (cachedIcon != null) {
            view.findViewById<ImageView>(R.id.ivDialogAppIcon).setImageDrawable(cachedIcon)
        } else {
            view.findViewById<ImageView>(R.id.ivDialogAppIcon).setImageResource(R.drawable.file_apk_icon)
        }

        view.findViewById<Button>(R.id.btnDialogClose).setOnClickListener {
            dialog.dismiss()
        }

        val tabLayout = view.findViewById<TabLayout>(R.id.tabLayoutComponents)
        tabLayout.addTab(tabLayout.newTab().setText(activity.getString(R.string.om_app_tab_activities, activitiesList.size)))
        tabLayout.addTab(tabLayout.newTab().setText(activity.getString(R.string.om_app_tab_services, servicesList.size)))
        tabLayout.addTab(tabLayout.newTab().setText(activity.getString(R.string.om_app_tab_receivers, receiversList.size)))
        tabLayout.addTab(tabLayout.newTab().setText(activity.getString(R.string.om_app_tab_providers, providersList.size)))
        tabLayout.addTab(tabLayout.newTab().setText(activity.getString(R.string.om_app_tab_permissions, permissionsList.size)))

        val rv = view.findViewById<RecyclerView>(R.id.rvComponents)
        val emptyText = view.findViewById<TextView>(R.id.tvEmptyComponents)
        rv.layoutManager = LinearLayoutManager(activity)

        var currentTabIndex = 0
        var filterQuery = ""

        fun getActiveList(): List<ComponentItem> {
            val baseList = when (currentTabIndex) {
                0 -> activitiesList
                1 -> servicesList
                2 -> receiversList
                3 -> providersList
                else -> permissionsList
            }
            if (filterQuery.isBlank()) return baseList
            val q = filterQuery.lowercase()
            return baseList.filter { it.name.lowercase().contains(q) || it.subtitle.lowercase().contains(q) }
        }

        val componentAdapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount(): Int = getActiveList().size

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val itemView = LayoutInflater.from(parent.context).inflate(R.layout.item_app_component, parent, false)
                return object : RecyclerView.ViewHolder(itemView) {}
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val item = getActiveList()[position]
                val v = holder.itemView
                val ivIcon = v.findViewById<ImageView>(R.id.ivComponentIcon)
                val tvName = v.findViewById<TextView>(R.id.tvComponentName)
                val tvSub = v.findViewById<TextView>(R.id.tvComponentSubtitle)
                val btnLaunch = v.findViewById<Button>(R.id.btnLaunchComponent)
                val switch = v.findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switchComponent)

                tvName.text = item.name
                tvSub.text = item.subtitle

                when (item.type) {
                    ComponentType.ACTIVITY -> {
                        ivIcon.setImageResource(R.drawable.exit_to_app_icon_white_24dp)
                        ivIcon.setColorFilter(Color.parseColor("#42A5F5"))
                        btnLaunch.visibility = View.VISIBLE
                        btnLaunch.setOnClickListener {
                            try {
                                val launchIntent = Intent().apply {
                                    setClassName(packageName, item.name)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                activity.startActivity(launchIntent)
                                Toast.makeText(activity, activity.getString(R.string.om_app_starting_component, item.name.substringAfterLast('.')), Toast.LENGTH_SHORT).show()
                            } catch (se: SecurityException) {
                                // Try starting with elevated privileges (Root / Shizuku) for private or unexported activities
                                var startedElevated = false
                                val compName = "$packageName/${item.name}"
                                val amCmd = "am start -n $compName"
                                if (ApkInstallHelper.isRootAvailable()) {
                                    val res = Shell.cmd(amCmd).exec()
                                    if (res.isSuccess) startedElevated = true
                                } else if (ApkInstallHelper.isShizukuAvailable()) {
                                    val res = ShizukuShell.exec(amCmd)
                                    if (res.isSuccess) startedElevated = true
                                }

                                if (startedElevated) {
                                    Toast.makeText(activity, activity.getString(R.string.om_comp_starting_elevated_format, item.name.substringAfterLast('.')), Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(activity, R.string.om_comp_private_or_perm_required, Toast.LENGTH_LONG).show()
                                }
                            } catch (e: Exception) {
                                Toast.makeText(activity, activity.getString(R.string.om_error_format, e.message ?: ""), Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                    ComponentType.SERVICE -> {
                        ivIcon.setImageResource(R.drawable.ic_running_apps)
                        ivIcon.setColorFilter(Color.parseColor("#66BB6A"))
                        btnLaunch.visibility = View.GONE
                    }
                    ComponentType.RECEIVER -> {
                        ivIcon.setImageResource(R.drawable.notification_icon_white_24dp)
                        ivIcon.setColorFilter(Color.parseColor("#FFA726"))
                        btnLaunch.visibility = View.GONE
                    }
                    ComponentType.PROVIDER -> {
                        ivIcon.setImageResource(R.drawable.shared_directory_icon_white_24dp)
                        ivIcon.setColorFilter(Color.parseColor("#AB47BC"))
                        btnLaunch.visibility = View.GONE
                    }
                    ComponentType.PERMISSION -> {
                        ivIcon.setImageResource(R.drawable.shield_icon_white_24dp)
                        val granted = permGranted[item.name] ?: item.isGranted
                        val info = item.permission
                        tvSub.text = permissionSubtitle(activity, granted, info)
                        if (granted) {
                            ivIcon.setColorFilter(Color.parseColor("#00E676"))
                            tvSub.setTextColor(Color.parseColor("#00E676"))
                        } else {
                            ivIcon.setColorFilter(Color.parseColor("#EF5350"))
                            tvSub.setTextColor(Color.parseColor("#EF5350"))
                        }
                        btnLaunch.visibility = View.GONE
                        if (info != null && info.kind != PermissionToggle.Kind.FIXED) {
                            switch.visibility = View.VISIBLE
                            switch.setOnCheckedChangeListener(null)
                            switch.isChecked = granted
                            switch.isEnabled = item.name !in busyPermissions
                            switch.setOnCheckedChangeListener { button, checked ->
                                if (PrivilegedCommand.available() == PrivilegedCommand.Via.NONE) {
                                    if (me.zhanghai.android.files.BuildConfig.DEBUG) {
                                        android.util.Log.d(
                                            "OMPermToggle",
                                            "no root or Shizuku command=${PermissionToggle.command(packageName, info, checked)}"
                                        )
                                    }
                                    Toast.makeText(activity, R.string.om_comp_perm_needs_privilege, Toast.LENGTH_LONG).show()
                                    // Bound again: the switch goes back to the real state.
                                    notifyDataSetChanged()
                                    return@setOnCheckedChangeListener
                                }
                                busyPermissions += item.name
                                button.isEnabled = false
                                val adapter = this
                                Thread({
                                    val command = PermissionToggle.command(packageName, info, checked)!!
                                    val result = PrivilegedCommand.run(command)
                                    val now = readPermissionState(pm, packageName, info)
                                    if (me.zhanghai.android.files.BuildConfig.DEBUG) {
                                        android.util.Log.d(
                                            "OMPermToggle",
                                            "command=$command ok=${result.isSuccess} via=${result.via} granted=$now"
                                        )
                                    }
                                    activity.runOnUiThread {
                                        busyPermissions -= item.name
                                        if (now != null) permGranted[item.name] = now
                                        val done = result.isSuccess && (now == null || now == checked)
                                        val short = item.name.substringAfterLast('.')
                                        Toast.makeText(
                                            activity,
                                            if (done) {
                                                activity.getString(
                                                    if (checked) R.string.om_comp_perm_granted_format else R.string.om_comp_perm_revoked_format,
                                                    short
                                                )
                                            } else {
                                                activity.getString(
                                                    R.string.om_comp_perm_change_failed_format, short,
                                                    result.output.lineSequence().map { it.trim() }
                                                        .firstOrNull { it.isNotEmpty() } ?: result.via.name
                                                )
                                            },
                                            if (done) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                                        ).show()
                                        adapter.notifyDataSetChanged()
                                    }
                                }, "OMPermToggle").start()
                            }
                        } else {
                            switch.setOnCheckedChangeListener(null)
                            switch.visibility = View.GONE
                        }
                    }
                }
                if (item.type != ComponentType.PERMISSION) {
                    switch.setOnCheckedChangeListener(null)
                    switch.visibility = View.GONE
                }

                v.setOnClickListener {
                    val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(ClipData.newPlainText("Component", item.name))
                    Toast.makeText(activity, activity.getString(R.string.om_copied_item_format, item.name), Toast.LENGTH_SHORT).show()
                }
            }
        }

        rv.adapter = componentAdapter

        fun refreshList() {
            val list = getActiveList()
            emptyText.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            componentAdapter.notifyDataSetChanged()
        }

        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                currentTabIndex = tab?.position ?: 0
                refreshList()
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        val searchView = view.findViewById<SearchView>(R.id.searchViewComponents)
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                filterQuery = query.orEmpty()
                refreshList()
                return true
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                filterQuery = newText.orEmpty()
                refreshList()
                return true
            }
        })

        refreshList()
        dialog.show()

        if (me.zhanghai.android.files.BuildConfig.DEBUG) {
            // E2E: open on a given tab, and how each permission can be changed.
            activity.intent?.getIntExtra("DEMO_COMPONENTS_TAB", -1)?.takeIf { it in 0..4 }?.let {
                tabLayout.getTabAt(it)?.select()
            }
            for (item in permissionsList) {
                val info = item.permission
                android.util.Log.d(
                    "OMPermRow",
                    "${item.name} kind=${info?.kind} op=${info?.op} granted=${item.isGranted} " +
                        "revoke=${info?.let { PermissionToggle.command(packageName, it, false) }} " +
                        "grant=${info?.let { PermissionToggle.command(packageName, it, true) }}"
                )
            }
        }
        // App ops (CHANGE_WIFI_STATE, WRITE_SETTINGS…): their mode is read with root or Shizuku.
        if (permissionsList.any { it.permission?.kind == PermissionToggle.Kind.APP_OP }) {
            Thread({
                if (PrivilegedCommand.available() == PrivilegedCommand.Via.NONE) return@Thread
                val result = PrivilegedCommand.run(PermissionToggle.readOpsCommand(packageName))
                if (!result.isSuccess) return@Thread
                val modes = PermissionToggle.parseOps(result.output)
                activity.runOnUiThread {
                    for (item in permissionsList) {
                        val info = item.permission?.takeIf { it.kind == PermissionToggle.Kind.APP_OP } ?: continue
                        val mode = modes[PermissionToggle.opName(info.op!!)]
                        // Special access is its op alone; a normal one not granted at install stays not
                        // granted, whatever its op says.
                        permGranted[item.name] = PermissionToggle.isAllowed(mode, info) &&
                            (info.specialAccess || item.isGranted)
                    }
                    if (dialog.isShowing) componentAdapter.notifyDataSetChanged()
                }
            }, "OMPermOps").start()
        }
    }

    private fun permissionSubtitle(context: Context, granted: Boolean, info: PermissionToggle.Info?): String {
        val state = context.getString(if (granted) R.string.om_app_perm_granted else R.string.om_app_perm_denied)
        val kind = when (info?.kind) {
            PermissionToggle.Kind.RUNTIME -> context.getString(R.string.om_comp_perm_kind_runtime)
            PermissionToggle.Kind.APP_OP -> context.getString(R.string.om_comp_perm_kind_app_op_format, PermissionToggle.opName(info!!.op!!))
            PermissionToggle.Kind.FIXED -> context.getString(R.string.om_comp_perm_kind_fixed)
            null -> return state
        }
        return "$state • $kind"
    }

    /** Blocking: whether [info] is granted to [packageName] now (null when it cannot be read). */
    private fun readPermissionState(pm: PackageManager, packageName: String, info: PermissionToggle.Info): Boolean? =
        when (info.kind) {
            PermissionToggle.Kind.RUNTIME ->
                pm.checkPermission(info.permission, packageName) == PackageManager.PERMISSION_GRANTED
            PermissionToggle.Kind.APP_OP -> {
                val result = PrivilegedCommand.run(PermissionToggle.readOpsCommand(packageName))
                if (!result.isSuccess) {
                    null
                } else {
                    val mode = PermissionToggle.parseOps(result.output)[PermissionToggle.opName(info.op!!)]
                    PermissionToggle.isAllowed(mode, info) && (
                        info.specialAccess ||
                            pm.checkPermission(info.permission, packageName) == PackageManager.PERMISSION_GRANTED
                        )
                }
            }
            PermissionToggle.Kind.FIXED -> null
        }

    /**
     * Decodes and displays AndroidManifest.xml from an APK or installed app in a dedicated viewer.
     */
    fun showManifestViewer(activity: Activity, apkFile: File, appLabel: String) {
        var effectiveApk = apkFile
        var tempCopiedFile: File? = null

        if (!effectiveApk.exists() || !effectiveApk.canRead()) {
            // Attempt elevated copy to cacheDir if root or Shizuku available (for protected system APKs)
            val cacheCopy = File(activity.cacheDir, "manifest_tmp_${System.currentTimeMillis()}.apk")
            var copied = false
            if (ApkInstallHelper.isRootAvailable()) {
                val res = Shell.cmd("cp ${effectiveApk.absolutePath.escapeShellArg()} ${cacheCopy.absolutePath.escapeShellArg()} && chmod 644 ${cacheCopy.absolutePath.escapeShellArg()}").exec()
                if (res.isSuccess && cacheCopy.exists() && cacheCopy.length() > 0L) {
                    copied = true
                }
            } else if (ApkInstallHelper.isShizukuAvailable()) {
                val res = ShizukuShell.exec("cp ${effectiveApk.absolutePath.escapeShellArg()} ${cacheCopy.absolutePath.escapeShellArg()} && chmod 644 ${cacheCopy.absolutePath.escapeShellArg()}")
                if (res.isSuccess && cacheCopy.exists() && cacheCopy.length() > 0L) {
                    copied = true
                }
            }

            if (copied) {
                effectiveApk = cacheCopy
                tempCopiedFile = cacheCopy
            } else {
                Toast.makeText(activity, R.string.om_app_apk_unreadable, Toast.LENGTH_SHORT).show()
                return
            }
        }

        var xmlText: String? = null
        try {
            ZipFile(effectiveApk).use { zip ->
                val entry = zip.getEntry("AndroidManifest.xml")
                if (entry != null) {
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    xmlText = if (AxmlDecoder.isAxml(bytes)) {
                        AxmlDecoder.decode(bytes)
                    } else {
                        String(bytes, Charsets.UTF_8)
                    }
                }
            }
        } catch (e: Exception) {
            xmlText = "// ${activity.getString(R.string.om_manifest_decode_error_format, e.message ?: "")}\n"
        } finally {
            tempCopiedFile?.delete()
        }

        if (xmlText.isNullOrBlank()) {
            Toast.makeText(activity, R.string.om_manifest_not_found_in_apk, Toast.LENGTH_SHORT).show()
            return
        }

        val dialog = AppCompatDialog(activity)
        dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_manifest_viewer, null)
        dialog.setContentView(view)

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val dm = activity.resources.displayMetrics
            val targetWidth = (dm.widthPixels * 0.95).toInt().coerceAtMost((650 * dm.density).toInt())
            val targetHeight = (dm.heightPixels * 0.85).toInt()
            setLayout(targetWidth, targetHeight)
        }

        view.findViewById<TextView>(R.id.tvManifestTitle).text = "AndroidManifest.xml • $appLabel"
        val tvContent = view.findViewById<TextView>(R.id.tvManifestContent)
        tvContent.text = xmlText

        view.findViewById<Button>(R.id.btnCopyManifest).setOnClickListener {
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("AndroidManifest.xml", xmlText))
            Toast.makeText(activity, R.string.om_manifest_copied, Toast.LENGTH_SHORT).show()
        }

        view.findViewById<Button>(R.id.btnCloseManifest).setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    private object PackageInfoCompat {
        const val REQUESTED_PERMISSION_GRANTED = 2
    }
}
