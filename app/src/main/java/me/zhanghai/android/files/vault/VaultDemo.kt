/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.content.Context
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

    fun importFile(
        context: Context,
        password: String,
        path: String,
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
                    importer.importAll(listOf(Uri.fromFile(File(path))), true) { _, step ->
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
                    "import file=${File(path).name} imported=${result.imported} failed=${result.failed} saved=${result.savedBytes} " +
                        "notDeleted=${result.originalsNotDeleted} hwHevc=${VaultImporter.hasHardwareHevcEncoder} " +
                        "anyHevc=${VaultImporter.hasAnyHevcEncoder}"
                )
            } catch (t: Throwable) {
                Log.e(TAG, "import failed", t)
            }
        }.start()
    }
}
