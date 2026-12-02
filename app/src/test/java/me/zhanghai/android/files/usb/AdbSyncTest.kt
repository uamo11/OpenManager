/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator

/** The other phone, scripted: what it sends back is queued in order (the host never blocks on it). */
private class ScriptedPipe : UsbPipe {
    val written = mutableListOf<ByteArray>()
    private val toRead = ArrayDeque<ByteArray>()

    fun queue(message: AdbProtocol.Message) {
        toRead += AdbProtocol.header(message)
        if (message.payload.isNotEmpty()) toRead += message.payload
    }

    override fun write(bytes: ByteArray) {
        written += bytes
    }

    override fun read(buffer: ByteArray, timeoutMs: Int): Int {
        val next = toRead.removeFirstOrNull() ?: throw IOException("nothing to read")
        System.arraycopy(next, 0, buffer, 0, next.size)
        return next.size
    }

    override fun close() {}
}

class AdbSyncTest {

    @Before
    fun jvmBase64() {
        AdbProtocol.base64 = { java.util.Base64.getEncoder().encodeToString(it) }
    }

    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()

    private fun connected(pipe: ScriptedPipe): AdbClient {
        pipe.queue(AdbProtocol.Message(AdbProtocol.CNXN, AdbProtocol.VERSION, 4096, "device::".toByteArray()))
        return AdbClient(pipe, keys, "OpenManager").apply { connect { } }
    }

    private fun le(vararg ints: Int): ByteArray =
        ByteBuffer.allocate(ints.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { ints.forEach { putInt(it) } }.array()

    private fun dent(mode: Int, size: Int, time: Int, name: String): ByteArray =
        "DENT".toByteArray() + le(mode, size, time, name.toByteArray().size) + name.toByteArray()

    /** The text of every sync request the host wrote (WRTE payloads), e.g. "LIST" + path. */
    private fun syncRequests(pipe: ScriptedPipe): List<String> {
        val result = mutableListOf<String>()
        var expectPayload = false
        for (bytes in pipe.written) {
            val header = AdbProtocol.parseHeader(bytes)
            if (header != null) {
                expectPayload = header[0] == AdbProtocol.WRTE && header[3] > 0
                continue
            }
            if (expectPayload) result += String(bytes, Charsets.ISO_8859_1)
            expectPayload = false
        }
        return result
    }

    @Test
    fun listsAFolderWhoseRecordsAreSplitAcrossPackets() {
        val pipe = ScriptedPipe()
        val client = connected(pipe)
        // sync: opened (remote id 7); OKAY for the LIST request; records split in two WRTEs.
        pipe.queue(AdbProtocol.Message(AdbProtocol.OKAY, 7, 1))
        pipe.queue(AdbProtocol.Message(AdbProtocol.OKAY, 7, 1))
        val records = dent(0x41ED, 4096, 1_700_000_000, ".") +
            dent(0x41F9, 3452, 1_700_000_001, "DCIM") +
            dent(0x81A4, 123_456, 1_700_000_002, "notes.txt") +
            dent(0xA1FF, 21, 1_700_000_003, "link") +
            "DONE".toByteArray() + le(0, 0, 0, 0)
        pipe.queue(AdbProtocol.Message(AdbProtocol.WRTE, 7, 1, records.copyOfRange(0, 30)))
        pipe.queue(AdbProtocol.Message(AdbProtocol.WRTE, 7, 1, records.copyOfRange(30, records.size)))
        val entries = client.list("/sdcard/")
        assertEquals(listOf("DCIM", "notes.txt", "link"), entries.map { it.name })
        assertTrue(entries[0].isDirectory)
        assertFalse(entries[1].isDirectory)
        assertEquals(123_456L, entries[1].size)
        assertTrue(entries[2].isLink)
        val requests = syncRequests(pipe)
        assertTrue(requests[0].startsWith("LIST"))
        assertTrue(requests[0].endsWith("/sdcard/"))
        assertTrue(requests.last().startsWith("QUIT"))
    }

    @Test
    fun pullsAFileInSeveralDataChunks() {
        val pipe = ScriptedPipe()
        val client = connected(pipe)
        val content = ByteArray(10_000) { (it % 251).toByte() }
        pipe.queue(AdbProtocol.Message(AdbProtocol.OKAY, 9, 1))
        pipe.queue(AdbProtocol.Message(AdbProtocol.OKAY, 9, 1))
        val reply = "DATA".toByteArray() + le(6000) + content.copyOfRange(0, 6000) +
            "DATA".toByteArray() + le(4000) + content.copyOfRange(6000, 10_000) +
            "DONE".toByteArray() + le(0)
        // Packets cut in the middle of a DATA header and of the data itself.
        pipe.queue(AdbProtocol.Message(AdbProtocol.WRTE, 9, 1, reply.copyOfRange(0, 4096)))
        pipe.queue(AdbProtocol.Message(AdbProtocol.WRTE, 9, 1, reply.copyOfRange(4096, 6006)))
        pipe.queue(AdbProtocol.Message(AdbProtocol.WRTE, 9, 1, reply.copyOfRange(6006, reply.size)))
        val out = ByteArrayOutputStream()
        val progress = mutableListOf<Long>()
        assertEquals(10_000L, client.pull("/sdcard/a.bin", out) { progress += it })
        assertArrayEquals(content, out.toByteArray())
        assertEquals(listOf(6000L, 10_000L), progress)
        assertTrue(syncRequests(pipe)[0].startsWith("RECV"))
    }

    @Test
    fun pullReportsTheOtherPhonesError() {
        val pipe = ScriptedPipe()
        val client = connected(pipe)
        pipe.queue(AdbProtocol.Message(AdbProtocol.OKAY, 4, 1))
        pipe.queue(AdbProtocol.Message(AdbProtocol.OKAY, 4, 1))
        val msg = "No such file or directory".toByteArray()
        pipe.queue(AdbProtocol.Message(AdbProtocol.WRTE, 4, 1, "FAIL".toByteArray() + le(msg.size) + msg))
        val error = runCatching { client.pull("/nope", ByteArrayOutputStream()) }.exceptionOrNull()
        assertEquals("No such file or directory", error?.message)
    }

    @Test
    fun screenshotBytesComeBackUntouched() {
        val pipe = ScriptedPipe()
        val client = connected(pipe)
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A, 0, 0x0A)
        pipe.queue(AdbProtocol.Message(AdbProtocol.OKAY, 5, 1))
        pipe.queue(AdbProtocol.Message(AdbProtocol.WRTE, 5, 1, png.copyOfRange(0, 6)))
        pipe.queue(AdbProtocol.Message(AdbProtocol.WRTE, 5, 1, png.copyOfRange(6, png.size)))
        pipe.queue(AdbProtocol.Message(AdbProtocol.CLSE, 5, 1))
        val out = ByteArrayOutputStream()
        client.execTo(AdbRemote.SCREENCAP, out)
        assertArrayEquals(png, out.toByteArray())
    }

    @Test
    fun remoteCommandsAndParsers() {
        assertEquals("/sdcard/DCIM", AdbRemote.child("/sdcard/", "DCIM"))
        assertEquals("/sdcard/", AdbRemote.child("/sdcard/DCIM/", ".."))
        assertEquals("/", AdbRemote.child("/sdcard/", ".."))
        assertEquals("/", AdbRemote.child("/", ".."))
        assertEquals(
            listOf("com.a", "com.b"),
            AdbRemote.parsePackages("package:com.b\r\npackage:com.a\nWARNING: x\npackage:com.a\n")
        )
        assertEquals(
            listOf("/data/app/x/base.apk", "/data/app/x/split_config.arm64_v8a.apk"),
            AdbRemote.parseApkPaths("package:/data/app/x/base.apk\npackage:/data/app/x/split_config.arm64_v8a.apk\n")
        )
        assertEquals("pm uninstall 'com.a;reboot'", AdbRemote.uninstall("com.a;reboot"))
        assertEquals("rm -rf '/sdcard/a b'", AdbRemote.delete("/sdcard/a b/"))
        assertEquals("Success", AdbRemote.installResult("Performing Streamed Install\nSuccess\n"))
        assertEquals(
            "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]",
            AdbRemote.installResult("Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]\n")
        )
        val sorted = AdbRemote.sorted(
            listOf(
                AdbClient.RemoteEntry("b.txt", 0x81A4, 1, 0),
                AdbClient.RemoteEntry("Music", 0x41F9, 0, 0),
                AdbClient.RemoteEntry("a.txt", 0x81A4, 1, 0)
            )
        )
        assertEquals(listOf("Music", "a.txt", "b.txt"), sorted.map { it.name })
        assertEquals("1.5 MB", AdbRemote.formatSize(1_572_864))
    }
}
