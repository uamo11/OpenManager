/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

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

    /** Side bar row -> its classic icon, 3D icon and Modern icon. */
    private val DRAWER: Map<Int, IntArray> = mapOf(
        R.id.drawerItemRoot to intArrayOf(R.drawable.device_icon_white_24dp, R.drawable.ui3d_root, R.drawable.uimodern_root),
        R.id.drawerItemInternal to intArrayOf(R.drawable.sd_card_icon_white_24dp, R.drawable.ui3d_internal, R.drawable.uimodern_internal),
        R.id.drawerItemDownloads to intArrayOf(R.drawable.download_icon_white_24dp, R.drawable.ui3d_downloads, R.drawable.uimodern_downloads),
        R.id.drawerItemAndroidData to intArrayOf(R.drawable.directory_icon_white_24dp, R.drawable.ui3d_androiddata, R.drawable.uimodern_androiddata),
        R.id.drawerItemAddStorage to intArrayOf(R.drawable.add_icon_white_24dp, R.drawable.ui3d_addstorage, R.drawable.uimodern_addstorage),
        R.id.drawerItemApktool to intArrayOf(R.drawable.ic_apktool, R.drawable.ui3d_apktool, R.drawable.uimodern_apktool),
        R.id.drawerItemInstalledApps to intArrayOf(R.drawable.ic_apps_white_24dp, R.drawable.ui3d_installedapps, R.drawable.uimodern_installedapps),
        R.id.drawerItemRunningApps to intArrayOf(R.drawable.ic_running_apps_white_24dp, R.drawable.ui3d_runningapps, R.drawable.uimodern_runningapps),
        R.id.drawerItemTextEditor to intArrayOf(R.drawable.file_text_icon, R.drawable.ui3d_texteditor, R.drawable.uimodern_texteditor),
        R.id.drawerItemTerminal to intArrayOf(R.drawable.terminal_icon_white_24dp, R.drawable.ui3d_terminal, R.drawable.uimodern_terminal),
        R.id.drawerItemConnections to intArrayOf(R.drawable.ic_conn_hub, R.drawable.ui3d_connections, R.drawable.uimodern_connections),
        R.id.drawerItemRecycleBin to intArrayOf(R.drawable.delete_icon_white_24dp, R.drawable.ui3d_recyclebin, R.drawable.uimodern_recyclebin),
    )

    /** Bottom bar button -> its classic icon, 3D icon and Modern icon. */
    private val BAR: Map<Int, IntArray> = mapOf(
        R.id.btnBottomBack to intArrayOf(R.drawable.arrow_back_chevron_white_24dp, R.drawable.ui3d_bar_back, R.drawable.uimodern_bar_back),
        R.id.btnBottomForward to intArrayOf(R.drawable.arrow_forward_chevron_white_24dp, R.drawable.ui3d_bar_forward, R.drawable.uimodern_bar_forward),
        R.id.btnBottomAdd to intArrayOf(R.drawable.add_icon_white_24dp, R.drawable.ui3d_bar_add, R.drawable.uimodern_bar_add),
        R.id.btnBottomSwap to intArrayOf(R.drawable.ic_mt_swap, R.drawable.ui3d_bar_swap, R.drawable.uimodern_bar_swap),
        R.id.btnBottomHome to intArrayOf(R.drawable.home_icon_white_24dp, R.drawable.ui3d_bar_home, R.drawable.uimodern_bar_home),
    )

    val drawerRows: Set<Int> get() = DRAWER.keys
    val barButtons: Set<Int> get() = BAR.keys

    /** The side bar icon of [rowId] in [style]; null when the row has none. */
    @DrawableRes
    fun drawerIcon(rowId: Int, style: Int): Int? = DRAWER[rowId]?.get(style.coerceIn(CLASSIC, MODERN))

    /** The bottom bar icon of [buttonId] in [style]; null when the button has none. */
    @DrawableRes
    fun barIcon(buttonId: Int, style: Int): Int? = BAR[buttonId]?.get(style.coerceIn(CLASSIC, MODERN))
}
