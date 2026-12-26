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
import java8.nio.file.Paths
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.filelist.OpenFileActivity
import java.io.File
import java.util.Locale

/**
 * Opens what a tool of the terminal asks for: pages in the phone's browser (to sign in, mostly), and
 * in the app the files and folders it makes. Its `xdg-open` leaves the address or the path in a
 * folder that is watched here.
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
                if (url == null) return
                if (isWebAddress(url)) {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    Handler(Looper.getMainLooper()).post { start(app, intent) }
                } else {
                    val result = sharedFile(url) ?: return
                    Handler(Looper.getMainLooper()).post { start(app, viewIntent(result)) }
                }
            }
        }.also { it.startWatching() }
        watched = dir
    }

    internal fun isWebAddress(url: String): Boolean =
        (url.startsWith("https://") || url.startsWith("http://")) && url.none { it.isISOControl() || it.isWhitespace() }

    /**
     * The file or folder of [path] if it is in the shared storage. Never an app: installing one is
     * something the user starts.
     */
    internal fun sharedFile(path: String, storage: String = STORAGE): File? {
        if (!path.startsWith("/") || path.any { it.isISOControl() }) return null
        val file = runCatching {
            File(if (path == "/sdcard" || path.startsWith("/sdcard/")) storage + path.removePrefix("/sdcard") else path).canonicalFile
        }.getOrNull() ?: return null
        if (!file.path.startsWith("/storage/") && !file.startsWith(File(storage))) return null
        if (file.extension.lowercase(Locale.ROOT) in PACKAGES) return null
        return file.takeIf { it.isDirectory || it.isFile }
    }

    private fun viewIntent(file: File): Intent {
        val path = Paths.get(file.path)
        return if (file.isDirectory) FileListActivity.createViewIntent(path)
        else OpenFileActivity.createIntent(path, MimeType.guessFromPath(file.path), isInApp = true)
    }

    private fun start(context: Context, intent: Intent) {
        runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Log.w("OMLinux", "Could not open it: $it") }
    }

    private const val STORAGE = "/storage/emulated/0"
    private val PACKAGES = setOf("apk", "apks", "apkm", "xapk")
}
