/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.linux

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.NotificationIds
import me.zhanghai.android.files.util.NotificationChannelTemplate
import me.zhanghai.android.files.util.NotificationTemplate

val toolInstallNotificationTemplate = NotificationTemplate(
    NotificationChannelTemplate(
        "tool_install", R.string.om_tool_channel, NotificationManagerCompat.IMPORTANCE_LOW, showBadge = false
    ),
    colorRes = R.color.color_primary,
    smallIcon = R.drawable.notification_icon,
    contentTitleRes = R.string.om_tool_channel,
    ongoing = true,
    onlyAlertOnce = true,
    category = NotificationCompat.CATEGORY_PROGRESS,
    priority = NotificationCompat.PRIORITY_LOW
)

/** Holds the notification while [OmTools] installs: phones cut the network of an app in the background. */
class OmToolInstallService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = builder(this, intent?.getStringExtra(EXTRA_NAME).orEmpty(), OmTools.Progress("")).build()
        try {
            // Also before stopping: Android demands it of a service started as foreground.
            ServiceCompat.startForeground(
                this, NotificationIds.TOOL_INSTALL, notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            )
        } catch (e: Exception) {
            // Not allowed right now: the installation goes on, only less protected.
            e.printStackTrace()
            stopSelf()
        }
        if (intent?.action == ACTION_STOP) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val ACTION_STOP = "me.zhanghai.android.files.linux.action.STOP_INSTALL"
        private const val EXTRA_NAME = "name"

        fun start(context: Context, name: String) {
            val intent = Intent(context, OmToolInstallService::class.java).putExtra(EXTRA_NAME, name)
            runCatching { ContextCompat.startForegroundService(context, intent) }.onFailure { it.printStackTrace() }
        }

        fun stop(context: Context) {
            val intent = Intent(context, OmToolInstallService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }

        @SuppressLint("MissingPermission")
        internal fun progress(context: Context, name: String, progress: OmTools.Progress) {
            runCatching {
                NotificationManagerCompat.from(context)
                    .notify(NotificationIds.TOOL_INSTALL, builder(context, name, progress).build())
            }
        }

        private fun builder(context: Context, name: String, progress: OmTools.Progress): NotificationCompat.Builder =
            toolInstallNotificationTemplate.createBuilder(context)
                .setContentTitle(name)
                .setContentText(progress.step)
                .setProgress(100, progress.percent.coerceAtLeast(0), progress.percent < 0)
    }
}
