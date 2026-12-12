/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.View
import androidx.fragment.app.FragmentActivity
import me.zhanghai.android.files.BuildConfig

/** The hidden ways into the vault. Each does nothing unless the vault is active and it is on. */
object VaultEntry {
    fun isEnabled(context: Context, entry: VaultConfig.Entry): Boolean =
        VaultConfig.isActive(context) && VaultConfig.isEntryEnabled(context, entry) &&
            (entry != VaultConfig.Entry.SEARCH_CODE || VaultConfig.hasCode(context))

    /**
     * Opens the vault. From a screen of the app (holding +, the search code…), the fingerprint
     * or password is asked right there, over it, and the vault's screen is only started once it
     * is unlocked (owner, 3.5.4): cancelled or failed, the user stays where they were, and the
     * vault's list never shows behind the prompt, not even blank.
     */
    fun openVault(context: Context) {
        val intent = Intent(context, VaultActivity::class.java)
        if (context !is FragmentActivity || VaultSession.isUnlocked) {
            if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return
        }
        if (BuildConfig.DEBUG) Log.i(TAG, "entry: auth over ${context.javaClass.simpleName}")
        VaultAuth.unlock(context) { ok ->
            if (BuildConfig.DEBUG) Log.i(TAG, "entry: auth ok=$ok")
            if (!ok || context.isFinishing || context.isDestroyed) return@unlock
            context.startActivity(intent)
        }
    }

    private const val TAG = "OMVault"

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
