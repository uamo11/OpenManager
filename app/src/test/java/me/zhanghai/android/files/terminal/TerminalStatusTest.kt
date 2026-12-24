/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** 3.7.0: connecting, reconnecting and tunnels as one moving line instead of a list of fixed ones. */
class TerminalStatusTest {
    private val out: MutableList<String> = Collections.synchronizedList(ArrayList())
    private fun status(isAnimated: Boolean) = TerminalStatus(isAnimated) { out += it }

    @Test
    fun theLineMovesAndIsReplaced() {
        val status = status(true)
        status.wait(TerminalStatus.Motion.CONNECTING, "Connecting to vps")
        Thread.sleep(350)
        status.done(TerminalStatus.Mark.DONE, "Connected to vps")
        val drawn = out.toList()
        assertTrue(drawn.size >= 4)
        assertTrue(drawn.first().contains("●──○") && drawn.any { it.contains("○•─○") })
        // Every frame starts by deleting the one before, and none ends the line.
        assertTrue(drawn.dropLast(2).all { it.startsWith("\r\u001b[2K") && !it.contains("\n") })
        assertEquals("\u001b[1;32m✔\u001b[0m Connected to vps\r\n", drawn.last())
        assertTrue(drawn[drawn.size - 2].endsWith("\u001b[?25h"))
        Thread.sleep(250)
        assertEquals("nothing is drawn after the end", drawn.size, out.size)
    }

    @Test
    fun aLineThatStaysGoesAboveTheMovingOne() {
        val status = status(false)
        status.wait(TerminalStatus.Motion.RETRYING, "Reconnecting")
        status.line(TerminalStatus.Mark.WARN, "Tunnel")
        assertTrue(out[1].startsWith("\r\u001b[2K") && out[1].endsWith("Tunnel\r\n"))
        assertTrue(out[2].contains("Reconnecting"))
        status.clear()
        status.clear()
        assertEquals("cleared once", 4, out.size)
    }

    @Test
    fun framesOfOneAnimationHaveTheSameWidth() {
        for (motion in TerminalStatus.Motion.entries) {
            assertEquals(1, motion.frames.map { it.length }.distinct().size)
            assertFalse(motion.frames.any { it.isBlank() })
        }
    }
}
