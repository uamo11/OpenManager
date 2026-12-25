/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.os.Parcel
import android.os.Parcelable
import java8.nio.file.Path
import me.zhanghai.android.files.compat.writeParcelableListCompat
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.util.LinkedMapSet
import me.zhanghai.android.files.util.readParcelableListCompat
import java.util.UUID

class FileItemSet() : LinkedMapSet<Path, FileItem>(FileItem::path), Parcelable {
    override fun writeToParcel(parcel: Parcel, flags: Int) {
        val key = if (size > PARCEL_SIZE_MAX) LargeSelections.keep(this) else null
        parcel.writeString(key)
        if (key == null) {
            parcel.writeParcelableListCompat(toList(), flags)
        }
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<FileItemSet> {
        /**
         * Android refuses a saved state over 1 MB and closes the app: with thousands of files
         * selected, leaving the app while a dialog asked about them was enough. A larger set stays
         * in memory and only its key is saved. If the process died meanwhile the set comes back
         * empty, and the dialogs close without touching anything.
         */
        internal const val PARCEL_SIZE_MAX = 200

        override fun createFromParcel(parcel: Parcel): FileItemSet {
            val key = parcel.readString()
            return if (key != null) {
                LargeSelections.get(key) ?: FileItemSet()
            } else {
                FileItemSet().apply { addAll(parcel.readParcelableListCompat()) }
            }
        }

        override fun newArray(size: Int): Array<FileItemSet?> = arrayOfNulls(size)
    }
}

/** The last large selections given to a dialog, by a random key that no other process can repeat. */
internal object LargeSelections {
    private const val COUNT_MAX = 2

    private val selections = linkedMapOf<String, FileItemSet>()

    @Synchronized
    fun keep(files: FileItemSet): String {
        // The state is saved every time the app leaves the screen: the same set keeps its key.
        val key = selections.entries.find { it.value === files }?.key ?: UUID.randomUUID().toString()
        selections.remove(key)
        selections[key] = files
        while (selections.size > COUNT_MAX) {
            selections.remove(selections.keys.first())
        }
        return key
    }

    @Synchronized
    fun get(key: String): FileItemSet? = selections[key]
}

fun fileItemSetOf(vararg files: FileItem) = FileItemSet().apply { addAll(files) }
fun fileItemSetOf(files: Iterable<FileItem>) = FileItemSet().apply { addAll(files) }
fun Iterable<FileItem>.toFileItemSet(): FileItemSet = FileItemSet().apply { addAll(this@toFileItemSet) }
