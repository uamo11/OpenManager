/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.cloud

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.okHttpClient
import me.zhanghai.android.files.linux.OmLinux
import me.zhanghai.android.files.linux.OmToolInstallService
import me.zhanghai.android.files.provider.webdav.client.Authority
import me.zhanghai.android.files.provider.webdav.client.PasswordAuthentication
import me.zhanghai.android.files.provider.webdav.client.Protocol
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.Storages
import me.zhanghai.android.files.storage.WebDavServer
import me.zhanghai.android.files.util.escapeShellArg
import me.zhanghai.android.files.util.valueCompat
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/** An account of the Cloud Drives plugin: [type] is the one rclone gives it, such as `dropbox`. */
data class OmCloudAccount(val name: String, val type: String)

/** rclone could not serve an account: [message] is its own explanation. */
class OmCloudException(override val message: String, cause: Throwable) : IOException(message, cause)

/**
 * The accounts of the Cloud Drives plugin as folders of the app. rclone, in Alpine, serves each as a
 * WebDAV server that only this phone reaches and only with a password made here. The app starts it
 * when something opens a file of that account, from the side bar, a bookmark or a copy, and ends it
 * when it has not been used for a while.
 */
object OmCloud {
    private const val HOST = "127.0.0.1"
    private const val USER = "cloud"
    private const val PREFERENCES = "om_cloud"
    private const val KEY_PASSWORD = "password"
    private const val PORT_PREFIX = "port/"
    private const val ID_PREFIX = "id/"
    private const val IDLE_MILLIS = 10 * 60_000L
    private const val START_MILLIS = 60_000L
    private const val END_MILLIS = 10_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class Server {
        lateinit var process: Deferred<String>
        @Volatile
        var isReady = false
        @Volatile
        var lastUse = SystemClock.elapsedRealtime()
        @Volatile
        var lastError = ""
    }

    /** By port. */
    private val servers = ConcurrentHashMap<Int, Server>()
    private val ending = ConcurrentHashMap<Int, Job>()
    private val locks = ConcurrentHashMap<Int, Any>()

    private val preferences: SharedPreferences
        get() = application.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    // region Accounts

    suspend fun accounts(context: Context): List<OmCloudAccount> =
        parseAccounts(OmLinux.runTool(context, "exec rclone listremotes --long"))

    /** `Name:   type`, one per line. */
    internal fun parseAccounts(output: String): List<OmCloudAccount> = output.lines().mapNotNull { line ->
        val name = line.substringBeforeLast(':', "").trim()
        val type = line.substringAfterLast(':').trim()
        OmCloudAccount(name, type).takeIf { isValidName(name) && type.matches(Regex("[a-z0-9]{1,40}")) }
    }

    /** What rclone lets a name have, without the rest of what it allows in other alphabets. */
    internal fun isValidName(name: String): Boolean = name.matches(Regex("[A-Za-z0-9_][A-Za-z0-9_+@. -]{0,39}")) && !name.endsWith(" ")

    /**
     * Signs in and checks that it works. rclone opens the page where the user signs in, when the
     * service has one; [onLink] gets it to open it again. Nothing of what this prints is kept: it has
     * the key of the account.
     */
    suspend fun addAccount(context: Context, account: OmCloudAccount, options: Map<String, String>, onLink: (String) -> Unit) {
        val name = account.name.escapeShellArg()
        val values = options.filterValues { it.isNotEmpty() }.entries.joinToString("") { " ${it.key.escapeShellArg()} ${it.value.escapeShellArg()}" }
        // The user is in the browser meanwhile: without a notification some phones freeze the app.
        val key = OmToolInstallService.ACCOUNT + account.name
        OmToolInstallService.start(context, key, account.name)
        try {
            OmLinux.runTool(context, "exec rclone config create $name ${account.type}$values --obscure") { line ->
                LINK.find(line)?.let { onLink(it.value) }
            }
            OmLinux.runTool(context, "exec rclone lsf ${"${account.name}:".escapeShellArg()} --max-depth 1 --contimeout 20s --timeout 40s --retries 1")
        } catch (e: Throwable) {
            scope.launch { runCatching { OmLinux.runTool(context, "exec rclone config delete $name") } }
            throw if (e is IOException) IOException(cleanError(e.message.orEmpty())) else e
        } finally {
            OmToolInstallService.stop(context, key)
        }
    }

    private val LINK = Regex("http://127\\.0\\.0\\.1:53682/auth\\?state=[A-Za-z0-9_-]+")

    /** `2026/12/26 02:10:11 CRITICAL: Failed to …`: without the date. */
    internal fun cleanError(output: String): String = output.lines()
        .map { it.replace(Regex("^\\d{4}/\\d\\d/\\d\\d \\d\\d:\\d\\d:\\d\\d (?:[A-Z]+ *: )?"), "").trim() }
        .filter { it.isNotEmpty() }.distinct().takeLast(2).joinToString("\n").take(400)

    suspend fun removeAccount(context: Context, name: String) {
        OmLinux.runTool(context, "exec rclone config delete ${name.escapeShellArg()}")
        forget(name)
    }

    private fun forget(name: String) {
        val port = preferences.getInt(PORT_PREFIX + name, 0)
        stop(port)
        val id = preferences.getLong(ID_PREFIX + name, 0)
        Settings.STORAGES.valueCompat.firstOrNull { it.id == id }?.let { Storages.remove(it) }
        preferences.edit().remove(PORT_PREFIX + name).remove(ID_PREFIX + name).apply()
    }

    /** Before the plugin is deleted, with its accounts. */
    fun clear() {
        for (name in names()) forget(name)
        preferences.edit().clear().apply()
    }

    private fun names(): List<String> = preferences.all.keys.filter { it.startsWith(PORT_PREFIX) }.map { it.removePrefix(PORT_PREFIX) }

    /** The folder of the account called [name], in the side bar from now on. */
    fun storage(name: String): WebDavServer {
        val preferences = preferences
        if (!preferences.contains(PORT_PREFIX + name)) {
            preferences.edit().putInt(PORT_PREFIX + name, freePort()).putLong(ID_PREFIX + name, Random.nextLong()).apply()
        }
        val id = preferences.getLong(ID_PREFIX + name, 0)
        val authority = Authority(Protocol.DAV, HOST, preferences.getInt(PORT_PREFIX + name, 0), USER)
        // The user may have given it another name there.
        val saved = Settings.STORAGES.valueCompat.firstOrNull { it.id == id }
        return WebDavServer(id, saved?.customName ?: name, authority, PasswordAuthentication(password()), "")
            .also { Storages.addOrReplace(it) }
    }

    private fun password(): String = preferences.getString(KEY_PASSWORD, null) ?: ByteArray(24).let { bytes ->
        SecureRandom().nextBytes(bytes)
        bytes.joinToString("") { "%02x".format(it) }.also { preferences.edit().putString(KEY_PASSWORD, it).apply() }
    }

    /** Below the ports that Android gives to outgoing connections. */
    private fun freePort(): Int {
        val taken = names().map { preferences.getInt(PORT_PREFIX + it, 0) }
        repeat(50) {
            val port = Random.nextInt(20_000, 32_000)
            if (port !in taken && runCatching { ServerSocket(port, 1, InetAddress.getByName(HOST)).close() }.isSuccess) return port
        }
        throw IOException("No free port")
    }

    // endregion

    // region Servers

    fun isOwn(authority: Authority): Boolean =
        authority.host == HOST && authority.username == USER && nameOf(authority.port) != null

    private fun nameOf(port: Int): String? = names().firstOrNull { preferences.getInt(PORT_PREFIX + it, 0) == port }

    /** Called before every request, on its thread: the first one waits until rclone answers. */
    @Throws(IOException::class)
    fun ensureRunning(authority: Authority) {
        val port = authority.port
        servers[port]?.let {
            if (it.isReady && it.process.isActive) {
                it.lastUse = SystemClock.elapsedRealtime()
                return
            }
        }
        synchronized(locks.getOrPut(port) { Any() }) {
            try {
                // Whoever asked for it may have stopped waiting, as a list that is loaded again does:
                // the one that is starting is good for the next.
                val server = servers[port]?.takeIf { it.process.isActive } ?: start(port, nameOf(port) ?: throw IOException("Unknown account"))
                if (!server.isReady) awaitReady(port, server)
            } catch (e: InterruptedException) {
                throw InterruptedIOException().apply { initCause(e) }
            }
        }
    }

    private fun start(port: Int, name: String): Server {
        // The one before leaves the port when it ends, and until then it would answer for this one.
        ending.remove(port)?.let { runBlocking { withTimeoutOrNull(END_MILLIS) { it.join() } } }
        // Without a cache of its own a copy ends when the file is in the cloud, or fails with its error.
        val command = "exec rclone serve webdav ${"$name:".escapeShellArg()} --addr $HOST:$port --dir-cache-time 1m " +
            "--vfs-cache-mode off --contimeout 20s"
        val server = Server()
        server.process = scope.async {
            OmLinux.runTool(application, command, mapOf("RCLONE_USER" to USER, "RCLONE_PASS" to password())) { server.lastError = it }
        }
        servers[port] = server
        scope.launch { stopWhenIdle(port, server) }
        return server
    }

    private fun awaitReady(port: Int, server: Server) {
        val deadline = SystemClock.elapsedRealtime() + START_MILLIS
        try {
            while (true) {
                if (!server.process.isActive) {
                    // It ended: with its own words.
                    runBlocking { server.process.await() }
                    throw IOException(server.lastError)
                }
                val isAnswering = runCatching { Socket().use { it.connect(InetSocketAddress(HOST, port), 1_000) } }.isSuccess
                if (isAnswering && server.process.isActive) break
                if (SystemClock.elapsedRealtime() > deadline) throw IOException("rclone does not answer: ${server.lastError}")
                Thread.sleep(150)
            }
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            stop(port)
            val message = cleanError(e.message ?: e.toString())
            Log.w("OMCloud", "Could not start: $message")
            throw OmCloudException(message, e)
        }
        server.lastUse = SystemClock.elapsedRealtime()
        server.isReady = true
    }

    private suspend fun stopWhenIdle(port: Int, server: Server) {
        while (server.process.isActive) {
            delay(60_000)
            // A long copy is one request.
            val pool = okHttpClient.connectionPool
            if (pool.connectionCount() > pool.idleConnectionCount()) server.lastUse = SystemClock.elapsedRealtime()
            if (SystemClock.elapsedRealtime() - server.lastUse > IDLE_MILLIS) stop(port)
        }
    }

    private fun stop(port: Int) {
        val process = servers.remove(port)?.process ?: return
        ending[port] = process
        process.cancel()
    }

    // endregion
}
