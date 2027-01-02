/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.document

import android.net.Uri
import android.os.Parcelable
import java.time.Instant
import java8.nio.file.attribute.FileTime
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.provider.common.AbstractContentProviderFileAttributes
import me.zhanghai.android.files.provider.common.FileTimeParceler

@Parcelize
internal class DocumentFileAttributes(
    override val lastModifiedTime: @WriteWith<FileTimeParceler> FileTime,
    override val mimeType: String?,
    override val size: Long,
    override val fileKey: Parcelable,
    private val flags: Int,
    /** Where it points to, if it is a link to a folder and was not followed. */
    val linkTarget: String? = null
) : AbstractContentProviderFileAttributes() {
    fun flags(): Int = flags

    override fun isSymbolicLink(): Boolean = linkTarget != null

    override fun isDirectory(): Boolean = !isSymbolicLink && super.isDirectory()

    override fun isRegularFile(): Boolean = !isSymbolicLink && !isDirectory

    /** Of what the link points to. */
    fun followed(): DocumentFileAttributes =
        if (isSymbolicLink) DocumentFileAttributes(lastModifiedTime, mimeType, size, fileKey, flags) else this

    companion object {
        fun from(
            lastModifiedTimeMillis: Long,
            mimeType: String?,
            size: Long,
            flags: Int,
            uri: Uri,
            linkTarget: String? = null
        ): DocumentFileAttributes {
            val lastModifiedTime = FileTime.from(Instant.ofEpochMilli(lastModifiedTimeMillis))
            val fileKey = uri
            return DocumentFileAttributes(lastModifiedTime, mimeType, size, fileKey, flags, linkTarget)
        }
    }
}
