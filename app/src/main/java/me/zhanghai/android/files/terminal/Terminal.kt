/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import me.zhanghai.android.files.app.packageManager
import me.zhanghai.android.files.util.startActivitySafe

object Terminal {
    fun open(path: String, context: Context) {
        // From the file panels: always a new tab in that folder, next to the open ones.
        val intent = TerminalActivity.createIntent(context, path)
            .putExtra(TerminalActivity.EXTRA_NEW_TAB, true)
        context.startActivitySafe(intent)
    }
}
