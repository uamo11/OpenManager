package me.zhanghai.android.files.viewer.video

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import at.bitfire.dav4jvm.exception.DavException
import at.bitfire.dav4jvm.exception.HttpException
import java8.nio.channels.SeekableByteChannel
import java8.nio.file.Path
import java8.nio.file.StandardOpenOption
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.provider.common.newByteChannel
import me.zhanghai.android.files.provider.webdav.WebDavPath
import me.zhanghai.android.files.provider.webdav.client.Client
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer

/**
 * Plays [path] from where it is (WebDAV, SMB, FTP, SFTP, a folder that needs root...): only what is
 * watched is read, from any position, instead of copying the whole video before it starts.
 *
 * WebDAV is one request that goes on for as long as the video is read in order. The others read
 * through their channel, which stays open between seeks: opening it means connecting again.
 */
@OptIn(UnstableApi::class)
class RemoteVideoSource(private val path: Path) : DataSource.Factory, Closeable {
    val uri: Uri = Uri.Builder().scheme("omremote").authority("video")
        .appendPath(path.fileName?.toString() ?: "video").build()

    private val lock = Any()
    private var channel: SeekableByteChannel? = null
    private var channelSize = 0L
    private var isClosed = false

    /** Size of the file on WebDAV, once an answer has said it. */
    @Volatile
    private var totalSize = -1L

    /** The server only sends whole files: seeking needs the copy. */
    class RangeNotSupportedException :
        DataSourceException("The server does not send parts of a file", PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)

    override fun createDataSource(): DataSource =
        if (path is WebDavPath) WebDavDataSource(path) else ChannelDataSource()

    private fun openChannel(): Pair<SeekableByteChannel, Long> {
        synchronized(lock) {
            if (isClosed) throw IOException("Closed")
            channel?.let { return it to channelSize }
        }
        val opened = path.newByteChannel(StandardOpenOption.READ)
        val size = try {
            opened.size()
        } catch (e: IOException) {
            runCatching { opened.close() }
            throw e
        }
        synchronized(lock) {
            if (!isClosed) {
                channel = opened
                channelSize = size
                return opened to size
            }
        }
        runCatching { opened.close() }
        throw IOException("Closed")
    }

    /** After an error the connection may be gone: the next try opens another one. */
    private fun dropChannel() {
        val dropped = synchronized(lock) { channel.also { channel = null } }
        runCatching { dropped?.close() }
    }

    /** Says goodbye to the server, so not on the main thread. */
    override fun close() {
        synchronized(lock) { isClosed = true }
        Thread({ dropChannel() }, "OMRemoteVideoClose").start()
    }

    private inner class ChannelDataSource : BaseDataSource(true) {
        private var current: SeekableByteChannel? = null
        private var remaining = 0L
        private var isStarted = false

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            val (channel, size) = failing { openChannel() }
            if (dataSpec.position > size) {
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            failing { channel.position(dataSpec.position) }
            current = channel
            remaining = size - dataSpec.position
            if (dataSpec.length != C.LENGTH_UNSET.toLong()) remaining = minOf(remaining, dataSpec.length)
            if (BuildConfig.DEBUG) Log.i(TAG, "Open position=${dataSpec.position} size=$size")
            isStarted = true
            transferStarted(dataSpec)
            return remaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining == 0L) return C.RESULT_END_OF_INPUT
            val wanted = minOf(remaining, length.toLong()).toInt()
            val read = failing { current!!.read(ByteBuffer.wrap(buffer, offset, wanted)) }
            if (read <= 0) return C.RESULT_END_OF_INPUT
            remaining -= read
            bytesTransferred(read)
            return read
        }

        private inline fun <T> failing(action: () -> T): T =
            try {
                action()
            } catch (e: IOException) {
                // Interrupted by a seek is not a failure.
                if (e !is InterruptedIOException || e is SocketTimeoutException) dropChannel()
                throw e
            }

        override fun getUri(): Uri? = if (isStarted) this@RemoteVideoSource.uri else null

        override fun close() {
            current = null
            if (isStarted) {
                isStarted = false
                transferEnded()
            }
        }
    }

    private inner class WebDavDataSource(private val davPath: WebDavPath) : BaseDataSource(true) {
        private var stream: InputStream? = null
        private var remaining = C.LENGTH_UNSET.toLong()
        private var isStarted = false

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            val position = dataSpec.position
            if (position == totalSize) {
                // Exactly at the end: some containers ask for it, and servers answer with an error.
                remaining = 0
                isStarted = true
                transferStarted(dataSpec)
                return 0
            }
            val response = try {
                Client.getFrom(davPath, position)
            } catch (e: DavException) {
                if (e is HttpException && e.code == 416) {
                    throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
                }
                throw e.cause as? IOException ?: IOException(e)
            }
            val body = response.body
            if (body == null || (response.code != 206 && position > 0)) {
                response.close()
                throw RangeNotSupportedException()
            }
            remaining = body.contentLength()
            if (remaining >= 0) totalSize = position + remaining
            if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                remaining = if (remaining < 0) dataSpec.length else minOf(remaining, dataSpec.length)
            }
            if (BuildConfig.DEBUG) Log.i(TAG, "Open position=$position code=${response.code} length=$remaining")
            stream = body.byteStream()
            isStarted = true
            transferStarted(dataSpec)
            return if (remaining < 0) C.LENGTH_UNSET.toLong() else remaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining == 0L) return C.RESULT_END_OF_INPUT
            val wanted = if (remaining < 0) length else minOf(remaining, length.toLong()).toInt()
            val read = stream!!.read(buffer, offset, wanted)
            if (read == -1) {
                if (remaining > 0) throw IOException("The connection ended $remaining bytes early")
                return C.RESULT_END_OF_INPUT
            }
            if (remaining > 0) remaining -= read
            bytesTransferred(read)
            return read
        }

        override fun getUri(): Uri? = if (isStarted) this@RemoteVideoSource.uri else null

        override fun close() {
            try {
                stream?.close()
            } finally {
                stream = null
                if (isStarted) {
                    isStarted = false
                    transferEnded()
                }
            }
        }
    }

    companion object {
        private const val TAG = "OMRemoteVideo"
    }
}
