/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.media.MediaDataSource
import java.io.IOException

/**
 * An `.om4` for [android.media.MediaMetadataRetriever], read from its encrypted chunks: a frame
 * for a new thumbnail is decoded without any decrypted byte reaching storage.
 */
class VaultMediaDataSource(private val ref: VaultFileRef) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position >= ref.size) return -1
        val n = ref.read(position, buffer, offset, size)
        if (n < 0) throw IOException("vault read error ${-n}")
        return if (n == 0) -1 else n
    }

    override fun getSize(): Long = ref.size

    override fun close() {}
}
