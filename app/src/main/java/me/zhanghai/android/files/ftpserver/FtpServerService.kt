/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ftpserver

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.annotation.WorkerThread
import androidx.core.content.ContextCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import me.zhanghai.android.files.compat.mainExecutorCompat
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.WakeWifiLock
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.valueCompat
import java.util.concurrent.Executors

class FtpServerService : Service() {
    private var state = State.STOPPED
        set(value) {
            field = value
            _stateLiveData.value = value
        }

    private lateinit var wakeWifiLock: WakeWifiLock

    private lateinit var notification: FtpServerNotification

    private val executorService = Executors.newSingleThreadExecutor()

    private var server: FtpServer? = null

    override fun onCreate() {
        super.onCreate()

        wakeWifiLock = WakeWifiLock(FtpServerService::class.java.simpleName)
        notification = FtpServerNotification(this)
        executeStart()
    }

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        super.onDestroy()

        executeStop()
        executorService.shutdown()
    }

    private fun executeStart() {
        if (state == State.STARTING || state == State.RUNNING) {
            return
        }
        wakeWifiLock.isAcquired = true
        notification.startForeground()
        state = State.STARTING
        executorService.execute { doStart() }
    }

    private fun onStartError(exception: Exception) {
        state = State.STOPPED
        showToast(exception.toString())
        notification.stopForeground()
        wakeWifiLock.isAcquired = false
        stopSelf()
    }

    private fun executeStop() {
        if (state == State.STOPPING || state == State.STOPPED) {
            return
        }
        state = State.STOPPING
        executorService.execute { doStop() }
        notification.stopForeground()
        wakeWifiLock.isAcquired = false
    }

    @WorkerThread
    private fun postState(state: State) {
        mainExecutorCompat.execute { this.state = state }
    }

    @WorkerThread
    private fun doStart() {
        if (server != null) {
            return
        }
        val temporary = Settings.FTP_SERVER_TEMPORARY_CREDENTIALS.valueCompat
        val isAnonymous = Settings.FTP_SERVER_ANONYMOUS_LOGIN.valueCompat && !temporary
        val username: String
        val password: String?
        if (temporary) {
            // Never saved: they die with the server, so a QR shown once cannot be reused later.
            username = "om" + generateRandomPassword(4).lowercase()
            password = generateRandomPassword(12)
            _temporaryCredentials = username to password
            if (me.zhanghai.android.files.BuildConfig.DEBUG) {
                android.util.Log.d("OMFtp", "Temporary credentials user=$username")
            }
        } else if (isAnonymous) {
            username = USERNAME_ANONYMOUS
            password = null
        } else {
            val configuredUsername = Settings.FTP_SERVER_USERNAME.valueCompat.trim()
            username = if (configuredUsername.isNotEmpty()) configuredUsername else "admin"
            var configuredPassword = Settings.FTP_SERVER_PASSWORD.valueCompat
            if (configuredPassword.isEmpty()) {
                configuredPassword = generateRandomPassword()
                Settings.FTP_SERVER_PASSWORD.putValue(configuredPassword)
            }
            password = configuredPassword
        }
        val port = Settings.FTP_SERVER_PORT.valueCompat
        val homeDirectory = Settings.FTP_SERVER_HOME_DIRECTORY.valueCompat
        val writable = Settings.FTP_SERVER_WRITABLE.valueCompat && !isAnonymous
        val server = FtpServer(username, password, port, homeDirectory, writable)
        this.server = server
        try {
            server.start()
        } catch (e: Exception) {
            e.printStackTrace()
            this.server = null
            _temporaryCredentials = null
            mainExecutorCompat.execute { onStartError(e) }
            return
        }
        postState(State.RUNNING)
    }

    @WorkerThread
    private fun doStop() {
        val server = server ?: return
        server.stop()
        this.server = null
        _temporaryCredentials = null
        postState(State.STOPPED)
    }

    companion object {
        const val USERNAME_ANONYMOUS = "anonymous"

        @Volatile
        private var _temporaryCredentials: Pair<String, String>? = null

        /** User and password of the running server when it uses temporary credentials. */
        val temporaryCredentials: Pair<String, String>?
            get() = _temporaryCredentials

        private val PASSWORD_CHARS = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray()

        fun generateRandomPassword(length: Int = 8): String {
            val random = java.security.SecureRandom()
            val chars = CharArray(length)
            for (i in 0 until length) {
                chars[i] = PASSWORD_CHARS[random.nextInt(PASSWORD_CHARS.size)]
            }
            return String(chars)
        }

        private val _stateLiveData = MutableLiveData(State.STOPPED)
        val stateLiveData: LiveData<State>
            get() = _stateLiveData

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, FtpServerService::class.java)
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FtpServerService::class.java))
        }

        fun toggle(context: Context) {
            when (val state = _stateLiveData.valueCompat) {
                State.STARTING, State.STOPPING -> {}
                State.RUNNING -> stop(context)
                State.STOPPED -> start(context)
                else -> throw AssertionError(state)
            }
        }
    }

    enum class State {
        STARTING,
        RUNNING,
        STOPPING,
        STOPPED
    }
}
