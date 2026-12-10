/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal.remote

/**
 * One SSH tunnel of a profile, written like OpenSSH's options, one per line:
 * `L 8080:localhost:80` (a port on this phone reaches a host from the server) or
 * `R 9000:localhost:22` (a port on the server reaches a host from this phone). An optional bind
 * address goes first (`L 0.0.0.0:8080:db:5432`); without it the port only listens on loopback.
 */
data class PortForward(
    val remote: Boolean,
    val bindHost: String,
    val bindPort: Int,
    val targetHost: String,
    val targetPort: Int
) {
    val label: String
        get() = (if (remote) "R " else "L ") + spec

    private val spec: String
        get() {
            val bind = if (bindHost == LOOPBACK) "" else "${bracket(bindHost)}:"
            return "$bind$bindPort:${bracket(targetHost)}:$targetPort"
        }

    companion object {
        const val LOOPBACK = "127.0.0.1"
        const val MAX_FORWARDS = 8

        /** Valid lines only (blank lines and `#` comments are skipped), at most [MAX_FORWARDS]. */
        fun parseAll(text: String): List<PortForward> =
            RemoteProfile.parseCommandLines(text).mapNotNull { parse(it) }.take(MAX_FORWARDS)

        /** Lines that do not parse, to show as an error under the field. */
        fun invalidLines(text: String): List<String> =
            RemoteProfile.parseCommandLines(text).filter { parse(it) == null }

        fun parse(line: String): PortForward? {
            val trimmed = line.trim()
            val match = Regex("^-?([LlRr])\\s*(\\S+)$").find(trimmed) ?: return null
            val remote = match.groupValues[1].equals("R", ignoreCase = true)
            val parts = splitSpec(match.groupValues[2]) ?: return null
            val (bindHost, bindPort, targetHost, targetPort) = when (parts.size) {
                3 -> listOf(LOOPBACK, parts[0], parts[1], parts[2])
                4 -> listOf(parts[0].ifEmpty { LOOPBACK }, parts[1], parts[2], parts[3])
                else -> return null
            }
            val bind = bindPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val target = targetPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            if (targetHost.isEmpty() || !RemoteProfile.isValidHost(targetHost)) return null
            if (bindHost != "*" && !RemoteProfile.isValidHost(bindHost)) return null
            return PortForward(remote, if (bindHost == "*") "0.0.0.0" else bindHost, bind, targetHost, target)
        }

        /** Splits on ':' outside `[ipv6]` brackets, dropping the brackets. */
        private fun splitSpec(spec: String): List<String>? {
            val parts = mutableListOf<String>()
            val current = StringBuilder()
            var inBracket = false
            for (c in spec) {
                when {
                    c == '[' && !inBracket -> inBracket = true
                    c == ']' && inBracket -> inBracket = false
                    c == ':' && !inBracket -> {
                        parts += current.toString()
                        current.clear()
                    }
                    else -> current.append(c)
                }
            }
            if (inBracket) return null
            parts += current.toString()
            return parts
        }

        private fun bracket(host: String): String = if (host.contains(':')) "[$host]" else host
    }
}
