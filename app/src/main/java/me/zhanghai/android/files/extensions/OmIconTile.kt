/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.extensions

import android.graphics.Bitmap

/**
 * The square behind an extension's icon. A logo without a background can have the color of the
 * theme (dark gray letters on a dark card): it then gets a light or a dark square, as in a store.
 */
object OmIconTile {
    private const val SAMPLE = 24
    const val LIGHT = 0xFFF3F5F7.toInt()
    const val DARK = 0xFF1F2328.toInt()

    /** The color for the square, [background] if the icon can be seen on it. */
    fun colorFor(icon: Bitmap, background: Int): Int {
        if (!icon.hasAlpha()) return background
        val small = Bitmap.createScaledBitmap(icon, SAMPLE, SAMPLE, true)
        val pixels = IntArray(SAMPLE * SAMPLE)
        small.getPixels(pixels, 0, SAMPLE, 0, 0, SAMPLE, SAMPLE)
        return colorFor(pixels, background)
    }

    fun hasNoBackground(icon: Bitmap): Boolean {
        if (!icon.hasAlpha()) return false
        val small = Bitmap.createScaledBitmap(icon, SAMPLE, SAMPLE, true)
        return hasNoBackground(IntArray(SAMPLE * SAMPLE).also { small.getPixels(it, 0, SAMPLE, 0, 0, SAMPLE, SAMPLE) })
    }

    /** Whether the corners are see-through and much of the square with them: a logo on its own. */
    fun hasNoBackground(pixels: IntArray): Boolean = pixels.count { it ushr 24 < 128 } * 4 > pixels.size

    fun colorFor(pixels: IntArray, background: Int): Int {
        if (!hasNoBackground(pixels)) return background
        val behind = luminance(background)
        val opaque = pixels.filter { it ushr 24 >= 128 }
        // Yellow on white is still seen as a shape; dark gray on black is not.
        val needed = if (behind < 0.18) 2.5 else 1.3
        val lost = opaque.count { contrast(luminance(it), behind) < needed }
        return if (lost * 7 <= opaque.size) background else if (behind < 0.18) LIGHT else DARK
    }

    private fun contrast(a: Double, b: Double): Double = (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val value = (color shr shift and 0xFF) / 255.0
            return if (value <= 0.03928) value / 12.92 else Math.pow((value + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}
