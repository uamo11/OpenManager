/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import androidx.annotation.ColorInt
import me.zhanghai.android.files.R
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

/**
 * The style of the app's own icons (3.0.1): the side bar, the bottom bar and the selection bar.
 * Classic is how they always looked; 3D puts each icon on a glossy colored tile; Modern on a soft
 * tonal tile with rounded corners and the icon in the tile's color. Nothing new to load: the same
 * vector icons, on backgrounds built once from a few shapes.
 */
object UiIconStyles {

    const val CLASSIC = 0
    const val THREE_D = 1
    const val MODERN = 2

    fun parse(value: String?): Int = when (value?.trim()) {
        "1" -> THREE_D
        "2" -> MODERN
        else -> CLASSIC
    }

    val current: Int get() = parse(Settings.UI_ICON_STYLE.valueCompat)

    /** Each side bar row's own color, so the tiles are told apart at a glance. */
    @ColorInt
    fun drawerColor(rowId: Int): Int = when (rowId) {
        R.id.drawerItemRoot -> 0xFFE5533D.toInt()
        R.id.drawerItemInternal -> 0xFF2F80ED.toInt()
        R.id.drawerItemDownloads -> 0xFF27AE60.toInt()
        R.id.drawerItemAndroidData -> 0xFF4A90E2.toInt()
        R.id.drawerItemAddStorage -> 0xFF42A5F5.toInt()
        R.id.drawerItemApktool -> 0xFF43A047.toInt()
        R.id.drawerItemInstalledApps -> 0xFF8E44AD.toInt()
        R.id.drawerItemRunningApps -> 0xFF00A99D.toInt()
        R.id.drawerItemTextEditor -> 0xFFF2994A.toInt()
        R.id.drawerItemTerminal -> 0xFF37474F.toInt()
        R.id.drawerItemConnections -> 0xFF0FA3B1.toInt()
        R.id.drawerItemRecycleBin -> 0xFFD64541.toInt()
        R.id.drawerItemAbout -> 0xFF5C6BC0.toInt()
        R.id.drawerItemExit -> 0xFF78909C.toInt()
        else -> 0xFF607D8B.toInt()
    }

    /** [color] mixed toward white (t > 0) or black (t < 0). */
    @ColorInt
    fun shade(@ColorInt color: Int, t: Float): Int {
        val target = if (t >= 0) 255 else 0
        val k = kotlin.math.abs(t).coerceIn(0f, 1f)
        fun ch(c: Int) = (c + (target - c) * k).toInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(color), ch(Color.red(color)), ch(Color.green(color)), ch(Color.blue(color)))
    }

    @ColorInt
    fun withAlpha(@ColorInt color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

    /** The tile behind a side bar icon, or null for Classic (the round badge stays). */
    fun drawerTile(context: Context, style: Int, @ColorInt color: Int, darkTheme: Boolean): Drawable? {
        val d = context.resources.displayMetrics.density
        return when (style) {
            THREE_D -> glossyTile(d, color, radius = 10f * d, heightPx = (36f * d).toInt())
            MODERN -> GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * d
                setColor(withAlpha(if (darkTheme) shade(color, 0.15f) else color, if (darkTheme) 0x38 else 0x24))
                setStroke((1f * d).toInt().coerceAtLeast(1), withAlpha(color, if (darkTheme) 0x55 else 0x3A))
            }
            else -> null
        }
    }

    /** The icon's color on a side bar tile: white on 3D, the row color on Modern, null for Classic. */
    @ColorInt
    fun drawerIconColor(style: Int, @ColorInt color: Int, darkTheme: Boolean): Int? = when (style) {
        THREE_D -> Color.WHITE
        MODERN -> if (darkTheme) shade(color, 0.35f) else shade(color, -0.1f)
        else -> null
    }

    /**
     * The background of a bottom bar or selection bar button: a tile of [widthDp] x [heightDp]
     * centered in the button, inside a ripple. Null for Classic.
     */
    fun barBackground(context: Context, style: Int, @ColorInt accent: Int, darkTheme: Boolean, widthDp: Float = 40f, heightDp: Float = 32f): Drawable? {
        val d = context.resources.displayMetrics.density
        val tile: Drawable = when (style) {
            THREE_D -> glossyTile(d, accent, radius = 9f * d, heightPx = (heightDp * d).toInt())
            MODERN -> GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = heightDp / 2f * d
                setColor(withAlpha(if (darkTheme) shade(accent, 0.2f) else accent, if (darkTheme) 0x33 else 0x22))
            }
            else -> return null
        }
        val centered = LayerDrawable(arrayOf<Drawable>(tile)).apply {
            setLayerSize(0, (widthDp * d).toInt(), (heightDp * d).toInt())
            setLayerGravity(0, Gravity.CENTER)
        }
        val ripple = if (darkTheme) 0x33FFFFFF else 0x22000000
        return RippleDrawable(ColorStateList.valueOf(ripple), centered, null)
    }

    /** The icon's color on a bar button, null for Classic (the theme's color stays). */
    @ColorInt
    fun barIconColor(style: Int, @ColorInt accent: Int, darkTheme: Boolean): Int? = when (style) {
        THREE_D -> Color.WHITE
        MODERN -> if (darkTheme) shade(accent, 0.3f) else shade(accent, -0.15f)
        else -> null
    }

    /**
     * A raised tile: a soft shadow under it, a body that goes from light (top) to deep (bottom),
     * a thin darker rim and a gloss over the upper half. [heightPx] is the tile's height.
     */
    private fun glossyTile(d: Float, @ColorInt color: Int, radius: Float, heightPx: Int): Drawable {
        val shadow = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(0x40000000)
        }
        val body = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(shade(color, 0.28f), color, shade(color, -0.22f))
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setStroke((1f * d).toInt().coerceAtLeast(1), shade(color, -0.35f))
        }
        val gloss = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x70FFFFFF, 0x14FFFFFF)
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(radius, radius, radius, radius, radius * 0.6f, radius * 0.6f, radius * 0.6f, radius * 0.6f)
        }
        val shadowOffset = (1.5f * d).toInt().coerceAtLeast(1)
        val edge = (1.5f * d).toInt().coerceAtLeast(1)
        // The shadow sits just below the body; the gloss covers the upper 45%.
        return LayerDrawable(arrayOf<Drawable>(shadow, body, gloss)).apply {
            setLayerInset(0, 0, shadowOffset, 0, 0)
            setLayerInset(1, 0, 0, 0, shadowOffset)
            setLayerInset(2, edge, edge, edge, (heightPx * 0.55f).toInt())
        }
    }
}
