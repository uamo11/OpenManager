/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/**
 * A native handle that may be used from several threads and closed from any of them: closing
 * waits for no one; the handle is freed when its last user is done, and new uses are refused.
 */
class NativeRef(ptr: Long, private val closer: (Long) -> Unit) {
    private var ptr = ptr
    private var users = 0
    private var closing = false

    val isOpen: Boolean
        get() = synchronized(this) { ptr != 0L && !closing }

    /** Runs [block] with the handle, or returns null when it is closed. */
    fun <T> use(block: (Long) -> T): T? {
        val p = synchronized(this) {
            if (ptr == 0L || closing) return null
            users++
            ptr
        }
        try {
            return block(p)
        } finally {
            synchronized(this) {
                users--
                if (closing && users == 0) free()
            }
        }
    }

    fun close() {
        synchronized(this) {
            closing = true
            if (users == 0) free()
        }
    }

    private fun free() {
        if (ptr != 0L) {
            closer(ptr)
            ptr = 0L
        }
    }
}

/** An open `.om4`, read by range (the player) until it or the vault is closed. */
class VaultFileRef internal constructor(handle: Long) {
    private val ref = NativeRef(handle) { OmVaultNative.nativeFileClose(it) }

    val size: Long = OmVaultNative.nativeFileSize(handle)
    val meta: VaultMeta = VaultMeta.parse(OmVaultNative.nativeFileMeta(handle))

    fun thumbnail(): ByteArray? = ref.use { OmVaultNative.nativeFileThumb(it) }

    /** Decrypted bytes from [position]; 0 at the end; < 0 an error code; -[OmVaultNative.Code.IO] once closed. */
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int =
        ref.use { OmVaultNative.nativeRead(it, position, buffer, offset, length) }
            ?: -OmVaultNative.Code.IO

    fun export(dst: File, listener: OmVaultNative.ProgressListener?): Int =
        ref.use { OmVaultNative.nativeExport(it, dst.path, listener) } ?: OmVaultNative.Code.IO

    fun close() {
        ref.close()
        VaultSession.forget(this)
    }

    internal fun closeOnLock() = ref.close()
}

/**
 * The unlocked vault (its master key lives only in Rust memory, wiped when locked). Locks as soon
 * as no vault screen is in the foreground, deferred while an import or export is running.
 */
object VaultSession {
    private var session: NativeRef? = null
    private val openFiles = CopyOnWriteArraySet<VaultFileRef>()
    private val lockListeners = CopyOnWriteArraySet<() -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var startedScreens = 0
    private var runningJobs = 0
    private var lockWhenIdle = false

    /**
     * Every vault screen was left while an import or export kept running: the key stays for that
     * work, but the screens are locked and ask for the password (or fingerprint) again.
     */
    private var hiddenFromScreens = false

    /** Open to the vault's screens. Background work goes on as long as the key is held. */
    val isUnlocked: Boolean
        @Synchronized get() = session?.isOpen == true && !hiddenFromScreens

    private fun cfg(context: Context) = VaultConfig.cfgFile(context).path

    @Synchronized
    private fun adopt(handle: Long): Int {
        if (OmVaultNative.isError(handle)) return (-handle).toInt()
        session?.close()
        session = NativeRef(handle) { OmVaultNative.nativeClose(it) }
        lockWhenIdle = false
        hiddenFromScreens = false
        return OmVaultNative.Code.OK
    }

    /** New vault in [dir] sealed by [secret] (wiped). Slow (Argon2id): not on the main thread. */
    fun create(context: Context, dir: File, secret: ByteArray): Int {
        dir.mkdirs()
        VaultConfig.rememberDir(context, dir)
        val handle = OmVaultNative.nativeCreate(File(dir, ".omk").path, secret, 0, 0)
        if (OmVaultNative.isError(handle)) {
            VaultConfig.prefs(context).edit().remove(VaultConfig.KEY_DIR).apply()
        }
        return adopt(handle)
    }

    /** Slow (Argon2id): not on the main thread. */
    fun unlock(context: Context, secret: ByteArray): Int =
        adopt(OmVaultNative.nativeUnlock(cfg(context), secret))

    fun unlockWithKey(context: Context, masterKey: ByteArray): Int =
        adopt(OmVaultNative.nativeUnlockKey(cfg(context), masterKey))

    /** The master key, for the fingerprint to wrap (wipe it after use). */
    fun masterKey(): ByteArray? = currentSession()?.use { OmVaultNative.nativeMasterKey(it) }

    fun changeSecret(context: Context, secret: ByteArray): Int =
        currentSession()?.use { OmVaultNative.nativeChangeSecret(it, cfg(context), secret) }
            ?: OmVaultNative.Code.WRONG_SECRET

    @Synchronized
    private fun currentSession(): NativeRef? = session

    fun encrypt(src: String, dst: File, meta: String, thumbnail: ByteArray?, listener: OmVaultNative.ProgressListener?): Int =
        currentSession()?.use { OmVaultNative.nativeEncrypt(it, src, dst.path, meta, thumbnail, listener) }
            ?: OmVaultNative.Code.WRONG_SECRET

    fun rewriteMeta(file: File, meta: String): Int =
        currentSession()?.use { OmVaultNative.nativeRewriteMeta(it, file.path, meta) }
            ?: OmVaultNative.Code.WRONG_SECRET

    fun rewriteThumb(file: File, thumb: ByteArray): Int =
        currentSession()?.use { OmVaultNative.nativeRewriteThumb(it, file.path, thumb) }
            ?: OmVaultNative.Code.WRONG_SECRET

    /** Bytes a new thumbnail of [file] may take; 0 when it has none or on an error. */
    fun thumbRoom(file: File): Int =
        (currentSession()?.use { OmVaultNative.nativeThumbRoom(it, file.path) } ?: 0).coerceAtLeast(0)

    /** Opens an `.om4` of this vault, or throws [VaultException]. */
    fun open(file: File): VaultFileRef {
        val handle = currentSession()?.use { OmVaultNative.nativeOpen(it, file.path) }
            ?: throw VaultException(OmVaultNative.Code.WRONG_SECRET)
        if (OmVaultNative.isError(handle)) throw VaultException((-handle).toInt())
        val ref = VaultFileRef(handle)
        openFiles += ref
        if (!isUnlocked) {
            ref.closeOnLock()
            openFiles -= ref
            throw VaultException(OmVaultNative.Code.WRONG_SECRET)
        }
        return ref
    }

    internal fun forget(ref: VaultFileRef) {
        openFiles -= ref
    }

    fun addLockListener(listener: () -> Unit) {
        lockListeners += listener
    }

    fun removeLockListener(listener: () -> Unit) {
        lockListeners -= listener
    }

    /** Locks now: open files and the master key are wiped. */
    fun lock() {
        val old = synchronized(this) {
            lockWhenIdle = false
            hiddenFromScreens = false
            session.also { session = null }
        }
        openFiles.forEach { it.closeOnLock() }
        openFiles.clear()
        old?.close()
        if (me.zhanghai.android.files.BuildConfig.DEBUG && old != null) android.util.Log.i("OMVault", "locked")
        mainHandler.post { lockListeners.forEach { it() } }
    }

    /** The Lock button: now, or for the screens only while an import still needs the key. */
    fun lockScreens() {
        val lockNow = synchronized(this) {
            if (runningJobs > 0) {
                lockWhenIdle = true
                hiddenFromScreens = true
                false
            } else {
                true
            }
        }
        if (lockNow) lock() else mainHandler.post { lockListeners.forEach { it() } }
    }

    @Synchronized
    fun screenStarted() {
        startedScreens++
        lockWhenIdle = false
    }

    /** A vault screen left the foreground; the last one locks (not for a rotation). */
    fun screenStopped(changingConfigurations: Boolean) {
        val lockNow = synchronized(this) {
            startedScreens = (startedScreens - 1).coerceAtLeast(0)
            if (startedScreens > 0 || changingConfigurations) return
            if (runningJobs > 0) {
                lockWhenIdle = true
                hiddenFromScreens = true
                false
            } else {
                true
            }
        }
        if (lockNow) lock()
    }

    @Synchronized
    fun jobStarted() {
        runningJobs++
    }

    fun jobEnded() {
        val lockNow = synchronized(this) {
            runningJobs = (runningJobs - 1).coerceAtLeast(0)
            runningJobs == 0 && startedScreens == 0 && lockWhenIdle
        }
        if (lockNow) lock()
    }
}
