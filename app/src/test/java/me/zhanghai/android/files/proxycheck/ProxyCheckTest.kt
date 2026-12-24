/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.proxycheck

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.8.0: the NetVex plugin, a proxy checker with its own screen. */
class ProxyCheckTest {
    private fun one(line: String) = ProxyList.parseLine(line, "auto")

    @Test
    fun theUsualWaysToWriteAProxy() {
        assertEquals(ProxyEntry("1.2.3.4:80", "auto", "1.2.3.4", 80), one("1.2.3.4:80"))
        assertEquals("socks5", one("SOCKS5://a.example:1080")!!.protocol)
        assertEquals("socks5", one("socks5h://a.example:1080/")!!.protocol)
        assertEquals("[2001:db8::1]:3128", one("http://[2001:db8::1]:3128")!!.endpoint)
        with(one("http://ann:p%40ss+1:x@a.example:8080")!!) {
            assertEquals(listOf("a.example", 8080, "ann", "p@ss+1:x"), listOf(host, port, user, password))
        }
        with(one("1.2.3.4:8080:ann:pa:ss")!!) { assertEquals(listOf("ann", "pa:ss"), listOf(user, password)) }
    }

    @Test
    fun whatIsNotAProxy() {
        for (line in listOf("hello", "1.2.3.4", "1.2.3.4:0", "1.2.3.4:70000", "1.2.3.4:8o", "ftp://a.b:1", "a b:1", "-x:1", "::1:80", "a.b:1:", "[zz]:1")) {
            assertNull(line, one(line))
        }
    }

    @Test
    fun aWholeList() {
        val parsed = ProxyList.parse("# mine\r\n1.2.3.4:80 US elite\n\n1.2.3.4:80\nnope\nA.example:1\na.example:1,", "http")
        assertEquals(listOf("1.2.3.4:80", "A.example:1"), parsed.entries.map { it.endpoint })
        assertEquals(1, parsed.invalidLines)
        // Its text can end in a log: never with the password.
        assertFalse(one("ann:secret@1.2.3.4:80").toString().contains("secret"))
    }

    @Test
    fun websites() {
        assertEquals("https://example.com/", ProxyCheck.normalizeWebsite(" example.com "))
        assertEquals("http://a.dev/x?y=1", ProxyCheck.normalizeWebsite("http://a.dev/x?y=1"))
        for (text in listOf("", "localhost", "ftp://a.b/", "https://u:p@a.b/", "https://a b.c/", "file:///sdcard/x")) {
            assertNull(text, ProxyCheck.normalizeWebsite(text))
        }
    }

    @Test
    fun theFastestGoFirst() {
        val entries = List(500) { ProxyEntry("10.0.0.1:${it + 1}", "http", "10.0.0.1", it + 1) }
        val collector = ProxyCheck.Collector(entries, 0)
        for (i in entries.indices.shuffled(kotlin.random.Random(7))) {
            val status = if (i % 5 == 0) "ok" else "timeout"
            assertTrue(collector.add("""{"i":$i,"status":"$status","protocol":"http","ms":${(i * 37 % 211) + 0.5},"rate":1}""", 10))
        }
        assertFalse("twice", collector.add("""{"i":0,"status":"ok"}""", 10))
        assertFalse(collector.add("""{"i":900,"status":"ok"}""", 10))
        assertFalse(collector.add("om-netvex: something", 10))
        val state = collector.state(1000, false)
        assertEquals(500, state.done)
        assertEquals(100, state.working.size)
        assertEquals(state.working.map { it.medianMs }.sorted(), state.working.map { it.medianMs })
    }

    @Test
    fun howLongIsLeft() {
        val entries = List(100) { ProxyEntry("a:1", "http", "a", 1) }
        val collector = ProxyCheck.Collector(entries, 0)
        repeat(19) { collector.add("""{"i":$it,"status":"timeout"}""", 1) }
        assertNull("too soon to know", collector.state(5_000, true).secondsLeft)
        for (i in 19 until 50) collector.add("""{"i":$i,"status":"timeout"}""", 1)
        assertEquals(11, collector.state(10_000, true).secondsLeft)
        assertEquals(256, ProxyCheck.workers(10_000))
        assertEquals(3, ProxyCheck.workers(3))
    }
}
