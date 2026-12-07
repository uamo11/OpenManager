/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.content.Context
import android.content.Intent
import android.view.View

/** The hidden ways into the vault. Each does nothing unless the vault is active and it is on. */
object VaultEntry {
    fun isEnabled(context: Context, entry: VaultConfig.Entry): Boolean =
        VaultConfig.isActive(context) && VaultConfig.isEntryEnabled(context, entry) &&
            (entry != VaultConfig.Entry.SEARCH_CODE || VaultConfig.hasCode(context))

    fun openVault(context: Context) {
        val intent = Intent(context, VaultActivity::class.java)
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** Holding [view] for [holdMs] opens the vault (when [entry] is on). */
    fun attachHold(view: View, entry: VaultConfig.Entry, holdMs: Long, consume: Boolean = false) {
        SecretHold.attach(view, holdMs, consume, { isEnabled(view.context, entry) }) {
            openVault(it.context)
        }
    }

    /**
     * A search for the secret code opens the vault instead; the caller then saves nothing to the
     * history and runs no search. Returns true when it did.
     */
    fun interceptSearch(context: Context, text: String): Boolean {
        if (text.isBlank() || !isEnabled(context, VaultConfig.Entry.SEARCH_CODE)) return false
        if (!VaultConfig.matchesCode(context, text)) return false
        openVault(context)
        return true
    }

    /** Settings › Information held for 7 s: the vault's settings (set-up when there is none). */
    fun openSettings(context: Context) {
        if (!VaultConfig.isEngineAvailable) return
        context.startActivity(Intent(context, VaultSettingsActivity::class.java))
    }
}
