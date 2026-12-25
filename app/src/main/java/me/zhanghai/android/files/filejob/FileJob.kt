/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import me.zhanghai.android.files.util.showToast
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.Random

abstract class FileJob {
    val id = Random().nextInt()

    internal lateinit var service: FileJobService
        private set

    fun runOn(service: FileJobService) {
        this.service = service
        var failed = false
        var canceled = false
        try {
            run()
        } catch (e: Throwable) {
            // An Error (out of memory) also ends here: the job failed, it did not finish well.
            e.printStackTrace()
            if (isCancellation(e)) {
                canceled = true
            } else {
                failed = true
                val logFile = me.zhanghai.android.files.app.CrashHandler.logHandledException(e, "FileJob")
                val msg = if (logFile != null) {
                    "${e.localizedMessage ?: e.javaClass.simpleName}\nLog: ${logFile.absolutePath}"
                } else {
                    e.toString()
                }
                service.showToast(msg)
            }
        } finally {
            service.notificationManager.cancel(id)
            FileJobProgress.finish(id, failed)
            if (!canceled) me.zhanghai.android.files.util.Haptics.jobFinished(service, failed)
        }
    }

    @Throws(IOException::class)
    protected abstract fun run()

    companion object {
        /** Cancelled by the user. A server that stopped answering is not: Java only shares the class. */
        internal fun isCancellation(e: Throwable): Boolean =
            e is InterruptedIOException && e !is SocketTimeoutException
    }
}
