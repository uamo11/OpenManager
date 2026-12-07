/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import androidx.appcompat.widget.Toolbar
import com.google.android.material.color.MaterialColors

/**
 * Tints a back arrow drawn white in the layout with the color the toolbar's own icons (search,
 * overflow) use, so it stays visible on a light Material 3 toolbar (默默's report: the DEX
 * editor's arrow was white on white).
 */
fun Toolbar.tintNavigationIconLikeActions() {
    val color = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorControlNormal)
    navigationIcon = navigationIcon?.mutate()?.apply { setTint(color) }
}
