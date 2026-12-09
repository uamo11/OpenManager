/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.file

/**
 * Names of Android's framework attributes (0x01xxxxxx, staged ones included), from android_attrs.txt next to this class
 * (made by tools/GenAndroidAttrs.java from ARSCLib's framework table; public ids never change).
 * Loading ARSCLib's whole framework for this took over a second.
 */
object FrameworkAttributes {
    private val names: Map<Int, String> by lazy {
        val map = HashMap<Int, String>(2048)
        try {
            FrameworkAttributes::class.java.getResourceAsStream("android_attrs.txt")?.bufferedReader()?.useLines { lines ->
                for (line in lines) {
                    val space = line.indexOf(' ')
                    if (space <= 0) continue
                    val id = line.substring(0, space).toLongOrNull(16)?.toInt() ?: continue
                    map[id] = line.substring(space + 1).trim()
                }
            }
        } catch (_: Exception) {
        }
        map
    }

    fun name(resId: Int): String? = names[resId]
}
