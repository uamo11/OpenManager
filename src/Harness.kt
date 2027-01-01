package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.protocol.commons.socket.ProxySocketFactory
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.auth.NtlmAuthenticator
import com.hierynomus.smbj.auth.OmNtlmAuthenticator
import com.hierynomus.smbj.security.OmSecurityProvider
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import com.hierynomus.smbj.share.FileAccessor
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.EnumSet
import java.util.Random
import kotlin.system.exitProcess

class NoDelay : ProxySocketFactory() {
    override fun createSocket(address: String, port: Int): Socket = super.createSocket(address, port).apply { tcpNoDelay = true }
}

fun config(fixed: Boolean, signed: Boolean) = SmbConfig.builder().apply {
    if (fixed) {
        withAuthenticators(OmNtlmAuthenticator.Factory()); withSecurityProvider(OmSecurityProvider()); withSocketFactory(NoDelay())
    } else {
        withAuthenticators(NtlmAuthenticator.Factory()); withSecurityProvider(BCSecurityProvider())
    }
    withSigningRequired(signed)
}.build()

fun <T> share(host: String, port: Int, user: String, password: String, name: String, fixed: Boolean, signed: Boolean, block: (DiskShare, Int) -> T): T =
    SMBClient(config(fixed, signed)).use { client ->
        val connection = client.connect(host, port)
        val session = connection.authenticate(AuthenticationContext(user, password.toCharArray(), null))
        println("   ${connection.negotiatedProtocol.dialect} maxRead=${connection.negotiatedProtocol.maxReadSize} signing=${session.isSigningRequired}")
        block(session.connectShare(name) as DiskShare, connection.negotiatedProtocol.maxReadSize)
    }

fun open(share: DiskShare, name: String, write: Boolean): File = share.openFile(
    name, EnumSet.of(if (write) AccessMask.GENERIC_WRITE else AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
    if (write) SMB2CreateDisposition.FILE_OVERWRITE_IF else SMB2CreateDisposition.FILE_OPEN, null)

fun sha(b: ByteArray, n: Int = b.size) = MessageDigest.getInstance("SHA-256").apply { update(b, 0, n) }.digest().joinToString("") { "%02x".format(it) }.take(12)

fun mbps(bytes: Int, t0: Long) = "%.0f MB/s".format(bytes / 1e6 / ((System.nanoTime() - t0) / 1e9))

fun main(args: Array<String>) {
    val (host, port, user, password, name) = args
    var failed = false
    fun check(what: String, required: Boolean, block: () -> Unit) {
        try { block(); println("OK   $what") } catch (e: Throwable) {
            println("${if (required) "FAIL" else "fail"} $what: $e"); if (required) { failed = true; e.printStackTrace(System.out) }
        }
    }
    val p = port.toInt()
    check("stock sign-in", false) { share(host, p, user, password, name, false, false) { s, _ -> s.list("").size } }
    check("fixed sign-in", true) { share(host, p, user, password, name, true, false) { s, _ -> s.list("").size } }
    check("fixed sign-in, upper case user", true) { share(host, p, user.uppercase(), password, name, true, false) { s, _ -> s.list("").size } }
    check("wrong password is refused", true) {
        val refused = try { share(host, p, user, password + "x", name, true, false) { _, _ -> }; false } catch (e: com.hierynomus.mssmb2.SMBApiException) { println("   $e"); e.status == com.hierynomus.mserref.NtStatus.STATUS_LOGON_FAILURE }
        check(refused)
    }
    val data = ByteArray(args.getOrElse(5) { "96" }.toInt() * 1_000_000 + 12345).also { Random(1).nextBytes(it) }
    val chunk = 256 * 1024
    for (signed in listOf(false, true)) {
        val label = if (signed) "signed" else "plain"
        check("old transfer $label", false) {
            share(host, p, user, password, name, false, signed) { s, _ ->
                var t = System.nanoTime()
                open(s, "old-$label.bin", true).use { f -> var o = 0; while (o < data.size) { val n = minOf(chunk, data.size - o); f.write(data, o.toLong(), o, n); o += n } }
                println("   old $label upload ${mbps(data.size, t)}")
                t = System.nanoTime()
                open(s, "old-$label.bin", false).use { f ->
                    var o = 0L; var next = FileAccessor.readAsync(f, 0, 1 shl 20)
                    while (o < data.size) { val r = next.get().data; o += r.size; next = FileAccessor.readAsync(f, o, 1 shl 20) }
                    next.get()
                }
                println("   old $label download ${mbps(data.size, t)}")
                s.rm("old-$label.bin")
            }
        }
        check("new transfer $label", true) {
            share(host, p, user, password, name, true, signed) { s, maxRead ->
                var t = System.nanoTime()
                val buffer = ByteArray(chunk)
                FileByteChannel(open(s, "new-$label.bin", true), false, maxRead).use { c ->
                    var o = 0
                    while (o < data.size) { val n = minOf(chunk, data.size - o); System.arraycopy(data, o, buffer, 0, n); c.write(ByteBuffer.wrap(buffer, 0, n)); o += n }
                    buffer.fill(0)
                }
                println("   new $label upload ${mbps(data.size, t)}")
                t = System.nanoTime()
                val back = ByteBuffer.allocate(data.size + 100)
                FileByteChannel(open(s, "new-$label.bin", false), false, maxRead).use { c ->
                    while (true) { back.limit(minOf(back.position() + chunk, back.capacity())); if (c.read(back) == -1) break }
                    println("   new $label download ${mbps(data.size, t)}")
                    check(back.position() == data.size) { "size ${back.position()}" }
                    check(sha(back.array(), data.size) == sha(data)) { "other bytes" }
                    val random = Random(7)
                    repeat(60) {
                        val at = if (it % 9 == 0) data.size - 5 else random.nextInt(data.size)
                        val b = ByteBuffer.allocate(random.nextInt(3_000_000) + 1); c.position(at.toLong())
                        while (b.hasRemaining() && c.read(b) != -1) Unit
                        check(b.position() == minOf(b.capacity(), data.size - at)) { "seek size" }
                        check(b.array().copyOf(b.position()).contentEquals(data.copyOfRange(at, at + b.position()))) { "seek $at" }
                    }
                }
                s.rm("new-$label.bin")
            }
        }
    }
    exitProcess(if (failed) 1 else 0)
}
