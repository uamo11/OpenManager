/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.linux

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.NotificationIds
import me.zhanghai.android.files.cloud.OmCloudActivity
import me.zhanghai.android.files.extensions.OmStoreActivity
import me.zhanghai.android.files.util.NotificationChannelTemplate
import me.zhanghai.android.files.util.NotificationTemplate
import me.zhanghai.android.files.voices.OmVoices
import me.zhanghai.android.files.voices.OmVoicesActivity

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

/**
 * Keeps the app going while [OmTools] or [OmVoices] download something, with its progress in a
 * notification: phones cut the network of an app in the background. What ends with nobody looking
 * leaves a notification of its own.
 */
class OmToolInstallService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            intent.getStringExtra(EXTRA_KEY)?.let {
                if (it.startsWith(VOICE)) OmVoices.cancel(it.removePrefix(VOICE)) else OmTools.cancel(it)
            }
            if (synchronized(running) { running.isEmpty() }) stopSelf()
            return START_NOT_STICKY
        }
        val key = intent?.getStringExtra(EXTRA_KEY).orEmpty()
        val notification = builder(this, key, intent?.getStringExtra(EXTRA_NAME).orEmpty(), "", -1).build()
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
        if (intent?.action == ACTION_STOP && synchronized(running) { running.isEmpty() }) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val ACTION_STOP = "me.zhanghai.android.files.linux.action.STOP_INSTALL"
        private const val ACTION_CANCEL = "me.zhanghai.android.files.linux.action.CANCEL_INSTALL"
        private const val EXTRA_KEY = "key"
        private const val EXTRA_NAME = "name"
        /** Before the id of a voice in a key: that of a program is the id of its plugin. */
        const val VOICE = "voice:"
        /** The same, of an account of the cloud drives while the user signs in on its website. */
        const val ACCOUNT = "account:"

        /** What is being installed, in order: the notification tells of the first one. */
        private val running = LinkedHashSet<String>()

        fun start(context: Context, key: String, name: String) {
            val isFirst = synchronized(running) {
                running += key
                running.size == 1
            }
            cancelEnded(context, key)
            if (!isFirst) return
            val intent = Intent(context, OmToolInstallService::class.java).putExtra(EXTRA_KEY, key).putExtra(EXTRA_NAME, name)
            runCatching { ContextCompat.startForegroundService(context, intent) }.onFailure { it.printStackTrace() }
        }

        fun stop(context: Context, key: String) {
            val isLast = synchronized(running) { running.remove(key) && running.isEmpty() }
            if (!isLast) return
            val intent = Intent(context, OmToolInstallService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }

        @SuppressLint("MissingPermission")
        internal fun progress(context: Context, key: String, name: String, step: String, percent: Int) {
            if (synchronized(running) { running.firstOrNull() } != key) return
            runCatching {
                NotificationManagerCompat.from(context)
                    .notify(NotificationIds.TOOL_INSTALL, builder(context, key, name, step, percent).build())
            }
        }

        private fun builder(context: Context, key: String, name: String, step: String, percent: Int): NotificationCompat.Builder {
            val cancel = PendingIntent.getService(
                context, 0,
                Intent(context, OmToolInstallService::class.java).setAction(ACTION_CANCEL)
                    // A different address makes it a different one for Android.
                    .setData(Uri.fromParts("om-install", key, null)).putExtra(EXTRA_KEY, key),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return toolInstallNotificationTemplate.createBuilder(context)
                .setContentTitle(name)
                .setContentText(if (percent < 0) step else "$step · $percent%".removePrefix(" · "))
                .setProgress(100, percent.coerceAtLeast(0), percent < 0)
                .setContentIntent(open(context, key))
                .apply {
                    if (!key.startsWith(ACCOUNT)) addAction(R.drawable.close_icon_white_24dp, context.getString(android.R.string.cancel), cancel)
                }
        }

        /** The screen where it is seen how it goes, or what was installed. */
        private fun open(context: Context, key: String): PendingIntent {
            val intent = when {
                key.startsWith(VOICE) -> OmVoicesActivity.createIntent(context)
                // On top of its screen, which is waiting: not another one.
                key.startsWith(ACCOUNT) -> OmCloudActivity.createIntent(context).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                else -> OmStoreActivity.createToolIntent(context, key)
            }
            return PendingIntent.getActivity(
                context, 0, intent.setData(Uri.fromParts("om-install", key, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        /** It ended, well or badly, while the user was doing something else. */
        @SuppressLint("MissingPermission")
        internal fun ended(context: Context, key: String, title: String, text: String) {
            val notification = NotificationCompat.Builder(context, toolInstallNotificationTemplate.channelTemplate.id)
                .setSmallIcon(R.drawable.notification_icon)
                .setColor(ContextCompat.getColor(context, R.color.color_primary))
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open(context, key))
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
            runCatching { NotificationManagerCompat.from(context).notify(key, NotificationIds.TOOL_INSTALL_ENDED, notification) }
        }

        internal fun cancelEnded(context: Context, key: String) {
            runCatching { NotificationManagerCompat.from(context).cancel(key, NotificationIds.TOOL_INSTALL_ENDED) }
        }
    }
}
