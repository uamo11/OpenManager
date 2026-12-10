/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PortForwardTest {
    @Test
    fun parsesOpenSshStyleLines() {
        assertEquals(PortForward(false, "127.0.0.1", 8080, "localhost", 80), PortForward.parse("L 8080:localhost:80"))
        assertEquals(PortForward(false, "127.0.0.1", 8080, "localhost", 80), PortForward.parse("-L 8080:localhost:80"))
        assertEquals(PortForward(true, "127.0.0.1", 9000, "localhost", 22), PortForward.parse("R 9000:localhost:22"))
        assertEquals(PortForward(false, "0.0.0.0", 5432, "db.internal", 5432), PortForward.parse("L 0.0.0.0:5432:db.internal:5432"))
        assertEquals(PortForward(false, "0.0.0.0", 5432, "db", 5432), PortForward.parse("L *:5432:db:5432"))
        assertEquals(PortForward(false, "127.0.0.1", 8080, "::1", 80), PortForward.parse("L 8080:[::1]:80"))
    }

    @Test
    fun rejectsBadLines() {
        assertNull(PortForward.parse("X 8080:localhost:80"))
        assertNull(PortForward.parse("L 8080:localhost"))
        assertNull(PortForward.parse("L 0:localhost:80"))
        assertNull(PortForward.parse("L 8080:localhost:70000"))
        assertNull(PortForward.parse("L 8080:bad host:80"))
        assertNull(PortForward.parse("L 8080:[::1:80"))
    }

    @Test
    fun parseAllSkipsCommentsAndReportsInvalid() {
        val text = "# web\nL 8080:localhost:80\n\nR 9000:localhost:22\nnope"
        assertEquals(2, PortForward.parseAll(text).size)
        assertEquals(listOf("nope"), PortForward.invalidLines(text))
        assertEquals("L 8080:localhost:80", PortForward.parseAll(text)[0].label)
        assertEquals("L 0.0.0.0:5432:db:5432", PortForward.parse("L *:5432:db:5432")!!.label)
        assertTrue(PortForward.parseAll((1..20).joinToString("\n") { "L ${8000 + it}:h:1" }).size == PortForward.MAX_FORWARDS)
    }

    @Test
    fun profileJsonKeepsTunnels() {
        val profile = RemoteProfile(host = "vps", username = "u", portForwards = "L 8080:localhost:80")
        assertEquals("L 8080:localhost:80", RemoteProfile.fromPublicJson(profile.toPublicJson()).portForwards)
    }
}
