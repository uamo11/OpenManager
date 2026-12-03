/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.detections

import me.zhanghai.android.files.util.escapeShellArg

/**
 * Permissions that let an app tell this device or this person apart. [op] is the app op that
 * blocks it without uninstalling or revoking (cmd appops set … ignore, undone with default);
 * null when Android has no op for it, so it can only be shown.
 */
enum class IdentityPermission(val permission: String, val op: String?, val runtime: Boolean) {
    PHONE_STATE("android.permission.READ_PHONE_STATE", "READ_PHONE_STATE", true),
    ACCOUNTS("android.permission.GET_ACCOUNTS", "GET_ACCOUNTS", true),
    FINE_LOCATION("android.permission.ACCESS_FINE_LOCATION", "FINE_LOCATION", true),
    COARSE_LOCATION("android.permission.ACCESS_COARSE_LOCATION", "COARSE_LOCATION", true),
    CLIPBOARD("android.permission.READ_CLIPBOARD_IN_BACKGROUND", "READ_CLIPBOARD", false),
    STORAGE("android.permission.READ_EXTERNAL_STORAGE", "READ_EXTERNAL_STORAGE", true),
    ALL_FILES("android.permission.MANAGE_EXTERNAL_STORAGE", "MANAGE_EXTERNAL_STORAGE", false),
    AD_ID("com.google.android.gms.permission.AD_ID", null, false),
    ALL_PACKAGES("android.permission.QUERY_ALL_PACKAGES", null, false),
    WIFI_STATE("android.permission.ACCESS_WIFI_STATE", null, false);

    companion object {
        fun ofPermission(permission: String): IdentityPermission? = entries.firstOrNull { it.permission == permission }

        /**
         * The identity permissions an app asked for: runtime ones only while granted, the
         * others whenever declared. [granted] is PackageInfo's REQUESTED_PERMISSION_GRANTED flag.
         */
        fun active(requested: Array<String>?, flags: IntArray?): List<IdentityPermission> {
            requested ?: return emptyList()
            return requested.indices.mapNotNull { i ->
                val p = ofPermission(requested[i]) ?: return@mapNotNull null
                // The clipboard op applies to every app; it is listed only when blocked or asked.
                if (p == CLIPBOARD) return@mapNotNull null
                val granted = flags != null && i < flags.size && flags[i] and GRANTED != 0
                if (p.runtime && !granted) null else p
            }.distinct()
        }

        private const val GRANTED = 2 // PackageInfo.REQUESTED_PERMISSION_GRANTED

        fun blockCommand(pkg: String, op: String): String = "cmd appops set ${pkg.escapeShellArg()} $op ignore"
        fun restoreCommand(pkg: String, op: String): String = "cmd appops set ${pkg.escapeShellArg()} $op default"
        fun queryCommand(pkg: String, op: String): String = "cmd appops get ${pkg.escapeShellArg()} $op"

        /** "READ_PHONE_STATE: ignore; time=…" or "No operations." → blocked or not. */
        fun isBlocked(output: String): Boolean =
            Regex(":\\s*(ignore|deny|errored)\\b").containsMatchIn(output)
    }
}
