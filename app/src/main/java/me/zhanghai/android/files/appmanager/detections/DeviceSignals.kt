/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.detections

import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaDrm
import android.os.Build
import android.os.UserManager
import java.security.MessageDigest
import java.util.UUID

/** What identifies the device itself, read only: no app can change these without hooks or a ROM. */
object DeviceSignals {

    private val WIDEVINE = UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed")

    /** Apps that run copies of apps in a work profile (separate ANDROID_ID, accounts, storage). */
    val ISOLATION_APPS = listOf(
        "net.typeblog.shelter" to "Shelter",
        "com.oasisfeng.island" to "Island",
        "com.oasisfeng.island.fdroid" to "Insular"
    )

    fun model(): String = "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

    fun fingerprint(): String = Build.FINGERPRINT

    /** OM's own Widevine device ID, hashed (the raw value is never shown); null without Widevine. */
    fun widevineHash(): String? = runCatching {
        if (!MediaDrm.isCryptoSchemeSupported(WIDEVINE)) return null
        val drm = MediaDrm(WIDEVINE)
        try {
            val id = drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
            MessageDigest.getInstance("SHA-256").digest(id).take(8).joinToString("") { "%02x".format(it) }
        } finally {
            if (Build.VERSION.SDK_INT >= 28) drm.close() else @Suppress("DEPRECATION") drm.release()
        }
    }.getOrNull()

    /** "Account {name=user@gmail.com, type=com.google}" lines of dumpsys account, names masked. */
    fun parseAccounts(dumpsys: String): List<String> =
        Regex("Account \\{name=([^,]*), type=([^}]*)\\}").findAll(dumpsys)
            .map { mask(it.groupValues[1].trim()) + " (" + it.groupValues[2].trim() + ")" }
            .distinct().toList()

    fun mask(name: String): String {
        val at = name.indexOf('@')
        val user = if (at > 0) name.substring(0, at) else name
        val shown = user.take(2)
        return shown + "•".repeat((user.length - shown.length).coerceIn(1, 6)) + (if (at > 0) name.substring(at) else "")
    }

    const val ACCOUNTS_COMMAND = "dumpsys account"

    /** Other profiles of this user (work profile, Shelter/Island): each has its own IDs. */
    fun otherProfiles(context: Context): Int =
        (context.getSystemService(Context.USER_SERVICE) as UserManager).userProfiles.size - 1

    fun isolationAppsInstalled(pm: PackageManager): List<String> =
        ISOLATION_APPS.filter { (pkg, _) -> runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess }.map { it.second }
}
