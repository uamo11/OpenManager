/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.channels.SeekableByteChannel
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import me.zhanghai.android.files.util.closeSafe
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.NonReadableChannelException
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future

abstract class AbstractFileByteChannel(
    private val isAppend: Boolean,
    private val shouldCancelRead: Boolean = true,
    private val joinCancelledRead: Boolean = false,
    /** How much is asked for at a time. */
    private val readSize: Int = BUFFER_SIZE,
    /**
     * How many reads may be waiting for their answer at once while the file is read in order:
     * with only one, the network is idle during each round trip.
     */
    private val maxPendingReads: Int = 1
) : ForceableChannel, SeekableByteChannel {
    private var position = 0L
    private val readBuffer = ReadBuffer()
    private val ioLock = Any()

    private var isOpen = true
    private val closeLock = Any()

    @Throws(IOException::class)
    final override fun read(destination: ByteBuffer): Int {
        ensureOpen()
        if (isAppend) {
            throw NonReadableChannelException()
        }
        val remaining = destination.remaining()
        if (remaining == 0) {
            return 0
        }
        return synchronized(ioLock) {
            readBuffer.read(destination).also {
                if (it != -1) {
                    position += it
                }
            }
        }
    }

    protected open fun onReadAsync(
        position: Long,
        size: Int,
        timeoutMillis: Long
    ): Future<ByteBuffer> =
        @OptIn(DelicateCoroutinesApi::class)
        GlobalScope.async(Dispatchers.IO) {
            withTimeout(timeoutMillis) {
                runInterruptible {
                    onRead(position, size)
                }
            }
        }
            .asFuture()

    @Throws(IOException::class)
    protected open fun onRead(position: Long, size: Int): ByteBuffer {
        throw NotImplementedError()
    }

    @Throws(IOException::class)
    final override fun write(source: ByteBuffer): Int {
        ensureOpen()
        val remaining = source.remaining()
        if (remaining == 0) {
            return 0
        }
        synchronized(ioLock) {
            if (isAppend) {
                onAppend(source)
                position = onSize()
            } else {
                onWrite(position, source)
                position += remaining - source.remaining()
            }
            return remaining
        }
    }

    @Throws(IOException::class)
    protected abstract fun onWrite(position: Long, source: ByteBuffer)

    @Throws(IOException::class)
    protected open fun onAppend(source: ByteBuffer) {
        val position = onSize()
        onWrite(position, source)
    }

    @Throws(IOException::class)
    final override fun position(): Long {
        ensureOpen()
        synchronized(ioLock) {
            if (isAppend) {
                position = onSize()
            }
            return position
        }
    }

    final override fun position(newPosition: Long): SeekableByteChannel {
        ensureOpen()
        if (isAppend) {
            // Ignored.
            return this
        }
        synchronized(ioLock) {
            readBuffer.reposition(position, newPosition)
            position = newPosition
        }
        return this
    }

    @Throws(IOException::class)
    final override fun size(): Long {
        ensureOpen()
        return onSize()
    }

    @Throws(IOException::class)
    final override fun truncate(size: Long): SeekableByteChannel {
        ensureOpen()
        require(size >= 0)
        synchronized(ioLock) {
            val currentSize = onSize()
            if (size >= currentSize) {
                return this
            }
            onTruncate(size)
            position = position.coerceAtMost(size)
        }
        return this
    }

    @Throws(IOException::class)
    protected abstract fun onTruncate(size: Long)

    @Throws(IOException::class)
    protected abstract fun onSize(): Long

    @Throws(IOException::class)
    final override fun force(metaData: Boolean) {
        ensureOpen()
        synchronized(ioLock) {
            onForce(metaData)
        }
    }

    @Throws(IOException::class)
    protected open fun onForce(metaData: Boolean) {}

    @Throws(ClosedChannelException::class)
    private fun ensureOpen() {
        synchronized(closeLock) {
            if (!isOpen) {
                throw ClosedChannelException()
            }
        }
    }

    final override fun isOpen(): Boolean = synchronized(closeLock) { isOpen }

    @Throws(IOException::class)
    final override fun close() {
        synchronized(closeLock) {
            if (!isOpen) {
                return
            }
            isOpen = false
            synchronized(ioLock) {
                readBuffer.closeSafe()
                onClose()
            }
        }
    }

    protected fun setClosed() {
        synchronized(closeLock) {
            isOpen = false
        }
    }

    @Throws(IOException::class)
    protected open fun onClose() {}

    private inner class ReadBuffer : Closeable {
        private val buffer = ByteBuffer.allocate(readSize).apply { limit(0) }
        private var bufferedPosition = 0L

        /** Each one starts where the one before it would end if it got all that it asked for. */
        private val pendingReads = ArrayDeque<Future<ByteBuffer>>()
        private val pendingReadsLock = Any()
        private var pendingReadCount = 1

        @Throws(IOException::class)
        fun read(destination: ByteBuffer): Int {
            if (!buffer.hasRemaining()) {
                readIntoBuffer()
                if (!buffer.hasRemaining()) {
                    return -1
                }
            }
            val length = destination.remaining().coerceAtMost(buffer.remaining())
            val bufferLimit = buffer.limit()
            buffer.limit(buffer.position() + length)
            destination.put(buffer)
            buffer.limit(bufferLimit)
            return length
        }

        @Throws(IOException::class)
        private fun readIntoBuffer() {
            val future = synchronized(pendingReadsLock) { pendingReads.removeFirstOrNull() }
                ?: readIntoBufferAsync(bufferedPosition)
            val newBuffer = try {
                future.get()
            } catch (e: CancellationException) {
                throw InterruptedIOException().apply { initCause(e) }
            } catch (e: InterruptedException) {
                throw InterruptedIOException().apply { initCause(e) }
            } catch (e: ExecutionException) {
                val exception = e.cause ?: e
                if (exception is IOException) {
                    throw exception
                } else {
                    throw IOException(exception)
                }
            }
            buffer.clear()
            buffer.put(newBuffer)
            buffer.flip()
            if (!buffer.hasRemaining()) {
                cancelPendingReads()
                return
            }
            bufferedPosition += buffer.remaining()
            if (buffer.remaining() < readSize) {
                // The next ones left a gap after this one, or are past the end.
                cancelPendingReads()
            }
            synchronized(pendingReadsLock) {
                while (pendingReads.size < pendingReadCount) {
                    pendingReads += readIntoBufferAsync(
                        bufferedPosition + pendingReads.size.toLong() * readSize
                    )
                }
            }
            pendingReadCount = (pendingReadCount * 2).coerceAtMost(maxPendingReads)
        }

        private fun readIntoBufferAsync(position: Long): Future<ByteBuffer> =
            onReadAsync(position, readSize, TIMEOUT_MILLIS)

        fun reposition(oldPosition: Long, newPosition: Long) {
            if (newPosition == oldPosition) {
                return
            }
            val newBufferPosition = buffer.position() + (newPosition - oldPosition)
            if (newBufferPosition in 0..buffer.limit()) {
                buffer.position(newBufferPosition.toInt())
            } else {
                cancelPendingReads()
                pendingReadCount = 1
                buffer.limit(0)
                bufferedPosition = newPosition
            }
        }

        override fun close() {
            cancelPendingReads()
        }

        private fun cancelPendingReads() {
            synchronized(pendingReadsLock) {
                if (shouldCancelRead) {
                    pendingReads.forEach { it.cancel(true) }
                    if (joinCancelledRead) {
                        for (pendingRead in pendingReads) {
                            try {
                                pendingRead.get()
                            } catch (e: Exception) {
                                // Ignored
                            }
                        }
                    }
                }
                pendingReads.clear()
            }
        }
    }

    companion object {
        const val BUFFER_SIZE = 1024 * 1024
        private const val TIMEOUT_MILLIS = 15_000L
    }
}
