/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import me.zhanghai.android.files.R
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

/**
 * The style of the app's own icons: the side bar entries and the bottom bar buttons.
 * Classic is how they always looked (a glyph on a round badge, tinted by the theme). 3D and Modern
 * (3.0.4) swap in real drawn icons from tools/icons/gen_ui_icons.py: full-color objects with depth
 * and shine, or rounded outlines with a soft fill. They keep their own colors (no tint) and have
 * no badge behind them. Nothing is built at run time: they are vector drawables like the others.
 * Simple (3.0.6) keeps the classic glyphs and colors on a badge with slightly rounded corners and a
 * soft top-to-bottom gradient instead of the circle.
 * Linear (3.0.8) uses Lucide's icons (tools/icons/gen_lucide_styles.py, ISC): one stroke width
 * (2 dp on the 24 grid), monochrome, tinted with the theme's accent color in the side bar and its
 * icon color in the bottom bar, without a badge.
 */
object UiIconStyles {

    const val CLASSIC = 0
    const val THREE_D = 1
    const val MODERN = 2
    const val SIMPLE = 3
    const val LINEAR = 4

    fun parse(value: String?): Int = when (value?.trim()) {
        "1" -> THREE_D
        "2" -> MODERN
        "3" -> SIMPLE
        "4" -> LINEAR
        else -> CLASSIC
    }

    val current: Int get() = parse(Settings.UI_ICON_STYLE.valueCompat)

    /** Side bar row -> its classic icon, 3D icon, Modern icon and Linear icon. */
    private val DRAWER: Map<Int, IntArray> = mapOf(
        R.id.drawerItemRoot to intArrayOf(R.drawable.device_icon_white_24dp, R.drawable.ui3d_root, R.drawable.uimodern_root, R.drawable.uilucide_root),
        R.id.drawerItemInternal to intArrayOf(R.drawable.sd_card_icon_white_24dp, R.drawable.ui3d_internal, R.drawable.uimodern_internal, R.drawable.uilucide_internal),
        R.id.drawerItemDownloads to intArrayOf(R.drawable.download_icon_white_24dp, R.drawable.ui3d_downloads, R.drawable.uimodern_downloads, R.drawable.uilucide_downloads),
        R.id.drawerItemAndroidData to intArrayOf(R.drawable.directory_icon_white_24dp, R.drawable.ui3d_androiddata, R.drawable.uimodern_androiddata, R.drawable.uilucide_androiddata),
        R.id.drawerItemAddStorage to intArrayOf(R.drawable.add_icon_white_24dp, R.drawable.ui3d_addstorage, R.drawable.uimodern_addstorage, R.drawable.uilucide_addstorage),
        R.id.drawerItemApktool to intArrayOf(R.drawable.ic_apktool, R.drawable.ui3d_apktool, R.drawable.uimodern_apktool, R.drawable.uilucide_apktool),
        R.id.drawerItemInstalledApps to intArrayOf(R.drawable.ic_apps_white_24dp, R.drawable.ui3d_installedapps, R.drawable.uimodern_installedapps, R.drawable.uilucide_installedapps),
        R.id.drawerItemRunningApps to intArrayOf(R.drawable.ic_running_apps_white_24dp, R.drawable.ui3d_runningapps, R.drawable.uimodern_runningapps, R.drawable.uilucide_runningapps),
        R.id.drawerItemTextEditor to intArrayOf(R.drawable.file_text_icon, R.drawable.ui3d_texteditor, R.drawable.uimodern_texteditor, R.drawable.uilucide_texteditor),
        R.id.drawerItemTerminal to intArrayOf(R.drawable.terminal_icon_white_24dp, R.drawable.ui3d_terminal, R.drawable.uimodern_terminal, R.drawable.uilucide_terminal),
        R.id.drawerItemConnections to intArrayOf(R.drawable.ic_conn_hub, R.drawable.ui3d_connections, R.drawable.uimodern_connections, R.drawable.uilucide_connections),
        R.id.drawerItemRecycleBin to intArrayOf(R.drawable.delete_icon_white_24dp, R.drawable.ui3d_recyclebin, R.drawable.uimodern_recyclebin, R.drawable.uilucide_recyclebin),
    )

    /** Bottom bar button -> its classic icon, 3D icon, Modern icon and Linear icon. */
    private val BAR: Map<Int, IntArray> = mapOf(
        R.id.btnBottomBack to intArrayOf(R.drawable.arrow_back_chevron_white_24dp, R.drawable.ui3d_bar_back, R.drawable.uimodern_bar_back, R.drawable.uilucide_bar_back),
        R.id.btnBottomForward to intArrayOf(R.drawable.arrow_forward_chevron_white_24dp, R.drawable.ui3d_bar_forward, R.drawable.uimodern_bar_forward, R.drawable.uilucide_bar_forward),
        R.id.btnBottomAdd to intArrayOf(R.drawable.add_icon_white_24dp, R.drawable.ui3d_bar_add, R.drawable.uimodern_bar_add, R.drawable.uilucide_bar_add),
        R.id.btnBottomSwap to intArrayOf(R.drawable.ic_mt_swap, R.drawable.ui3d_bar_swap, R.drawable.uimodern_bar_swap, R.drawable.uilucide_bar_swap),
        R.id.btnBottomHome to intArrayOf(R.drawable.home_icon_white_24dp, R.drawable.ui3d_bar_home, R.drawable.uimodern_bar_home, R.drawable.uilucide_bar_home),
    )

    val drawerRows: Set<Int> get() = DRAWER.keys
    val barButtons: Set<Int> get() = BAR.keys

    /** The side bar icon of [rowId] in [style]; null when the row has none. */
    @DrawableRes
    fun drawerIcon(rowId: Int, style: Int): Int? = DRAWER[rowId]?.get(column(style))

    /** The bottom bar icon of [buttonId] in [style]; null when the button has none. */
    @DrawableRes
    fun barIcon(buttonId: Int, style: Int): Int? = BAR[buttonId]?.get(column(style))

    /** Simple draws the classic glyphs (only the badge changes). */
    private fun column(style: Int): Int = when (style) {
        THREE_D, MODERN -> style
        LINEAR -> 3
        else -> CLASSIC
    }

    /** Whether [style] draws monochrome icons the app tints (Linear), with no badge behind. */
    fun isTintedLineStyle(style: Int): Boolean = style == LINEAR

    /** Whether [style] draws the classic glyphs, tinted by the theme. */
    fun usesClassicGlyphs(style: Int): Boolean = style == CLASSIC || style == SIMPLE

    /**
     * The Simple style's badge in the theme's badge [color]: a rounded square (10 dp of 36 dp), a
     * little lighter at the top than at the bottom, with a faint light rim.
     */
    fun simpleBadge(context: Context, @ColorInt color: Int): Drawable {
        val d = context.resources.displayMetrics.density
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(shade(color, 0.14f), shade(color, -0.10f))
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10f * d
            setStroke((1f * d).toInt().coerceAtLeast(1), shade(color, 0.22f))
        }
    }

    /** [color] mixed toward white (t > 0) or black (t < 0). */
    @ColorInt
    fun shade(@ColorInt color: Int, t: Float): Int {
        val target = if (t >= 0) 255 else 0
        val k = kotlin.math.abs(t).coerceIn(0f, 1f)
        fun ch(c: Int) = (c + (target - c) * k).toInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(color), ch(Color.red(color)), ch(Color.green(color)), ch(Color.blue(color)))
    }
}
