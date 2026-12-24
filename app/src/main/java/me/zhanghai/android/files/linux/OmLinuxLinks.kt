/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.linux

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File

/**
 * Opens in the phone's browser the pages that a tool of the terminal asks for (to sign in, mostly):
 * its `xdg-open` leaves the address in a folder that is watched here.
 */
internal object OmLinuxLinks {
    private const val PREFIX = "url."
    private const val MAX_LENGTH = 16_000

    // Must be strongly referenced or it stops delivering events once collected.
    private var observer: FileObserver? = null
    private var watched: File? = null

    @Synchronized
    fun start(context: Context) {
        val app = context.applicationContext
        val dir = File(OmLinux.dir(app), "open").apply { mkdirs() }
        // The folder is deleted with the last tool: its observer ends with it.
        if (observer != null && watched == dir && File(dir, ".watched").isFile) return
        observer?.stopWatching()
        dir.listFiles()?.forEach { it.delete() }
        File(dir, ".watched").createNewFile()
        @Suppress("DEPRECATION")
        observer = object : FileObserver(dir.path, MOVED_TO) {
            override fun onEvent(event: Int, path: String?) {
                if (path == null || !path.startsWith(PREFIX)) return
                val file = File(dir, path)
                val url = runCatching { file.takeIf { it.length() <= MAX_LENGTH }?.readText()?.trim() }.getOrNull()
                file.delete()
                if (url != null && isWebAddress(url)) Handler(Looper.getMainLooper()).post { open(app, url) }
            }
        }.also { it.startWatching() }
        watched = dir
    }

    internal fun isWebAddress(url: String): Boolean =
        (url.startsWith("https://") || url.startsWith("http://")) && url.none { it.isISOControl() || it.isWhitespace() }

    private fun open(context: Context, url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Log.w("OMLinux", "Could not open the browser: $it") }
    }
}
