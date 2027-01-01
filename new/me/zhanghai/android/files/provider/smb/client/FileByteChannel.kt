/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.fileinformation.FileStandardInformation
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.io.ByteChunkProvider
import com.hierynomus.smbj.share.File
import com.hierynomus.smbj.share.FileAccessor
import me.zhanghai.android.files.provider.common.AbstractFileByteChannel
import me.zhanghai.android.files.provider.common.EMPTY
import me.zhanghai.android.files.provider.common.map
import me.zhanghai.android.files.util.closeSafe
import me.zhanghai.android.files.util.findCauseByClass
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousCloseException
import java.nio.channels.ClosedByInterruptException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class FileByteChannel(
    private val file: File,
    isAppend: Boolean,
    maxReadSize: Int
// Cancelling reads leads to TransportException: Received response with unknown sequence number
) : AbstractFileByteChannel(
    isAppend, shouldCancelRead = false, readSize = maxReadSize.coerceIn(1, BUFFER_SIZE),
    // Many servers only take blocks of 64 KB: a fixed number of them left the network idle (#45).
    maxPendingReads = (MAX_PENDING_READ_BYTES / maxReadSize.coerceIn(1, BUFFER_SIZE)).coerceAtMost(64)
) {
    /** The writes that the server hasn't confirmed yet, with their sizes. */
    private val pendingWrites = ArrayDeque<Pair<Future<Int>, Int>>()
    private var pendingWriteBytes = 0

    @Throws(IOException::class)
    override fun onReadAsync(position: Long, size: Int, timeoutMillis: Long): Future<ByteBuffer> =
        try {
            FileAccessor.readAsync(file, position, size)
        } catch (e: SMBRuntimeException) {
            throw e.toIOException()
        }
            .map(
                { response ->
                    when (response.header.statusCode) {
                        NtStatus.STATUS_END_OF_FILE.value -> {
                            return@map ByteBuffer::class.EMPTY
                        }
                        NtStatus.STATUS_SUCCESS.value -> {}
                        else -> throw SMBApiException(response.header, "Read failed for $this")
                            .toIOException()
                    }
                    val data = response.data
                    if (data.isEmpty()) {
                        return@map ByteBuffer::class.EMPTY
                    }
                    val length = data.size.coerceAtMost(size)
                    ByteBuffer.wrap(data, 0, length)
                }, { e ->
                    ExecutionException(SMBRuntimeException(e).toIOException())
                }
            )

    /**
     * Doesn't wait for the server's answer, only for there not to be too many of them missing: one
     * round trip for each block made uploads a fraction of what the network can do (#45). An error
     * comes out of a later call, at the latest [close].
     */
    @Throws(IOException::class)
    override fun onWrite(position: Long, source: ByteBuffer) {
        val size = source.remaining()
        while (pendingWrites.isNotEmpty() && pendingWriteBytes + size > MAX_PENDING_WRITE_BYTES) {
            awaitFirstWrite()
        }
        val future = try {
            // The bytes have been sent when this returns, so the caller can reuse its buffer.
            file.writeAsync(ByteBufferChunkProvider(source, position))
        } catch (e: SMBRuntimeException) {
            throw e.toIOException()
        }
        pendingWrites += future to size
        pendingWriteBytes += size
    }

    @Throws(IOException::class)
    private fun awaitFirstWrite() {
        val (future, size) = pendingWrites.removeFirst()
        pendingWriteBytes -= size
        try {
            future.get(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw SMBRuntimeException(e.cause ?: e).toIOException()
        } catch (e: TimeoutException) {
            throw IOException(e)
        } catch (e: InterruptedException) {
            throw SMBRuntimeException(e).toIOException()
        }
    }

    @Throws(IOException::class)
    private fun awaitWrites() {
        while (pendingWrites.isNotEmpty()) {
            awaitFirstWrite()
        }
    }

    @Throws(IOException::class)
    override fun onTruncate(size: Long) {
        awaitWrites()
        try {
            file.setLength(size)
        } catch (e: SMBRuntimeException) {
            throw e.toIOException()
        }
    }

    @Throws(IOException::class)
    override fun onSize(): Long {
        awaitWrites()
        return try {
            file.getFileInformation(FileStandardInformation::class.java).endOfFile
        } catch (e: SMBRuntimeException) {
            throw e.toIOException()
        }
    }

    @Throws(IOException::class)
    override fun onForce(metaData: Boolean) {
        awaitWrites()
        try {
            file.flush()
        } catch (e: SMBRuntimeException) {
            throw e.toIOException()
        }
    }

    private fun SMBRuntimeException.toIOException(): IOException =
        when {
            findCauseByClass<SMBApiException>()
                .let { it != null && it.status == NtStatus.STATUS_FILE_CLOSED } -> {
                setClosed()
                AsynchronousCloseException().apply { initCause(this@toIOException) }
            }
            findCauseByClass<InterruptedException>() != null -> {
                closeSafe()
                ClosedByInterruptException().apply { initCause(this@toIOException) }
            }
            else -> IOException(this)
        }

    @Throws(IOException::class)
    override fun onClose() {
        try {
            awaitWrites()
        } finally {
            closeFile()
        }
    }

    @Throws(IOException::class)
    private fun closeFile() {
        try {
            file.close()
        } catch (e: SMBRuntimeException) {
            throw when {
                e.findCauseByClass<InterruptedException>() != null ->
                    InterruptedIOException().apply { initCause(e) }
                else -> IOException(e)
            }
        }
    }

    private class ByteBufferChunkProvider(
        private val buffer: ByteBuffer,
        offset: Long
    ) : ByteChunkProvider() {
        init {
            this.offset = offset
        }

        override fun isAvailable(): Boolean = buffer.hasRemaining()

        override fun bytesLeft(): Int = buffer.remaining()

        override fun prepareWrite(maxBytesToPrepare: Int) {}

        override fun getChunk(chunk: ByteArray): Int {
            val length = chunk.size.coerceAtMost(buffer.remaining())
            buffer.get(chunk, 0, length)
            return length
        }
    }

    companion object {
        private const val MAX_PENDING_READ_BYTES = 4 * 1024 * 1024
        private const val MAX_PENDING_WRITE_BYTES = 4 * 1024 * 1024
        private const val WRITE_TIMEOUT_SECONDS = 60L
    }
}
