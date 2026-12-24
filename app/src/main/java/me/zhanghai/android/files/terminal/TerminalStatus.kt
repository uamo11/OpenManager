/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import android.content.Context
import android.provider.Settings
import me.zhanghai.android.files.R

/**
 * The lines OpenManager itself writes in the terminal: connecting, reconnecting, tunnels, how a
 * session ended. All of them look the same, a colored mark and its text, and the one that waits
 * for something moves.
 *
 * The frames of [Motion] are from CLI kit, https://github.com/benjilx/cli-kit, Copyright (c) 2026
 * Ben Gordon, MIT License (its notice is in docs/licenses/cli-kit.txt).
 */
class TerminalStatus(
    /** Without it a waiting line stays still, as with the phone's animations off. */
    private val isAnimated: Boolean = true,
    private val print: (String) -> Unit
) {
    enum class Mark(internal val symbol: String, internal val color: String) {
        DONE("✔", "1;32"), FAIL("✘", "1;31"), WARN("▲", "1;33"), INFO("●", "36"), STOP("■", "1;33")
    }

    enum class Motion(internal val frames: List<String>) {
        CONNECTING(listOf("●──○", "○•─○", "○─•○", "○──●", "○──●", "○─•○", "○•─○", "●──○")),
        RETRYING(
            List(6) { "●··▕" } + listOf("·●·▕", "··●▕", "··●▐", "··●▐") + List(6) { "··●▕" }
        )
    }

    private var ticker: Thread? = null
    private var motion = Motion.CONNECTING
    private var text = ""
    private var frame = 0

    /** Shows [text] moving until [done], [clear] or another [wait]. */
    @Synchronized
    fun wait(motion: Motion, text: String) {
        this.motion = motion
        this.text = text
        frame = 0
        draw()
        if (!isAnimated || ticker != null) return
        ticker = Thread({
            while (true) {
                try {
                    Thread.sleep(FRAME_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                synchronized(this) {
                    // Another thread may have finished the line meanwhile.
                    if (ticker !== Thread.currentThread()) return@Thread
                    frame++
                    draw()
                }
            }
        }, "OMTerminalStatus").apply { isDaemon = true; start() }
    }

    private fun draw() {
        // No line wrap: only the last row of a wrapped line could be drawn again.
        print("$CLEAR$HIDE_CURSOR\u001b[?7l\u001b[36m${motion.frames[frame % motion.frames.size]}\u001b[0m $text\u001b[?7h")
    }

    /** A line that stays; the moving one, if any, goes on below it. */
    @Synchronized
    fun line(mark: Mark, text: String) {
        if (this.text.isEmpty()) {
            print(format(mark, text))
        } else {
            print(CLEAR + format(mark, text))
            draw()
        }
    }

    /** Ends the moving line with [text] in its place. */
    @Synchronized
    fun done(mark: Mark, text: String) {
        clear()
        print(format(mark, text))
    }

    /** Removes the moving line. Does nothing without one. */
    @Synchronized
    fun clear() {
        ticker?.interrupt()
        ticker = null
        if (text.isEmpty()) return
        text = ""
        print("$CLEAR$SHOW_CURSOR")
    }

    companion object {
        private const val FRAME_MS = 100L
        private const val CLEAR = "\r\u001b[2K"
        private const val HIDE_CURSOR = "\u001b[?25l"
        private const val SHOW_CURSOR = "\u001b[?25h"

        fun format(mark: Mark, text: String): String = "\u001b[${mark.color}m${mark.symbol}\u001b[0m $text\r\n"

        /** How a session ended, in the phone's language. [code]: negative for a signal. */
        fun ending(context: Context, isRemote: Boolean, code: Int): String {
            val close = context.getString(R.string.om_term_enter_to_close)
            val (mark, text) = when {
                code > 0 && !isRemote -> Mark.FAIL to context.getString(R.string.om_term_ended_code, code)
                code < 0 -> Mark.STOP to context.getString(R.string.om_term_ended_signal, -code)
                isRemote -> Mark.INFO to context.getString(R.string.om_term_ended_remote)
                else -> Mark.DONE to context.getString(R.string.om_term_ended)
            }
            return "\r\n" + format(mark, "$text \u001b[2m· $close\u001b[0m").removeSuffix("\r\n")
        }

        fun create(context: Context, print: (String) -> Unit): TerminalStatus {
            val scale = runCatching {
                Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            }.getOrDefault(1f)
            return TerminalStatus(scale > 0f, print)
        }
    }
}
