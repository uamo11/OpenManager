/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Dialog
import android.content.res.ColorStateList
import android.os.Bundle
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.show

/**
 * The "+" dialog: only a name, and the name says what is made, like MT Manager. No extension makes
 * a folder, "name.ext" a file, ".jks"/".bks" opens the keystore generator and ".zip" an empty zip.
 */
class CreateItemDialogFragment : CreateFileDialogFragment() {
    private val itemListener: Listener
        get() = super.listener as Listener

    @StringRes
    override val titleRes: Int = R.string.om_create_item_title

    override val extensions = listOf(
        ".txt", ".json", ".xml", ".java", ".kt", ".smali", ".sh", ".md", ".html",
        ".py", ".log", ".zip", ".jks", ".bks"
    )

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = super.onCreateDialog(savedInstanceState)
        binding.nameLayout.apply {
            setStartIconDrawable(R.drawable.directory_icon_white_24dp)
            setStartIconTintList(ColorStateList.valueOf(0xFFFFCA28.toInt()))
            hint = getString(R.string.om_create_item_hint)
            helperText = getString(R.string.om_create_item_helper)
        }
        return dialog
    }

    override fun onOk(name: String) {
        itemListener.createItem(name)
    }

    enum class Kind { DIRECTORY, FILE, EMPTY_ZIP, JKS, BKS }

    companion object {
        fun kindOf(name: String): Kind {
            val dot = name.lastIndexOf('.')
            if (dot < 0) return Kind.DIRECTORY
            return when (name.substring(dot + 1).lowercase()) {
                "jks", "keystore" -> Kind.JKS
                "bks" -> Kind.BKS
                "zip" -> Kind.EMPTY_ZIP
                else -> Kind.FILE
            }
        }

        /** A zip with no entries: only its end of central directory record. */
        val EMPTY_ZIP = ByteArray(22).also {
            it[0] = 0x50
            it[1] = 0x4b
            it[2] = 0x05
            it[3] = 0x06
        }

        fun show(fragment: Fragment) {
            CreateItemDialogFragment().show(fragment)
        }
    }

    interface Listener : CreateFileDialogFragment.Listener {
        fun createItem(name: String)
    }
}
