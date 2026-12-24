/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Dialog
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ArrayAdapter
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import androidx.fragment.app.FragmentActivity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.linux.SdCardAccess
import me.zhanghai.android.files.util.getPackageArchiveInfoCompat
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.ui.bindToLifecycle
import me.zhanghai.android.files.ui.dismissSafely
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.show
import java.io.File
import java.io.FileOutputStream

class ApkQuickEditDialogFragment : AppCompatDialogFragment() {

    private val args by args<Args>()

    private var selectedIconBytes: ByteArray? = null

    private val pickIconLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            try {
                val bytes = requireContext().contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes != null && bytes.isNotEmpty()) {
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bitmap != null) {
                        dialog?.findViewById<ImageView>(R.id.ivQuickEditIcon)?.setImageBitmap(bitmap)
                        selectedIconBytes = bytes
                        Toast.makeText(requireContext(), R.string.om_apk_icon_selected, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(requireContext(), R.string.om_apk_image_unsupported, Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(requireContext(), getString(R.string.om_apk_edit_icon_load_error_format, e.message ?: ""), Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val file = args.file

        val view = LayoutInflater.from(context).inflate(R.layout.dialog_apk_quick_edit, null)
        val ivIcon = view.findViewById<ImageView>(R.id.ivQuickEditIcon)
        val tvSubtitle = view.findViewById<TextView>(R.id.tvQuickEditSubtitle)
        val progressBar = view.findViewById<ProgressBar>(R.id.progressBar)
        val layoutForm = view.findViewById<LinearLayout>(R.id.layoutForm)

        val tilAppName = view.findViewById<TextInputLayout>(R.id.tilAppName)
        val etAppName = view.findViewById<TextInputEditText>(R.id.etAppName)

        val tilPackageName = view.findViewById<TextInputLayout>(R.id.tilPackageName)
        val etPackageName = view.findViewById<TextInputEditText>(R.id.etPackageName)

        val etVersionName = view.findViewById<TextInputEditText>(R.id.etVersionName)
        val etVersionCode = view.findViewById<TextInputEditText>(R.id.etVersionCode)

        val actvMinSdk = view.findViewById<MaterialAutoCompleteTextView>(R.id.actvMinSdk)
        val actvTargetSdk = view.findViewById<MaterialAutoCompleteTextView>(R.id.actvTargetSdk)
        val actvInstallLocation = view.findViewById<MaterialAutoCompleteTextView>(R.id.actvInstallLocation)
        val cbAutoSign = view.findViewById<MaterialCheckBox>(R.id.cbAutoSign)
        val cbDebuggable = view.findViewById<MaterialCheckBox>(R.id.cbDebuggable)
        val cbExtractNativeLibs = view.findViewById<MaterialCheckBox>(R.id.cbExtractNativeLibs)

        tvSubtitle.text = file.name

        ivIcon.setOnClickListener {
            pickIconLauncher.launch("image/*")
        }

        // Setup SDK version suggestions
        val sdkSuggestions = listOf(
            "21 (Android 5.0 Lollipop)",
            "22 (Android 5.1 Lollipop MR1)",
            "23 (Android 6.0 Marshmallow)",
            "24 (Android 7.0 Nougat)",
            "25 (Android 7.1 Nougat MR1)",
            "26 (Android 8.0 Oreo)",
            "27 (Android 8.1 Oreo MR1)",
            "28 (Android 9.0 Pie)",
            "29 (Android 10 Q)",
            "30 (Android 11 R)",
            "31 (Android 12 S)",
            "32 (Android 12L S_V2)",
            "33 (Android 13 Tiramisu)",
            "34 (Android 14 Upside Down Cake)",
            "35 (Android 15 Vanilla Ice Cream)",
            "36 (Android 16 Baklava)"
        )
        val sdkAdapter = ArrayAdapter(context, android.R.layout.simple_dropdown_item_1line, sdkSuggestions)
        actvMinSdk.setAdapter(sdkAdapter)
        actvTargetSdk.setAdapter(sdkAdapter)

        // Setup install location options
        val installLocationMap = listOf(
            0 to getString(R.string.apk_quick_edit_install_auto),
            1 to getString(R.string.apk_quick_edit_install_internal),
            2 to getString(R.string.apk_quick_edit_install_external),
            -1 to getString(R.string.apk_quick_edit_install_default)
        )
        val locationNames = installLocationMap.map { it.second }
        val locationAdapter = ArrayAdapter(context, android.R.layout.simple_dropdown_item_1line, locationNames)
        actvInstallLocation.setAdapter(locationAdapter)

        // Load existing APK launcher icon if possible
        try {
            val (packageInfo, closeable) = context.packageManager.getPackageArchiveInfoCompat(file.path, 0)
            closeable.use {
                val appInfo = packageInfo?.applicationInfo
                if (appInfo != null) {
                    try {
                        appInfo.sourceDir = file.path.toUserFriendlyString()
                        appInfo.publicSourceDir = file.path.toUserFriendlyString()
                    } catch (e: Exception) {}
                    val iconDrawable = appInfo.loadIcon(context.packageManager)
                    if (iconDrawable != null) {
                        ivIcon.setImageDrawable(iconDrawable)
                    }
                }
            }
        } catch (ignored: Exception) {}

        // Load APK info in background
        lifecycleScope.launch(Dispatchers.IO) {
            val localApk: File = try {
                if (file.path.isLinuxPath) {
                    file.path.toFile()
                } else {
                    val tmp = File(context.cacheDir, "quickedit_info_${System.currentTimeMillis()}_${file.name}")
                    file.path.newInputStream().use { inp ->
                        FileOutputStream(tmp).use { out -> inp.copyTo(out) }
                    }
                    tmp
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (!isAdded) return@withContext
                    Toast.makeText(context, getString(R.string.om_apk_edit_access_error_format, e.message ?: ""), Toast.LENGTH_SHORT).show()
                    try { dismissAllowingStateLoss() } catch (ignored: Exception) {}
                }
                return@launch
            }

            try {
                val info = ApkQuickEditEngine.loadQuickEditInfo(localApk)
                withContext(Dispatchers.Main) {
                    progressBar.isVisible = false
                    if (!isAdded) return@withContext
                    layoutForm.isVisible = true

                    if (args.clone) {
                        // Clone: a free package name and a label that tells the copy apart; the
                        // engine renames providers, permissions and task affinities to match.
                        val (clonePackage, cloneLabel) = ApkQuickEditEngine.suggestClone(
                            info.packageName, info.appName
                        ) { candidate -> isPackageInstalled(context, candidate) }
                        etAppName.setText(cloneLabel)
                        etPackageName.setText(clonePackage)
                        cbAutoSign.isChecked = true
                    } else {
                        etAppName.setText(info.appName)
                        etPackageName.setText(info.packageName)
                    }
                    etVersionName.setText(info.versionName)
                    etVersionCode.setText(info.versionCode.toString())
                    actvMinSdk.setText(info.minSdkVersion.toString(), false)
                    actvTargetSdk.setText(info.targetSdkVersion.toString(), false)

                    val defaultLocationText = installLocationMap.find { it.first == (info.installLocation ?: -1) }?.second
                        ?: locationNames.last()
                    actvInstallLocation.setText(defaultLocationText, false)

                    cbDebuggable.isChecked = info.isDebuggable
                    cbExtractNativeLibs.isChecked = info.isExtractNativeLibs ?: true
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    progressBar.isVisible = false
                    if (!isAdded) return@withContext
                    Toast.makeText(context, getString(R.string.om_apk_edit_manifest_error_format, e.message ?: ""), Toast.LENGTH_LONG).show()
                    try { dismissAllowingStateLoss() } catch (ignored: Exception) {}
                }
            } finally {
                if (!file.path.isLinuxPath && localApk.exists()) {
                    localApk.delete()
                }
            }
        }

        val alertDialog = MaterialAlertDialogBuilder(context)
            .apply { if (args.clone) setTitle(R.string.om_apk_clone_title) }
            .setView(view)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        alertDialog.setOnShowListener {
            val saveBtn = alertDialog.getButton(AlertDialog.BUTTON_POSITIVE)
            saveBtn.setOnClickListener {
                val newPackage = etPackageName.text?.toString()?.trim().orEmpty()
                if (newPackage.isNotEmpty() && !newPackage.matches(Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$"))) {
                    tilPackageName.error = getString(R.string.apk_quick_edit_invalid_package)
                    return@setOnClickListener
                }
                tilPackageName.error = null

                val newAppName = etAppName.text?.toString()?.trim()
                val newVerName = etVersionName.text?.toString()?.trim()
                val newVerCode = etVersionCode.text?.toString()?.trim()?.toIntOrNull()

                val minSdkRaw = actvMinSdk.text?.toString()?.takeWhile { it.isDigit() }?.toIntOrNull()
                val targetSdkRaw = actvTargetSdk.text?.toString()?.takeWhile { it.isDigit() }?.toIntOrNull()

                val selectedLocText = actvInstallLocation.text?.toString()
                val selectedLoc = installLocationMap.find { it.second == selectedLocText }?.first ?: -1

                val autoSign = cbAutoSign.isChecked
                val hostActivity = activity ?: return@setOnClickListener

                fun startQuickEditSave(finalTargetSdk: Int?) {
                    val savingDialog = MaterialAlertDialogBuilder(hostActivity)
                        .setTitle(R.string.apk_quick_edit)
                        .setMessage(R.string.apk_quick_edit_saving)
                        .setCancelable(false)
                        .create()
                        .bindToLifecycle(hostActivity)
                    savingDialog.show()

                    hostActivity.lifecycleScope.launch(Dispatchers.IO) {
                        var tempInputFile: File? = null
                        try {
                            val inputApk: File = if (file.path.isLinuxPath) {
                                file.path.toFile()
                            } else {
                                val tmp = File(hostActivity.cacheDir, "qe_in_${System.currentTimeMillis()}_${file.name}")
                                file.path.newInputStream().use { inp ->
                                    FileOutputStream(tmp).use { out -> inp.copyTo(out) }
                                }
                                tempInputFile = tmp
                                tmp
                            }

                            val baseName = file.name.removeSuffix(".apk")
                            val parentDir = if (file.path.isLinuxPath) {
                                file.path.toFile().parentFile ?: hostActivity.cacheDir
                            } else {
                                hostActivity.cacheDir
                            }

                            val suffix = if (args.clone) "clone" else "edited"
                            var outputApk = File(parentDir, "${baseName}_$suffix.apk")
                            var counter = 1
                            while (outputApk.exists()) {
                                outputApk = File(parentDir, "${baseName}_${suffix}_$counter.apk")
                                counter++
                            }

                            val options = ApkQuickEditEngine.QuickEditOptions(
                                appName = newAppName,
                                packageName = newPackage.takeIf { it.isNotBlank() },
                                versionCode = newVerCode,
                                versionName = newVerName,
                                minSdkVersion = minSdkRaw,
                                targetSdkVersion = finalTargetSdk,
                                installLocation = selectedLoc,
                                newIconBytes = selectedIconBytes,
                                debuggable = cbDebuggable.isChecked,
                                extractNativeLibs = cbExtractNativeLibs.isChecked,
                                autoSign = autoSign,
                                signingScheme = ApkSignerHelper.SignScheme.V1_AND_V2
                            )

                            SdCardAccess.writing(outputApk) { output ->
                                ApkQuickEditEngine.applyQuickEdit(inputApk, output, options) { progress ->
                                    hostActivity.lifecycleScope.launch(Dispatchers.Main.immediate) {
                                        if (hostActivity.isUiAlive && savingDialog.isShowing) {
                                            savingDialog.setMessage(progress)
                                        }
                                    }
                                }
                            }

                            withContext(Dispatchers.Main) {
                                savingDialog.dismissSafely()
                                alertDialog.dismissSafely()
                                if (!hostActivity.isUiAlive) return@withContext

                                (hostActivity as? FileListActivity)?.activeFragment?.reload()

                                val rootLayout = hostActivity.findViewById<View>(android.R.id.content)
                                if (rootLayout != null) {
                                    val snackbar = Snackbar.make(
                                        rootLayout,
                                        hostActivity.getString(R.string.apk_quick_edit_success, outputApk.name),
                                        Snackbar.LENGTH_LONG
                                    )
                                    snackbar.setAction(R.string.install) {
                                        (hostActivity as? FileListActivity)?.activeFragment?.installApkFile(outputApk)
                                    }
                                    snackbar.show()
                                } else {
                                    Toast.makeText(
                                        hostActivity,
                                        hostActivity.getString(R.string.apk_quick_edit_success, outputApk.name),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        } catch (e: Exception) {
                            e.printStackTrace()
                            me.zhanghai.android.files.app.CrashHandler.logHandledException(e, "ApkQuickEdit")
                            withContext(Dispatchers.Main) {
                                savingDialog.dismissSafely()
                                if (hostActivity.isUiAlive) {
                                    Toast.makeText(
                                        hostActivity,
                                        hostActivity.getString(R.string.apk_quick_edit_error, e.message ?: e.javaClass.simpleName),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        } finally {
                            tempInputFile?.delete()
                        }
                    }
                }

                if (Build.VERSION.SDK_INT >= 35 && targetSdkRaw != null && targetSdkRaw < 24) {
                    MaterialAlertDialogBuilder(hostActivity)
                        .setTitle(R.string.om_apk_low_target_title)
                        .setMessage(hostActivity.getString(R.string.om_apk_low_target_message, targetSdkRaw))
                        .setPositiveButton(R.string.om_apk_raise_to_24) { _, _ -> startQuickEditSave(24) }
                        .setNegativeButton(hostActivity.getString(R.string.om_apk_keep_target, targetSdkRaw)) { _, _ -> startQuickEditSave(targetSdkRaw) }
                        .setNeutralButton(android.R.string.cancel, null)
                        .show()
                    return@setOnClickListener
                }

                startQuickEditSave(targetSdkRaw)
            }
        }

        return alertDialog
    }

    @Parcelize
    class Args(val file: FileItem, val clone: Boolean = false) : ParcelableArgs

    companion object {
        private fun isPackageInstalled(context: android.content.Context, packageName: String): Boolean =
            try {
                context.packageManager.getPackageInfo(packageName, 0)
                true
            } catch (_: Exception) {
                false
            }

        /** Clone APK: the quick edit with a new package and label filled in, signed on save. */
        fun showClone(file: FileItem, activity: FragmentActivity) {
            ApkQuickEditDialogFragment().putArgs(Args(file, clone = true))
                .show(activity.supportFragmentManager, "ApkQuickEditDialogFragment")
        }

        fun show(file: FileItem, fragment: Fragment) {
            val fm = try {
                fragment.parentFragmentManager
            } catch (e: Exception) {
                fragment.childFragmentManager
            }
            ApkQuickEditDialogFragment().putArgs(Args(file)).show(fm, "ApkQuickEditDialogFragment")
        }

        fun show(file: FileItem, activity: FragmentActivity) {
            ApkQuickEditDialogFragment().putArgs(Args(file)).show(activity.supportFragmentManager, "ApkQuickEditDialogFragment")
        }
    }
}
