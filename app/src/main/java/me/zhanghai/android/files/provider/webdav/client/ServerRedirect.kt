/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav.client

import okhttp3.HttpUrl

/**
 * Where a server sends its requests to, as a domain that redirects to a home connection whose
 * port changes (user request). A redirect cannot be followed while uploading, so the address found
 * by an earlier request is used from the start.
 */
internal class ServerRedirect(private val nowMillis: () -> Long) {
    private class Mapping(
        val from: List<String>,
        val to: HttpUrl?,
        val foundMillis: Long
    )

    @Volatile
    private var mapping: Mapping? = null

    /** The address that [url] was last seen to be sent to, or [url] itself. */
    fun resolve(url: HttpUrl): HttpUrl {
        val mapping = mapping?.takeIf { it.isValidFor(url) } ?: return url
        val to = mapping.to ?: return url
        val segments = to.segments() + url.encodedPathSegments.drop(mapping.from.size)
        return url.newBuilder()
            .scheme(to.scheme)
            .host(to.host)
            .port(to.port)
            .encodedPath(segments.joinToString("/", "/"))
            .build()
    }

    /** Whether it is known where [url] goes, be it somewhere else or not. */
    fun isKnown(url: HttpUrl): Boolean = mapping?.isValidFor(url) == true

    /** Whether [url] is on the server that this one was last seen to redirect to. */
    fun isTarget(url: HttpUrl): Boolean = mapping?.to?.isSameOrigin(url) == true

    /** A request for [url] that ended at [location]. */
    fun found(url: HttpUrl, location: HttpUrl) {
        if (url.isSameOrigin(location)) {
            mapping = Mapping(emptyList(), null, nowMillis())
            return
        }
        // An address made for a single file (a signed link) says nothing about the others.
        if (location.query != null) return
        val from = url.segments()
        val to = location.segments()
        val common = from.asReversed().zip(to.asReversed()).takeWhile { (a, b) -> a == b }.size
        mapping = Mapping(
            from.dropLast(common),
            location.newBuilder()
                .encodedPath(to.dropLast(common).joinToString("/", "/"))
                .build(),
            nowMillis()
        )
    }

    fun forget() {
        mapping = null
    }

    private fun Mapping.isValidFor(url: HttpUrl): Boolean =
        nowMillis() - foundMillis in 0 until VALID_MILLIS &&
            url.encodedPathSegments.take(from.size) == from

    /** Without the empty one after a final slash. */
    private fun HttpUrl.segments(): List<String> = encodedPathSegments.filter { it.isNotEmpty() }

    private fun HttpUrl.isSameOrigin(other: HttpUrl): Boolean =
        scheme == other.scheme && host == other.host && port == other.port

    companion object {
        /** The port of a home connection changes now and then. */
        internal const val VALID_MILLIS = 5L * 60 * 1000
    }
}
