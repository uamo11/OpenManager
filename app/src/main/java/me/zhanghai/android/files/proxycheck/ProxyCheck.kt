/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.proxycheck

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.linux.OmLinux
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.URL

/** A proxy that works. */
class ProxyResult(
    val entry: ProxyEntry,
    /** The one it really speaks, also when the list did not say. */
    val protocol: String,
    val medianMs: Double,
    val jitterMs: Double,
    val successRate: Double,
    /** 0 to 100, or null with a single measurement. */
    val score: Double?
)

/**
 * One check at a time, kept through rotations. The program (github.com/uamo11/OpenManager-NetVex)
 * gets the list with the addresses already resolved, so it needs no DNS and cannot reach others.
 */
object ProxyCheck {
    data class Options(
        val website: String,
        val measurements: Int,
        val allowLocal: Boolean,
        val proxyResolves: Boolean
    )

    /** [working]: sorted by time, the fastest first. */
    data class State(
        val isRunning: Boolean = false,
        val total: Int = 0,
        val done: Int = 0,
        val working: List<ProxyResult> = emptyList(),
        val secondsLeft: Int? = null,
        val error: String? = null,
        val isStopped: Boolean = false
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** `example.com` and `https://example.com/x` to an address, or null if it is not a website. */
    fun normalizeWebsite(text: String): String? {
        val trimmed = text.trim()
        val address = if ("://" in trimmed) trimmed else "https://$trimmed"
        val url = runCatching { URL(address) }.getOrNull() ?: return null
        val isValid = url.protocol in listOf("http", "https") && url.userInfo == null && url.host.isNotEmpty() &&
            '.' in url.host && address.length <= 2_000 && address.none { it.isWhitespace() || it.isISOControl() }
        return if (!isValid) null else if (url.path.isEmpty() && url.query == null) "$address/" else address
    }

    fun start(context: Context, program: File, entries: List<ProxyEntry>, options: Options) {
        if (_state.value.isRunning) return
        val app = context.applicationContext
        _state.value = State(isRunning = true, total = entries.size)
        job = scope.launch {
            val collector = Collector(entries, SystemClock.elapsedRealtime())
            try {
                val input = buildInput(app, entries, options)
                OmLinux.runLocked(app, program, emptyList(), input) { line ->
                    val now = SystemClock.elapsedRealtime()
                    // Ten times per second is enough to see it move.
                    if (collector.add(line, now) && collector.isTimeToShow(now)) _state.value = collector.state(now, true)
                }
                _state.value = collector.state(SystemClock.elapsedRealtime(), false)
            } catch (e: CancellationException) {
                _state.value = collector.state(SystemClock.elapsedRealtime(), false).copy(isStopped = true)
                throw e
            } catch (e: Exception) {
                _state.value = collector.state(SystemClock.elapsedRealtime(), false).copy(error = e.message ?: e.toString())
            }
        }
    }

    fun stop() {
        job?.cancel()
    }

    /** The plugin is removed: neither its options nor the last results stay. */
    suspend fun clear(context: Context) {
        job?.cancelAndJoin()
        _state.value = State()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    internal const val PREFS = "om_proxy_check"

    private suspend fun buildInput(context: Context, entries: List<ProxyEntry>, options: Options): ByteArray {
        val host = URL(options.website).host.removeSurrounding("[", "]")
        val names = entries.mapTo(LinkedHashSet()) { it.host }.apply { add(host) }
        val addresses = resolve(names)
        val target = addresses[host].orEmpty()
        if (target.isEmpty()) throw java.io.IOException(context.getString(R.string.om_proxy_not_found_format, host))
        return withContext(Dispatchers.Default) {
            buildString(entries.size * 96) {
                append(
                    JSONObject().put("target", options.website).put("target_ips", JSONArray(target))
                        .put("repeat", options.measurements).put("workers", workers(entries.size))
                        .put("allow_private", options.allowLocal).put("remote_dns", options.proxyResolves)
                ).append('\n')
                entries.forEachIndexed { index, entry ->
                    append(
                        JSONObject().put("i", index).put("protocol", entry.protocol).put("host", entry.host)
                            .put("port", entry.port).put("user", entry.user).put("pass", entry.password)
                            .put("ips", JSONArray(addresses[entry.host].orEmpty()))
                    ).append('\n')
                }
            }.toByteArray()
        }
    }

    /**
     * Nearly all the time goes in waiting for proxies that never answer, so `time = proxies ×
     * timeout ÷ workers`. More than this does not help: home routers drop connections beyond a few
     * hundred at once, and working proxies would look dead.
     */
    internal fun workers(proxies: Int): Int = proxies.coerceIn(1, 256)

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun resolve(names: Set<String>): Map<String, List<String>> = coroutineScope {
        val dispatcher = Dispatchers.IO.limitedParallelism(32)
        names.map { name ->
            async(dispatcher) {
                name to runCatching { InetAddress.getAllByName(name).mapNotNull { it.hostAddress?.substringBefore('%') } }
                    .getOrDefault(emptyList())
            }
        }.awaitAll().toMap()
    }

    /** Puts the results together. Only one thread calls it: the one that reads the program. */
    internal class Collector(private val entries: List<ProxyEntry>, private val startedAt: Long) {
        private val working = ArrayList<ProxyResult>()
        private val isDone = BooleanArray(entries.size)
        private var done = 0
        private var shownAt = startedAt

        /** False if the line is not a result. */
        fun add(line: String, now: Long): Boolean {
            if (!line.startsWith("{")) return false
            val json = runCatching { JSONObject(line) }.getOrNull() ?: return false
            val index = json.optInt("i", -1)
            if (index !in entries.indices || isDone[index] || now < startedAt) return false
            isDone[index] = true
            done++
            if (json.optString("status") == "ok") {
                val result = ProxyResult(
                    entries[index], json.optString("protocol", entries[index].protocol), json.optDouble("ms", 0.0),
                    json.optDouble("jitter", 0.0), json.optDouble("rate", 1.0),
                    if (json.has("score")) json.optDouble("score") else null
                )
                // Already sorted: its place is found in log2(n) steps instead of sorting again.
                val place = working.binarySearch { compareValues(it.medianMs, result.medianMs) }
                working.add(if (place < 0) -place - 1 else place, result)
            }
            return true
        }

        fun isTimeToShow(now: Long): Boolean = now - shownAt >= 100 || done == entries.size

        fun state(now: Long, isRunning: Boolean): State {
            shownAt = now
            // With a steady flow, what is left takes in proportion what the rest took.
            val left = if (!isRunning || done < 20 || done == entries.size) null
            else ((now - startedAt) * (entries.size - done) / done / 1000).toInt() + 1
            return State(isRunning, entries.size, done, working.toList(), left)
        }
    }
}
