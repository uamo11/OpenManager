/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import me.zhanghai.android.files.BuildConfig
import java.io.File

/**
 * Debug builds only (E2E): sets a vault up and imports a file without the system picker, which
 * the emulator test cannot drive. Logs `OMVaultE2E`.
 */
object VaultDemo {
    private const val TAG = "OMVaultE2E"

    fun setup(context: Context, password: String, code: String?) {
        if (!BuildConfig.DEBUG) return
        val app = context.applicationContext
        Thread {
            try {
                VaultSession.lock()
                if (VaultConfig.isSetUp(app)) VaultConfig.deleteVault(app)
                val result = VaultSession.create(app, VaultConfig.newDir(app), password.toByteArray())
                if (result == OmVaultNative.Code.OK) {
                    VaultConfig.setAuthMode(app, VaultConfig.AuthMode.PASSWORD)
                    val edit = VaultConfig.prefs(app).edit().putBoolean(VaultConfig.KEY_ENABLED, true)
                    VaultConfig.Entry.entries.forEach { edit.putBoolean(it.key, true) }
                    edit.commit()
                    if (!code.isNullOrEmpty()) VaultConfig.setCode(app, code)
                }
                VaultSession.lock()
                Log.i(TAG, "setup code=$result dir=${VaultConfig.dir(app)}")
            } catch (t: Throwable) {
                Log.e(TAG, "setup code=-1 failed ${t.javaClass.simpleName}: ${t.message}", t)
            }
        }.start()
    }

    /** [paths]: one video, or several separated by commas. */
    fun importFile(
        context: Context,
        password: String,
        paths: String,
        forceHevc: Boolean,
        smoothBelow: Int = 0,
        skipAfterMs: Int = 0
    ) {
        if (!BuildConfig.DEBUG) return
        val app = context.applicationContext
        Thread {
            try {
                val unlocked = VaultSession.unlock(app, password.toByteArray())
                if (unlocked != OmVaultNative.Code.OK) {
                    Log.i(TAG, "import unlock=$unlocked")
                    return@Thread
                }
                VaultImporter.forceSoftwareHevc = forceHevc
                if (smoothBelow > 0) {
                    // E2E: as if the decoder only kept up below that short side (emulator: none in hardware).
                    VaultImporter.forceSmoothCheck = VaultSmoothProfile.DecoderCheck { _, w, h, _, _ ->
                        minOf(w, h) < smoothBelow
                    }
                }
                VaultSession.jobStarted()
                val result = try {
                    val importer = VaultImporter(app)
                    // E2E: the "Skip" button, pressed this long after the re-encode started.
                    var reencodeStarted = 0L
                    importer.importAll(paths.split(',').map { Uri.fromFile(File(it)) }, true) { _, step ->
                        val reencoding = step is VaultImporter.Step.Smoothing || step is VaultImporter.Step.Compressing
                        if (skipAfterMs > 0 && reencoding) {
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (reencodeStarted == 0L) reencodeStarted = now
                            if (now - reencodeStarted >= skipAfterMs) importer.skipCurrent.set(true)
                        }
                    }
                } finally {
                    VaultImporter.forceSoftwareHevc = false
                    VaultImporter.forceSmoothCheck = null
                    VaultSession.jobEnded()
                }
                VaultSession.lock()
                Log.i(
                    TAG,
                    "import file=${File(paths).name} imported=${result.imported} failed=${result.failed} saved=${result.savedBytes} " +
                        "notDeleted=${result.originalsNotDeleted} hwHevc=${VaultImporter.hasHardwareHevcEncoder} " +
                        "anyHevc=${VaultImporter.hasAnyHevcEncoder}"
                )
            } catch (t: Throwable) {
                Log.e(TAG, "import failed", t)
            }
        }.start()
    }

    /**
     * E2E (owner, 3.5.3): imports [path] (a clip black for its first 58 s, with a key frame only at
     * the start; vertical since 3.5.4) and logs how bright and how big its thumbnail is; then makes it look like a video of an older
     * vault (black thumbnail, no rule, its size before the rotation) and takes its thumbnail again
     * as the vault list does.
     */
    fun thumbCheck(context: Context, password: String, path: String) {
        if (!BuildConfig.DEBUG) return
        val app = context.applicationContext
        Thread {
            try {
                val unlocked = VaultSession.unlock(app, password.toByteArray())
                if (unlocked != OmVaultNative.Code.OK) {
                    Log.i(TAG, "thumb unlock=$unlocked")
                    return@Thread
                }
                VaultSession.jobStarted()
                try {
                    val dir = VaultConfig.dir(app)
                    val before = dir.list()?.toSet().orEmpty()
                    val result = VaultImporter(app).importAll(listOf(Uri.fromFile(File(path))), true) { _, _ -> }
                    val file = dir.listFiles { f -> f.name.endsWith(".om4") && f.name !in before }?.firstOrNull()
                    if (file == null) {
                        Log.i(TAG, "thumb imported=${result.imported} failed=${result.failed} file=none")
                        return@Thread
                    }
                    val imported = brightPercent(file)
                    val black = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
                    black.eraseColor(android.graphics.Color.BLACK)
                    val blackJpeg = java.io.ByteArrayOutputStream().also {
                        black.compress(Bitmap.CompressFormat.JPEG, 82, it)
                    }.toByteArray()
                    black.recycle()
                    val room = VaultSession.thumbRoom(file)
                    val rewrite = VaultSession.rewriteThumb(file, blackJpeg)
                    val meta = VaultSession.open(file).let { ref -> try { ref.meta } finally { ref.close() } }
                    VaultSession.rewriteMeta(file, meta.copy(thumbRule = 0, width = meta.height, height = meta.width).toJson())
                    val old = brightPercent(file)
                    val retaken = VaultImporter.retakeThumbnail(file)
                    val after = brightPercent(file)
                    val rule = VaultSession.open(file).let { ref -> try { ref.meta.thumbRule } finally { ref.close() } }
                    Log.i(
                        TAG,
                        "thumb imported=$imported% importRule=${meta.thumbRule} room=$room rewrite=$rewrite old=$old% " +
                            "retaken=${retaken?.second != null} after=$after% rule=$rule size=${thumbSize(file)} " +
                            "shown=${retaken?.first?.let { "${it.width}x${it.height}" }} " +
                            "outside=${VaultConfig.thumbFile(file).exists()}"
                    )
                } finally {
                    VaultSession.jobEnded()
                    VaultSession.lock()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "thumb failed", t)
            }
        }.start()
    }

    /** The stored thumbnail's width×height. */
    private fun thumbSize(file: File): String {
        val bytes = VaultSession.open(file).let { ref -> try { ref.thumbnail() } finally { ref.close() } } ?: return "none"
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        return "${o.outWidth}x${o.outHeight}"
    }

    /** Share of the stored thumbnail's sampled pixels that are not dark, in percent (-1: none). */
    private fun brightPercent(file: File): Int {
        val bytes = VaultSession.open(file).let { ref -> try { ref.thumbnail() } finally { ref.close() } } ?: return -1
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return -1
        val stepX = (bitmap.width / 16).coerceAtLeast(1)
        val stepY = (bitmap.height / 16).coerceAtLeast(1)
        var bright = 0
        var total = 0
        for (y in 0 until bitmap.height step stepY) {
            for (x in 0 until bitmap.width step stepX) {
                val c = bitmap.getPixel(x, y)
                val luma = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
                if (luma > 32) bright++
                total++
            }
        }
        bitmap.recycle()
        return if (total == 0) -1 else bright * 100 / total
    }
}
