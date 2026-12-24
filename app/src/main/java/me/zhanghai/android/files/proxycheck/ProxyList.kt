/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.proxycheck

import java.net.URLDecoder

/** One proxy of the list. [line] is what the user wrote: it is what is copied and saved. */
data class ProxyEntry(
    val line: String,
    /** `auto`, `http`, `https`, `socks4`, `socks4a` or `socks5`. */
    val protocol: String,
    val host: String,
    val port: Int,
    val user: String = "",
    val password: String = ""
) {
    val endpoint: String get() = if (':' in host) "[$host]:$port" else "$host:$port"

    override fun toString(): String = "ProxyEntry($protocol $endpoint)"
}

/** Reads the ways lists are written: `host:port`, `host:port:user:pass`, `user:pass@host:port`, `socks5://…`. */
object ProxyList {
    class Parsed(val entries: List<ProxyEntry>, val invalidLines: Int)

    const val MAX_ENTRIES = 50_000
    val PROTOCOLS = listOf("auto", "http", "https", "socks4", "socks5")

    private val SCHEME = Regex("^([a-zA-Z0-9]+)://(.*)$")
    private val HOST = Regex("^[A-Za-z0-9](?:[A-Za-z0-9._-]{0,251}[A-Za-z0-9])?\\.?$")
    private val IPV6 = Regex("^[0-9A-Fa-f:.]{2,45}$")

    fun parse(text: String, defaultProtocol: String): Parsed {
        val entries = LinkedHashMap<List<Any>, ProxyEntry>()
        var invalid = 0
        for (raw in text.lineSequence()) {
            // "1.2.3.4:80 US elite": only the first word is the proxy.
            val line = raw.trim().removePrefix("﻿").substringBefore(' ').substringBefore('\t').trimEnd(',', ';')
            if (line.isEmpty() || line.startsWith("#")) continue
            val entry = parseLine(line, defaultProtocol)
            if (entry == null) {
                invalid++
                continue
            }
            if (entries.size >= MAX_ENTRIES) break
            // The same one twice is one proxy.
            entries.getOrPut(listOf(entry.protocol, entry.host.lowercase(), entry.port, entry.user, entry.password)) { entry }
        }
        return Parsed(entries.values.toList(), invalid)
    }

    internal fun parseLine(line: String, defaultProtocol: String): ProxyEntry? {
        if (line.any { it.isISOControl() }) return null
        val match = SCHEME.matchEntire(line)
        val protocol = when (val scheme = match?.groupValues?.get(1)?.lowercase()) {
            null -> defaultProtocol
            "socks", "socks5h" -> "socks5"
            "http", "https", "socks4", "socks4a", "socks5" -> scheme
            else -> return null
        }
        val rest = (match?.groupValues?.get(2) ?: line).trimEnd('/')
        val at = rest.lastIndexOf('@')
        if (at >= 0) {
            val (host, port) = splitEndpoint(rest.substring(at + 1)) ?: return null
            val login = rest.substring(0, at)
            return ProxyEntry(
                line, protocol, host, port,
                decode(login.substringBefore(':')) ?: return null, decode(login.substringAfter(':', "")) ?: return null
            )
        }
        splitEndpoint(rest)?.let { (host, port) -> return ProxyEntry(line, protocol, host, port) }
        // host:port:user:pass, how shops give them. The password may have more colons.
        val parts = rest.split(':', limit = 4)
        if (parts.size != 4 || parts[2].isEmpty()) return null
        val (host, port) = splitEndpoint("${parts[0]}:${parts[1]}") ?: return null
        return ProxyEntry(line, protocol, host, port, parts[2], parts[3])
    }

    private fun decode(text: String): String? =
        // URLDecoder also turns "+" into a space, which is for forms, not for addresses.
        if ('%' !in text) text else runCatching { URLDecoder.decode(text.replace("+", "%2B"), "UTF-8") }.getOrNull()

    private fun splitEndpoint(text: String): Pair<String, Int>? {
        val host: String
        val portText: String
        if (text.startsWith("[")) {
            host = text.substring(1).substringBefore(']', "")
            portText = text.substringAfter("]:", "")
            if (!IPV6.matches(host) || ':' !in host) return null
        } else {
            if (text.count { it == ':' } != 1) return null
            host = text.substringBefore(':')
            portText = text.substringAfter(':')
            if (!HOST.matches(host)) return null
        }
        if (portText.length !in 1..5 || portText.any { it !in '0'..'9' }) return null
        val port = portText.toInt()
        return if (port in 1..65535) host to port else null
    }
}
