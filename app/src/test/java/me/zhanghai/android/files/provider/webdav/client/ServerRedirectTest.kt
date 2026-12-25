/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav.client

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerRedirectTest {
    private var now = 1_000L
    private val redirect = ServerRedirect { now }

    private fun found(url: String, location: String) = redirect.found(url.toHttpUrl(), location.toHttpUrl())
    private fun resolve(url: String) = redirect.resolve(url.toHttpUrl()).toString()

    @Test
    fun anotherHostAndPortAreUsedForEveryPath() {
        found("https://dav.example.com/dav/Music/", "https://203.0.113.7:41234/dav/Music/")
        assertEquals("https://203.0.113.7:41234/dav/new%20file.txt", resolve("https://dav.example.com/dav/new%20file.txt"))
        assertEquals("https://203.0.113.7:41234/dav/a/", resolve("https://dav.example.com/dav/a/"))
        assertEquals("https://203.0.113.7:41234/", resolve("https://dav.example.com/"))
        assertTrue(redirect.isTarget("https://203.0.113.7:41234/x".toHttpUrl()))
        assertFalse(redirect.isTarget("https://203.0.113.7/x".toHttpUrl()))
    }

    @Test
    fun aDifferentFolderIsReplaced() {
        found("https://example.com/dav/a", "https://home.example.com:8443/remote/dav/a")
        assertEquals("https://home.example.com:8443/remote/dav/b/c", resolve("https://example.com/dav/b/c"))
    }

    @Test
    fun onlyTheRedirectedFolderMoves() {
        found("https://example.com/dav/", "http://192.0.2.1:5244/")
        assertEquals("http://192.0.2.1:5244/b/c", resolve("https://example.com/dav/b/c"))
        assertEquals("https://example.com/other", resolve("https://example.com/other"))
        assertFalse(redirect.isKnown("https://example.com/other".toHttpUrl()))
    }

    @Test
    fun aServerThatDoesNotRedirectIsKnownToo() {
        assertFalse(redirect.isKnown("https://example.com/a".toHttpUrl()))
        found("https://example.com/a", "https://example.com/a/")
        assertTrue(redirect.isKnown("https://example.com/b".toHttpUrl()))
        assertEquals("https://example.com/b", resolve("https://example.com/b"))
    }

    @Test
    fun aSignedLinkIsOnlyForItsFile() {
        found("https://example.com/a.mp4", "https://cdn.example.net/x?sign=1")
        assertEquals("https://example.com/b.mp4", resolve("https://example.com/b.mp4"))
    }

    @Test
    fun itIsForgottenAfterAWhile() {
        found("https://example.com/a", "https://192.0.2.1:5000/a")
        now += ServerRedirect.VALID_MILLIS
        assertEquals("https://example.com/a", resolve("https://example.com/a"))
        found("https://example.com/a", "https://192.0.2.1:5001/a")
        assertEquals("https://192.0.2.1:5001/a", resolve("https://example.com/a"))
        redirect.forget()
        assertFalse(redirect.isKnown("https://example.com/a".toHttpUrl()))
    }
}
