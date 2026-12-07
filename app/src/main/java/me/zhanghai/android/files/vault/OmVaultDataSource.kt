/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.File
import java.io.IOException

/**
 * Plays an `.om4` straight from its encrypted chunks (readDecryptedRange): a seek only decrypts
 * the 64 KB chunk it lands in, and no decrypted byte reaches storage.
 */
@OptIn(UnstableApi::class)
class OmVaultDataSource(private val file: File) : BaseDataSource(false) {
    private var vaultFile: VaultFileRef? = null
    private var uri: Uri? = null
    private var position = 0L
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val f = try {
            VaultSession.open(file)
        } catch (e: VaultException) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        }
        vaultFile = f
        if (dataSpec.position > f.size) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        position = dataSpec.position
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            dataSpec.length.coerceAtMost(f.size - position)
        } else {
            f.size - position
        }
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val f = vaultFile ?: throw IOException("vault file closed")
        val want = length.toLong().coerceAtMost(remaining).toInt()
        val n = f.read(position, buffer, offset, want)
        if (n < 0) {
            throw DataSourceException("vault read error ${-n}", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        }
        if (n == 0) return C.RESULT_END_OF_INPUT
        position += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        vaultFile?.close()
        vaultFile = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    class Factory(private val file: File) : DataSource.Factory {
        override fun createDataSource(): DataSource = OmVaultDataSource(file)
    }
}
