package me.zhanghai.android.files.provider.ftp.client

import me.zhanghai.android.files.filejob.FileJob
import org.apache.commons.net.ftp.FTPClient
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import kotlin.concurrent.thread

class FTPClientTimeoutsTest {
    private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    private val sockets = Collections.synchronizedList(mutableListOf<Socket>())
    private val timeouts = FtpTimeouts(
        connectMillis = 2_000, replyMillis = 300, dataMillis = 300, probeMillis = 200
    )

    @After
    fun tearDown() {
        server.close()
        synchronized(sockets) { sockets.forEach { it.close() } }
    }

    /** Greets if asked to, and then only answers the commands in [replies]. */
    private fun serve(greeting: Boolean, replies: Map<String, String>) {
        thread(isDaemon = true) {
            try {
                while (true) {
                    val socket = server.accept().also { sockets += it }
                    thread(isDaemon = true) {
                        try {
                            val output = socket.getOutputStream()
                            if (greeting) output.write("220 ready\r\n".toByteArray())
                            socket.getInputStream().bufferedReader().forEachLine { line ->
                                replies[line.substringBefore(' ')]?.let {
                                    output.write("$it\r\n".toByteArray())
                                }
                            }
                        } catch (e: IOException) {
                            // The test is over.
                        }
                    }
                }
            } catch (e: IOException) {
                // The test is over.
            }
        }
    }

    private fun connect(): FTPClient =
        FTPClient().apply {
            setTimeouts(timeouts)
            connect(server.inetAddress, server.localPort)
        }

    @Test(timeout = 20_000)
    fun aServerThatStopsAnsweringIsAFailureAndNotACancellation() {
        serve(true, emptyMap())
        val client = connect()
        try {
            client.makeDirectory("a")
            fail("The server never answered")
        } catch (e: IOException) {
            val thrown = client.onOperationFailed(e)
            assertFalse(FileJob.isCancellation(thrown))
        }
        assertFalse("A late reply would be taken for the next one", client.isConnected)
    }

    @Test(timeout = 20_000)
    fun aServerThatNeverGreetsDoesNotHang() {
        serve(false, emptyMap())
        try {
            connect()
            fail("The server never greeted")
        } catch (e: IOException) {
            // Expected.
        }
    }

    @Test(timeout = 20_000)
    fun aKeptConnectionIsProbed() {
        serve(true, mapOf("NOOP" to "200 ok"))
        val client = connect()
        assertTrue(client.isStillAlive(timeouts))
        assertTrue("Back to the long wait", client.soTimeout == timeouts.replyMillis)
        client.disconnectQuietly()
    }

    @Test(timeout = 20_000)
    fun aSilentKeptConnectionIsNotAlive() {
        serve(true, emptyMap())
        val client = connect()
        assertFalse(client.isStillAlive(timeouts))
        client.disconnectQuietly()
    }

    @Test(timeout = 20_000)
    fun aRefusalKeepsTheConnection() {
        serve(true, mapOf("MKD" to "550 no", "NOOP" to "200 ok"))
        val client = connect()
        assertFalse(client.makeDirectory("a"))
        val refusal = client.createNegativeReplyCodeException()
        assertSame(refusal, client.onOperationFailed(refusal))
        assertTrue(client.isStillAlive(timeouts))
        client.disconnectQuietly()
    }
}
