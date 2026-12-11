/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.annotation.SuppressLint
import android.app.PendingIntent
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

val vaultImportNotificationTemplate =
    NotificationTemplate(
        NotificationChannelTemplate(
            "vault_import",
            R.string.om_vault_import_channel,
            NotificationManagerCompat.IMPORTANCE_LOW,
            showBadge = false
        ),
        colorRes = R.color.color_primary,
        smallIcon = R.drawable.notification_icon,
        contentTitleRes = R.string.om_vault_import_notification_title,
        ongoing = true,
        onlyAlertOnce = true,
        category = NotificationCompat.CATEGORY_PROGRESS,
        priority = NotificationCompat.PRIORITY_LOW
    )

/**
 * Keeps the app alive while [VaultImports] imports videos with the vault screen closed: a
 * notification with the progress (never file names) and Cancel; a tap opens the vault, which asks
 * for the password again.
 */
class VaultImportService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> VaultImports.cancel()
            ACTION_STOP -> {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            else -> {
                if (!VaultImports.isRunning) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                val notification = builder(this, VaultImports.progress).build()
                try {
                    ServiceCompat.startForeground(
                        this, NotificationIds.VAULT_IMPORT, notification,
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                        } else {
                            0
                        }
                    )
                } catch (e: Exception) {
                    // Not allowed right now (rare): the import still runs while the app lives.
                    e.printStackTrace()
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val ACTION_STOP = "me.zhanghai.android.files.vault.action.STOP_IMPORT"
        private const val ACTION_CANCEL = "me.zhanghai.android.files.vault.action.CANCEL_IMPORT"

        fun start(context: Context) {
            val intent = Intent(context, VaultImportService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { it.printStackTrace() }
        }

        @SuppressLint("MissingPermission")
        fun progress(context: Context, progress: VaultImports.Progress) {
            runCatching {
                NotificationManagerCompat.from(context)
                    .notify(NotificationIds.VAULT_IMPORT, builder(context, progress).build())
            }
        }

        /** Stops; with [result] (nobody saw it end), says how it went in a notification. */
        @SuppressLint("MissingPermission")
        fun finished(context: Context, result: VaultImporter.Result?) {
            val intent = Intent(context, VaultImportService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
            runCatching { NotificationManagerCompat.from(context).cancel(NotificationIds.VAULT_IMPORT) }
            if (result == null) return
            val notification = NotificationCompat.Builder(context, vaultImportNotificationTemplate.channelTemplate.id)
                .setSmallIcon(R.drawable.notification_icon)
                .setColor(ContextCompat.getColor(context, R.color.color_primary))
                .setContentTitle(context.getString(R.string.om_vault_title))
                .setContentText(VaultImports.doneText(context, result))
                .setStyle(NotificationCompat.BigTextStyle().bigText(VaultImports.doneText(context, result)))
                .setContentIntent(openVault(context))
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .build()
            runCatching { NotificationManagerCompat.from(context).notify(NotificationIds.VAULT_IMPORT_DONE, notification) }
        }

        fun cancelDone(context: Context) {
            runCatching { NotificationManagerCompat.from(context).cancel(NotificationIds.VAULT_IMPORT_DONE) }
        }

        private fun openVault(context: Context): PendingIntent =
            PendingIntent.getActivity(
                context, NotificationIds.VAULT_IMPORT,
                Intent(context, VaultActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        private fun builder(context: Context, progress: VaultImports.Progress?): NotificationCompat.Builder {
            val cancel = PendingIntent.getService(
                context, 1, Intent(context, VaultImportService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val percent = progress?.let(VaultImports::percent) ?: -1
            return vaultImportNotificationTemplate.createBuilder(context)
                .setContentText(progress?.let { VaultImports.describe(context, it) })
                .setProgress(100, percent.coerceAtLeast(0), percent < 0)
                .setContentIntent(openVault(context))
                .addAction(0, context.getString(android.R.string.cancel), cancel)
        }
    }
}
