package me.zhanghai.android.files.provider.ftp.client

import org.apache.commons.net.ftp.FTPClient
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Duration

/**
 * How long to wait for a silent FTP server. commons-net waits forever for replies and data unless
 * told otherwise, so a server that vanished (Wi-Fi changed, router asleep) left the folder loading
 * and the copy stuck until the app was closed.
 */
internal class FtpTimeouts(
    val connectMillis: Int = 30_000,
    /** Long: some servers only answer an upload once the whole file is on their disk. */
    val replyMillis: Int = 120_000,
    val dataMillis: Int = 60_000,
    /** Short: it only asks whether a connection kept from before is still there. */
    val probeMillis: Int = 10_000
)

/** Has to be called before connect(). */
internal fun FTPClient.setTimeouts(timeouts: FtpTimeouts) {
    connectTimeout = timeouts.connectMillis
    defaultTimeout = timeouts.replyMillis
    setDataTimeout(Duration.ofMillis(timeouts.dataMillis.toLong()))
}

/** Whether a connection kept from before still answers. */
internal fun FTPClient.isStillAlive(timeouts: FtpTimeouts): Boolean =
    try {
        soTimeout = timeouts.probeMillis
        sendNoOp().also { soTimeout = timeouts.replyMillis }
    } catch (e: IOException) {
        e.printStackTrace()
        false
    }

/** Closes the connection without telling the server, which may not be answering. */
internal fun FTPClient.disconnectQuietly() {
    try {
        disconnect()
    } catch (e: IOException) {
        e.printStackTrace()
    }
}

/**
 * To be called with whatever an operation threw. Unless the server itself refused the operation,
 * the connection is closed: a reply that arrives late would be taken for the reply to the next
 * command, and every operation after it would get the wrong answer.
 *
 * @return the exception to throw. A timeout becomes an ordinary failure, because
 * [SocketTimeoutException] is an InterruptedIOException, which means "cancelled" in this app.
 */
internal fun FTPClient.onOperationFailed(e: IOException): IOException {
    if (e is NegativeReplyCodeException) {
        return e
    }
    disconnectQuietly()
    return if (e is SocketTimeoutException) IOException(e.message ?: "Timeout", e) else e
}
