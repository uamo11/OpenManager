/*
 * Copyright (c) 2023 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ftpserver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.RuntimeBroadcastReceiver
import me.zhanghai.android.files.util.getLocalAddress
import me.zhanghai.android.files.util.valueCompat
import java.net.InetAddress

object FtpServerUrl {
    fun getUrl(): String? = buildUrl(withPassword = false)

    /**
     * The URL with the password in it (ftp://user:pass@host:port/), for the QR code: file
     * managers that scan it log in at once. Null without a local address.
     */
    fun getUrlWithPassword(): String? = buildUrl(withPassword = true)

    /** User and password the server accepts now (null when anonymous). */
    fun credentials(): Pair<String, String>? {
        FtpServerService.temporaryCredentials?.let { return it }
        if (Settings.FTP_SERVER_TEMPORARY_CREDENTIALS.valueCompat ||
            Settings.FTP_SERVER_ANONYMOUS_LOGIN.valueCompat) {
            return null
        }
        val username = Settings.FTP_SERVER_USERNAME.valueCompat.trim().ifEmpty { "admin" }
        return username to Settings.FTP_SERVER_PASSWORD.valueCompat
    }

    private fun buildUrl(withPassword: Boolean): String? {
        val localAddress = InetAddress::class.getLocalAddress() ?: return null
        val credentials = credentials()
        val userInfo = when {
            credentials == null -> ""
            withPassword && credentials.second.isNotEmpty() ->
                "${encode(credentials.first)}:${encode(credentials.second)}@"
            else -> "${encode(credentials.first)}@"
        }
        val host = localAddress.hostAddress
        val port = Settings.FTP_SERVER_PORT.valueCompat
        return "ftp://$userInfo$host:$port/"
    }

    private fun encode(part: String): String =
        java.net.URLEncoder.encode(part, "UTF-8").replace("+", "%20")

    fun createChangeReceiver(context: Context, onChange: () -> Unit): RuntimeBroadcastReceiver =
        RuntimeBroadcastReceiver(
            IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION), object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    onChange()
                }
            }, context
        )
}
