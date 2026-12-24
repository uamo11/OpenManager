/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.fileaction

import android.app.Dialog
import android.content.DialogInterface
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.compat.createOpenDocumentTreeIntentCompat
import me.zhanghai.android.files.compat.getDescriptionCompat
import me.zhanghai.android.files.file.asDocumentTreeUriOrNull
import me.zhanghai.android.files.file.takePersistablePermission
import me.zhanghai.android.files.provider.linux.SdCardAccess
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.finish
import me.zhanghai.android.files.util.launchSafe

/** Says why the SD card has to be chosen in the system's picker, opens it and keeps the answer. */
class SdCardPermissionDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    private var isListenerNotified = false

    /** Something other than the card itself was chosen. */
    private var isWrongFolder = false

    private val pickLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result -> result.data?.data?.let { onPicked(it) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        isWrongFolder = savedInstanceState?.getBoolean(STATE_WRONG_FOLDER) ?: false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putBoolean(STATE_WRONG_FOLDER, isWrongFolder)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        MaterialAlertDialogBuilder(requireContext(), theme)
            .setTitle(R.string.om_sd_card_permission_title)
            .setMessage(message())
            .setPositiveButton(R.string.om_sd_card_permission_choose, null)
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .create()
            .apply {
                setCanceledOnTouchOutside(false)
                // The dialog stays behind the picker: it closes only with the card allowed.
                setOnShowListener {
                    getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { onChoose() }
                }
            }

    private fun message(): String {
        val card = SdCardAccess.volumeOf(args.volume)?.getDescriptionCompat(requireContext()) ?: args.volume
        return getString(
            if (isWrongFolder) R.string.om_sd_card_permission_wrong_format
            else R.string.om_sd_card_permission_message_format, card
        )
    }

    private fun onChoose() {
        val volume = SdCardAccess.volumeOf(args.volume)
        if (volume == null) {
            // Taken out meanwhile.
            finish()
            return
        }
        pickLauncher.launchSafe(volume.createOpenDocumentTreeIntentCompat(), this)
    }

    private fun onPicked(uri: Uri) {
        val treeUri = uri.asDocumentTreeUriOrNull()
        val isCard = treeUri != null && treeUri.documentId == "${args.volume}:"
        if (BuildConfig.DEBUG) Log.d("OMSdCard", "picked ${treeUri?.documentId} card=$isCard")
        if (isCard && treeUri!!.takePersistablePermission() && SdCardAccess.onPermissionTaken(args.volume)) {
            notifyListenerOnce(true)
            finish()
            return
        }
        isWrongFolder = true
        (dialog as? AlertDialog)?.setMessage(message())
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)

        finish()
    }

    fun onFinish() {
        notifyListenerOnce(false)
    }

    private fun notifyListenerOnce(isAllowed: Boolean) {
        if (isListenerNotified) return
        args.listener(isAllowed)
        isListenerNotified = true
    }

    companion object {
        private const val STATE_WRONG_FOLDER = "wrong_folder"
    }

    @Parcelize
    class Args(
        val volume: String,
        val listener: @WriteWith<ArchivePasswordDialogFragment.Args.ListenerParceler>() (Boolean) -> Unit
    ) : ParcelableArgs
}
