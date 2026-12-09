/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import androidx.media3.common.MimeTypes
import kotlin.math.roundToInt

/**
 * "HD++ smooth": a video this phone's hardware cannot decode at full speed (a 4K of very high
 * bitrate, AV1/VP9 4K without a hardware decoder, 120 fps...) played at ~7 fps from the vault.
 * Such a video is re-encoded on import to the sharpest size the hardware does decode smoothly
 * (1440p, else 1080p on the short side), same aspect ratio, a generous bitrate and at most 60 fps.
 */
object VaultSmoothProfile {
    data class Plan(
        /** Short side of the output (the long one follows the aspect ratio). */
        val shortSide: Int,
        val width: Int,
        val height: Int,
        val bitrate: Int,
        /** Frame rate cap, or 0 to keep the source's. */
        val maxFps: Float,
        val mime: String
    )

    /** Can a hardware decoder of [mime] play [width]×[height] at [fps] (and [bitrate])? */
    fun interface DecoderCheck {
        fun smooth(mime: String, width: Int, height: Int, fps: Float, bitrate: Long): Boolean
    }

    private val SHORT_SIDES = intArrayOf(1440, 1080)
    private const val MAX_FPS = 60f

    /** Bits per pixel per frame for a clean picture (HEVC needs about 2/3 of H.264). */
    private const val HEVC_BPP = 0.10
    private const val AVC_BPP = 0.15

    /**
     * The plan for a [width]×[height] video at [fps], or null when it already plays smoothly (or
     * nothing better can be made: no hardware encoder, or no smaller size the decoder manages).
     */
    fun plan(
        mime: String,
        width: Int,
        height: Int,
        fps: Float,
        bitrate: Long,
        check: DecoderCheck,
        hevcEncoder: Boolean,
        avcEncoder: Boolean
    ): Plan? {
        if (width <= 0 || height <= 0) return null
        val frameRate = if (fps > 1f) fps else 30f
        // Up to 1080p60 every phone plays it (dav1d too, for AV1): re-encoding would only lose.
        if (minOf(width, height) <= 1080 && frameRate <= MAX_FPS + 1f) return null
        if (check.smooth(mime, width, height, frameRate, bitrate)) return null
        val outMime = when {
            hevcEncoder -> MimeTypes.VIDEO_H265
            avcEncoder -> MimeTypes.VIDEO_H264
            else -> return null
        }
        val outFps = minOf(frameRate, MAX_FPS)
        val shortIn = minOf(width, height)
        val longIn = maxOf(width, height)
        for (short in SHORT_SIDES) {
            // Never upscale: a 1080p that stutters only because of its frame rate keeps 1080p.
            val shortOut = minOf(short, shortIn)
            val longOut = even((longIn.toLong() * shortOut / shortIn).toInt())
            val w = if (width >= height) longOut else even(shortOut)
            val h = if (width >= height) even(shortOut) else longOut
            val bpp = if (outMime == MimeTypes.VIDEO_H265) HEVC_BPP else AVC_BPP
            var rate = (w.toLong() * h * outFps * bpp).toLong()
            if (bitrate > 0) rate = minOf(rate, bitrate)
            rate = rate.coerceIn(2_000_000L, 60_000_000L)
            // Nothing gained when neither the size nor the frame rate changes: try smaller.
            if (shortOut == shortIn && outFps >= frameRate) continue
            if (check.smooth(outMime, w, h, outFps, rate)) {
                return Plan(shortOut, w, h, rate.toInt(), if (outFps < frameRate) outFps else 0f, outMime)
            }
        }
        return null
    }

    private fun even(value: Int): Int = (value / 2 * 2).coerceAtLeast(2)

    /** The real check: hardware decoders' declared limits and measured performance points. */
    val hardwareCheck = DecoderCheck { mime, width, height, fps, bitrate ->
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                !info.isEncoder && isHardware(info) &&
                    info.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                    decoderKeepsUp(info, mime, width, height, fps, bitrate)
            }
        }.getOrDefault(true)
    }

    private fun decoderKeepsUp(
        info: MediaCodecInfo,
        mime: String,
        width: Int,
        height: Int,
        fps: Float,
        bitrate: Long
    ): Boolean {
        val type = info.supportedTypes.first { it.equals(mime, ignoreCase = true) }
        val video = info.getCapabilitiesForType(type).videoCapabilities ?: return false
        // Portrait videos: decoders often declare only landscape sizes.
        val (w, h) = if (video.isSizeSupported(width, height)) width to height else height to width
        if (!video.isSizeSupported(w, h)) return false
        if (bitrate > 0 && bitrate > video.bitrateRange.upper) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val points = video.supportedPerformancePoints
            if (!points.isNullOrEmpty()) {
                val wanted = MediaCodecInfo.VideoCapabilities.PerformancePoint(w, h, fps.roundToInt())
                return points.any { it.covers(wanted) }
            }
        }
        val achievable = runCatching { video.getAchievableFrameRatesFor(w, h) }.getOrNull()
        if (achievable != null) return achievable.upper >= fps * 0.95
        return video.areSizeAndRateSupported(w, h, fps.toDouble())
    }

    fun hasHardwareEncoder(mime: String): Boolean = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            info.isEncoder && isHardware(info) && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
    }.getOrDefault(false)

    private fun isHardware(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return info.isHardwareAccelerated
        val name = info.name.lowercase()
        return !name.startsWith("omx.google.") && !name.startsWith("c2.android.") && !name.contains(".sw.")
    }
}
