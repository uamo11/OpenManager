/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.ActivityManager
import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.isGone
import androidx.fragment.app.Fragment
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filejob.NativeExtractor
import me.zhanghai.android.files.databinding.CreateArchiveDialogBinding
import me.zhanghai.android.files.databinding.NameDialogNameIncludeBinding
import me.zhanghai.android.files.provider.archive.archiver.CompressionLevels
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.hideSoftInput
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.setTextWithSelection
import me.zhanghai.android.files.util.show
import me.zhanghai.android.files.util.takeIfNotEmpty
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.libarchive.Archive

class CreateArchiveDialogFragment : FileNameDialogFragment() {
    private val args by args<Args>()

    override val binding: Binding
        get() = super.binding as Binding

    override val listener: Listener
        get() = super.listener as Listener

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = super.onCreateDialog(savedInstanceState)

        if (savedInstanceState == null) {
            val files = args.files
            var name: String? = null
            if (files.size == 1) {
                name = files.single().path.fileName.toString()
            } else {
                val parent = files.mapTo(mutableSetOf()) { it.path.parent }.singleOrNull()
                if (parent != null && parent.nameCount > 0) {
                    name = parent.fileName.toString()
                }
            }
            name?.let { binding.nameEdit.setTextWithSelection(it) }
        }
        val levels = resources.getStringArray(R.array.file_create_archive_level_entries)
        binding.levelEdit.setAdapter(
            ArrayAdapter(requireContext(), android.R.layout.simple_dropdown_item_1line, levels)
        )
        if (savedInstanceState == null) {
            selectedLevel = Settings.CREATE_ARCHIVE_LEVEL.valueCompat
                .coerceIn(0, CompressionLevels.COUNT - 1)
        } else {
            selectedLevel = savedInstanceState.getInt(STATE_LEVEL, CompressionLevels.NORMAL)
        }
        binding.levelEdit.setText(levels[selectedLevel], false)
        binding.levelEdit.setOnItemClickListener { _, _, position, _ -> selectedLevel = position }
        // The name field's keyboard left the list room for four levels: a tap closes it and
        // opens the list once the dialog has moved (opened at once, the list was dismissed by
        // the move and the first tap seemed to do nothing).
        binding.levelEdit.setOnTouchListener { view, event ->
            if (event.actionMasked == android.view.MotionEvent.ACTION_UP) {
                val edit = view as MaterialAutoCompleteTextView
                if (edit.isPopupShowing) {
                    edit.dismissDropDown()
                } else {
                    view.hideSoftInput()
                    view.postDelayed({ if (isAdded && !edit.isPopupShowing) edit.showDropDown() }, 300)
                }
            }
            true
        }
        binding.typeGroup.setOnCheckedChangeListener { _, _ -> updatePasswordLayoutVisibility() }
        updatePasswordLayoutVisibility()
        return dialog
    }

    private var selectedLevel = CompressionLevels.NORMAL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (args.files.isEmpty()) {
            // The selection was too large to save and the process died: there is nothing to act on.
            dismissAllowingStateLoss()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_LEVEL, selectedLevel)
    }

    @StringRes
    override val titleRes: Int = R.string.file_create_archive_title

    override fun onInflateBinding(inflater: LayoutInflater): NameDialogFragment.Binding =
        Binding.inflate(inflater)

    override val name: String
        get() {
            val extension = when (val checkedId = binding.typeGroup.checkedRadioButtonId) {
                R.id.zipRadio -> "zip"
                R.id.tarXzRadio -> "tar.xz"
                R.id.sevenZRadio -> "7z"
                // MdxBuilder text (dict.txt) -> dict.mdx; files and folders -> .mdd.
                R.id.mdictRadio -> return if (isMdxSource) {
                    "${super.name.removeSuffix(".txt").removeSuffix(".TXT")}.mdx"
                } else {
                    "${super.name}.mdd"
                }
                else -> throw AssertionError(checkedId)
            }
            return "${super.name}.$extension"
        }

    private val isMdxSource: Boolean
        get() = args.files.singleOrNull()?.let {
            !it.attributes.isDirectory && it.path.fileName.toString().endsWith(".txt", ignoreCase = true)
        } == true

    private val isMdict: Boolean
        get() = binding.typeGroup.checkedRadioButtonId == R.id.mdictRadio

    private val isPasswordSupported: Boolean
        get() = when (val checkedId = binding.typeGroup.checkedRadioButtonId) {
            R.id.zipRadio -> true
            R.id.tarXzRadio, R.id.sevenZRadio, R.id.mdictRadio -> false
            else -> throw AssertionError(checkedId)
        }

    private fun updatePasswordLayoutVisibility() {
        binding.passwordLayout.isGone = !isPasswordSupported
        binding.levelLayout.isGone = isMdict
        binding.mdictHint.isGone = !isMdict
    }

    override fun onOk(name: String) {
        if (isMdict) {
            listener.archive(
                args.files, name, NativeExtractor.FORMAT_MDICT, Archive.FILTER_NONE, null,
                CompressionLevels.LIBARCHIVE_DEFAULT
            )
            return
        }
        val (format, filter) = when (val checkedId = binding.typeGroup.checkedRadioButtonId) {
            R.id.zipRadio -> Archive.FORMAT_ZIP to Archive.FILTER_NONE
            R.id.tarXzRadio -> Archive.FORMAT_TAR to Archive.FILTER_XZ
            R.id.sevenZRadio -> Archive.FORMAT_7ZIP to Archive.FILTER_NONE
            else -> throw AssertionError(checkedId)
        }
        val password = if (isPasswordSupported) {
            binding.passwordEdit.text!!.toString().takeIfNotEmpty()
        } else {
            null
        }
        Settings.CREATE_ARCHIVE_LEVEL.putValue(selectedLevel)
        val totalRam = ActivityManager.MemoryInfo().also {
            requireContext().getSystemService(ActivityManager::class.java)?.getMemoryInfo(it)
        }.totalMem
        val level = CompressionLevels.libarchiveLevel(selectedLevel, format, filter, totalRam)
        listener.archive(args.files, name, format, filter, password, level)
    }

    companion object {
        private const val STATE_LEVEL = "om_create_archive_level"

        fun show(files: FileItemSet, fragment: Fragment) {
            CreateArchiveDialogFragment().putArgs(Args(files)).show(fragment)
        }
    }

    @Parcelize
    class Args(val files: FileItemSet) : ParcelableArgs

    protected class Binding private constructor(
        root: View,
        nameLayout: TextInputLayout,
        nameEdit: EditText,
        val typeGroup: RadioGroup,
        val passwordLayout: TextInputLayout,
        val passwordEdit: TextInputEditText,
        val levelEdit: MaterialAutoCompleteTextView,
        val levelLayout: TextInputLayout,
        val mdictHint: TextView
    ) : NameDialogFragment.Binding(root, nameLayout, nameEdit) {
        companion object {
            fun inflate(inflater: LayoutInflater): Binding {
                val binding = CreateArchiveDialogBinding.inflate(inflater)
                val bindingRoot = binding.root
                val nameBinding = NameDialogNameIncludeBinding.bind(bindingRoot)
                return Binding(
                    bindingRoot, nameBinding.nameLayout, nameBinding.nameEdit, binding.typeGroup,
                    binding.passwordLayout, binding.passwordEdit, binding.levelEdit,
                    binding.levelLayout, binding.mdictHint
                )
            }
        }
    }

    interface Listener : FileNameDialogFragment.Listener {
        fun archive(
            files: FileItemSet, name: String, format: Int, filter: Int, password: String?, level: Int
        )
    }
}
