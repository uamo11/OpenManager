/*
 * Copyright (c) 2021 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.root

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import androidx.annotation.Keep
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.provider.remote.IRemoteFileService
import me.zhanghai.android.files.provider.remote.RemoteFileServiceInterface
import me.zhanghai.android.files.provider.remote.RemoteFileSystemException
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuApiConstants

object ShizukuFileServiceLauncher {
    private const val TAG = "ShizukuFileService"

    /**
     * What Shizuku itself gives the service to start. Giving up earlier removes the service while
     * it starts, so that a slow phone would never get there (#51).
     */
    private const val START_TIMEOUT_MILLIS = 30 * 1000L

    /** Showing one folder asks for the service several times: only the first one waits in vain. */
    private const val RETRY_AFTER_TIMEOUT_MILLIS = 10 * 1000L
    private var lastTimeoutMillis = -RETRY_AFTER_TIMEOUT_MILLIS

    private const val TIMEOUT_MESSAGE =
        "Shizuku did not start the file service of OpenManager in ${START_TIMEOUT_MILLIS / 1000} s"

    /** Where Shizuku works, its service starts in one or two seconds. */
    private const val COMMAND_DELAY_MILLIS = 6 * 1000L

    private const val COMMAND_TIMEOUT_MILLIS = 20 * 1000L

    /** Shizuku did not start the service and the command did: next time it goes first. */
    private var isCommandNeeded = false

    private val lock = Any()

    /** Why the service didn't start the last time, null if it did. */
    @Volatile
    var lastError: RemoteFileSystemException? = null
        private set

    fun isAvailable(): Boolean = ShizukuManager.isAvailable()

    @Throws(RemoteFileSystemException::class)
    fun launchService(): IRemoteFileService {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            // Shizuku answers on this thread: waiting here for it would only end by timeout, with
            // everyone else that needs the service waiting as well.
            throw RemoteFileSystemException("Shizuku service can't be started from the main thread")
        }
        return try {
            startService().also { lastError = null }
        } catch (e: RemoteFileSystemException) {
            lastError = e
            throw e
        }
    }

    @Throws(RemoteFileSystemException::class)
    private fun startService(): IRemoteFileService {
        synchronized(lock) {
            if (!isAvailable()) {
                throw RemoteFileSystemException("Shizuku isn't available")
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                throw RemoteFileSystemException("Shizuku permission isn't granted")
            }
            if (SystemClock.elapsedRealtime() - lastTimeoutMillis < RETRY_AFTER_TIMEOUT_MILLIS) {
                throw RemoteFileSystemException(TIMEOUT_MESSAGE)
            }
            return try {
                runBlocking { startWithEither() }
            } catch (e: InterruptedException) {
                throw RemoteFileSystemException(e)
            }
        }
    }

    /**
     * Asks Shizuku for the service and, if it takes too long, also starts it with a command: on some
     * phones Shizuku never gets to hand the service over (#51). The first one to answer is used.
     */
    @Throws(RemoteFileSystemException::class)
    private suspend fun startWithEither(): IRemoteFileService = coroutineScope {
        if (isCommandNeeded) {
            startWithCommand().onSuccess { return@coroutineScope it }
            isCommandNeeded = false
        }
        try {
            val binding = async { runCatching { withTimeout(START_TIMEOUT_MILLIS) { bindUserService() } } }
            withTimeoutOrNull(COMMAND_DELAY_MILLIS) { binding.await() }
                ?.onSuccess { return@coroutineScope it }
            val command = async { startWithCommand() }
            val (first, other) = select {
                binding.onAwait { it to command }
                command.onAwait { it to binding }
            }
            first.onSuccess {
                isCommandNeeded = other === binding
                return@coroutineScope it
            }
            other.await().onSuccess {
                isCommandNeeded = other === command
                return@coroutineScope it
            }
            lastTimeoutMillis = SystemClock.elapsedRealtime()
            val bindingError = binding.await().exceptionOrNull()
            val message = if (bindingError is RemoteFileSystemException) {
                bindingError.message
            } else {
                TIMEOUT_MESSAGE
            }
            throw RemoteFileSystemException(
                "$message. ${command.await().exceptionOrNull()?.message}", bindingError
            )
        } finally {
            // The one that lost is not needed: cancelling it ends its process.
            coroutineContext.cancelChildren()
        }
    }

    private suspend fun startWithCommand(): Result<IRemoteFileService> = runCatching {
        runInterruptible(Dispatchers.IO) { ShellFileServiceStarter.start(COMMAND_TIMEOUT_MILLIS) }
    }

    private suspend fun bindUserService(): IRemoteFileService =
        suspendCancellableCoroutine { continuation ->
            val serviceArgs = Shizuku.UserServiceArgs(
                ComponentName(application, ShizukuFileServiceInterface::class.java)
            )
                .debuggable(BuildConfig.DEBUG)
                .daemon(false)
                .processNameSuffix("shizuku")
                .version(BuildConfig.VERSION_CODE)
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    // It's called again if the service is restarted.
                    if (continuation.isActive) {
                        continuation.resume(IRemoteFileService.Stub.asInterface(service))
                    }
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    fail("Shizuku service disconnected")
                }

                override fun onBindingDied(name: ComponentName) {
                    fail("Shizuku binding died")
                }

                override fun onNullBinding(name: ComponentName) {
                    fail("Shizuku binding is null")
                }

                private fun fail(message: String) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(RemoteFileSystemException(message))
                    }
                }
            }
            Shizuku.bindUserService(serviceArgs, connection)
            continuation.invokeOnCancellation {
                // An error that gets out of here closes the app, and some Shizuku refuse to end the
                // service: "conn or args is null" (#87). Forgetting it is enough then.
                runCatching { Shizuku.unbindUserService(serviceArgs, connection, true) }
                    .recoverCatching { Shizuku.unbindUserService(serviceArgs, connection, false) }
                    .onFailure { Log.w(TAG, "Shizuku does not end the service", it) }
            }
        }
}

@Keep
class ShizukuFileServiceInterface : RemoteFileServiceInterface {

    constructor() : super() {
        initService()
    }

    constructor(context: Context) : super() {
        initService()
    }

    private fun initService() {
        try {
            RootFileService.main()
        } catch (e: Throwable) {
            e.printStackTrace()
        }
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        // Let super call data.enforceInterface() exactly once.
        if (super.onTransact(code, data, reply, flags)) {
            return true
        }
        return if (code == TRANSACTION_destroy) {
            destroy()
            true
        } else {
            false
        }
    }

    private fun destroy() {
        exitProcess(0)
    }

    companion object {
        @Suppress("ConstPropertyName")
        @SuppressLint("RestrictedApi")
        private const val TRANSACTION_destroy = ShizukuApiConstants.USER_SERVICE_TRANSACTION_destroy
    }
}
