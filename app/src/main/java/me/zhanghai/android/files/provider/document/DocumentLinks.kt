/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.document

import java8.nio.file.Path
import me.zhanghai.android.files.compat.DocumentsContractCompat

/**
 * The links among the documents of other apps. Android has no way to say that a document is a link:
 * one to a folder looks like a folder, and to delete it with all that is inside deleted the files
 * of the folder it points to (#97).
 */
internal object DocumentLinks {
    /** Of the provider that MT Manager adds to an app: "mode|uid|gid", and "|target" for a link. */
    const val COLUMN_EXTRAS = "mt_extras"

    private const val S_IFMT = 0xF000
    private const val S_IFLNK = 0xA000

    /** Where the link points to, or null if it is not one. */
    fun targetOf(extras: String?): String? {
        val parts = extras?.split('|', limit = 4) ?: return null
        val mode = parts[0].trim().toIntOrNull() ?: return null
        return if (mode and S_IFMT == S_IFLNK) parts.getOrElse(3) { "" } else null
    }
}

/**
 * Whether what looks like a folder there may be a link without saying so, as in Termux. The storage
 * of the phone has none.
 */
val Path.mayHideLinks: Boolean
    get() = this is DocumentPath && treeUri.authority != DocumentsContractCompat.EXTERNAL_STORAGE_PROVIDER_AUTHORITY
