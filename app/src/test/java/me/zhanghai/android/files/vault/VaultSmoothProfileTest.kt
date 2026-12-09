/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "HD++ smooth": heavy videos go to the sharpest size the hardware decodes smoothly. */
class VaultSmoothProfileTest {
    private val hevc = "video/hevc"
    private val avc = "video/avc"

    /** A decoder that keeps up up to [maxShort] on the short side and [maxFps]. */
    private fun decoder(maxShort: Int, maxFps: Float = 60f) =
        VaultSmoothProfile.DecoderCheck { _, w, h, fps, _ -> minOf(w, h) <= maxShort && fps <= maxFps }

    @Test
    fun heavy4kGoesTo1440pWithTheSameAspect() {
        val plan = VaultSmoothProfile.plan(hevc, 3840, 2160, 30f, 80_000_000, decoder(1440), true, true)!!
        assertEquals(1440, plan.shortSide)
        assertEquals(2560, plan.width)
        assertEquals(1440, plan.height)
        assertEquals(hevc, plan.mime)
        assertEquals(0f, plan.maxFps)
        assertEquals((2560L * 1440 * 30 * 0.10).toInt(), plan.bitrate)
    }

    @Test
    fun weakerDecoderGetsTo1080pAndPortraitStaysPortrait() {
        val plan = VaultSmoothProfile.plan(avc, 2160, 3840, 30f, 0, decoder(1080), false, true)!!
        assertEquals(1080, plan.width)
        assertEquals(1920, plan.height)
        assertEquals(avc, plan.mime)
    }

    @Test
    fun ultraWideKeepsItsRatio() {
        val plan = VaultSmoothProfile.plan(hevc, 3840, 1600, 24f, 60_000_000, decoder(1440), true, false)!!
        assertEquals(3456, plan.width)
        assertEquals(1440, plan.height)
    }

    @Test
    fun highFrameRateIsCappedWithoutUpscaling() {
        val plan = VaultSmoothProfile.plan(hevc, 1920, 1080, 120f, 40_000_000, decoder(2160, 60f), true, true)!!
        assertEquals(1920, plan.width)
        assertEquals(1080, plan.height)
        assertEquals(60f, plan.maxFps)
    }

    @Test
    fun smoothOrLightVideosAreLeftAlone() {
        // 1080p30: every phone plays it.
        assertNull(VaultSmoothProfile.plan(avc, 1920, 1080, 30f, 50_000_000, decoder(720), true, true))
        // A 4K the decoder manages.
        assertNull(VaultSmoothProfile.plan(hevc, 3840, 2160, 30f, 50_000_000, decoder(2160), true, true))
        // No hardware encoder: nothing better can be made.
        assertNull(VaultSmoothProfile.plan(hevc, 3840, 2160, 30f, 80_000_000, decoder(1440), false, false))
        // Not even 1080p decodes smoothly: no plan.
        assertNull(VaultSmoothProfile.plan(hevc, 3840, 2160, 30f, 80_000_000, decoder(720), true, true))
    }
}
